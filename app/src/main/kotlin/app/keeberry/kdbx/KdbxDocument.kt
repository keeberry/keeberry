package app.keeberry.kdbx

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.Writer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipException
import javax.crypto.Cipher
import org.xml.sax.Attributes
import org.xml.sax.SAXException

/**
 * One XML element of a database's inner document. Everything is kept, including elements KeeBerry
 * doesn't show, so a save writes back exactly what it read apart from the change it makes.
 * A protected value is held decrypted in [secret]; anything else that has text holds it in [text].
 */
internal class XmlNode(val name: String, val attributes: MutableList<Pair<String, String>> = mutableListOf()) {
    val children = mutableListOf<XmlNode>()
    var text: String? = null
    var secret: ByteArray? = null

    val protected: Boolean
        get() = attributes.any { (key, value) -> key == "Protected" && value.equals("true", ignoreCase = true) }

    fun child(name: String): XmlNode? = children.firstOrNull { it.name == name }

    fun childrenNamed(name: String): List<XmlNode> = children.filter { it.name == name }

    /** Adds a child with [text], or an empty one. */
    fun add(name: String, text: String? = null): XmlNode = XmlNode(name).also {
        it.text = text
        children.add(it)
    }

    fun deepCopy(): XmlNode {
        val copy = XmlNode(name, attributes.toMutableList())
        copy.text = text
        copy.secret = secret?.copyOf()
        children.mapTo(copy.children, XmlNode::deepCopy)
        return copy
    }

    fun clear() {
        secret?.fill(0)
        children.forEach(XmlNode::clear)
    }
}

/**
 * A decrypted payload: the XML document, and for KDBX 4 the inner header's attachments, each a flags
 * byte and then its content. A KDBX 3 document keeps its attachments in its own Meta element instead.
 */
internal class KdbxDocument(val header: KdbxHeader, val binaries: MutableList<ByteArray>, val root: XmlNode) {
    fun clear() {
        root.clear()
        binaries.forEach { it.fill(0) }
    }

    /** Writes the document as UTF-8, hiding protected values with [protect] in document order. */
    fun write(output: OutputStream, protect: (ByteArray) -> Unit) {
        val writer = output.writer(Charsets.UTF_8).buffered(64 * 1024)
        writer.write("<?xml version=\"1.0\" encoding=\"utf-8\" standalone=\"yes\"?>\n")
        writeNode(writer, root, 0, protect)
        writer.flush()
    }

    private fun writeNode(writer: Writer, node: XmlNode, depth: Int, protect: (ByteArray) -> Unit) {
        repeat(depth) { writer.write('\t'.code) }
        writer.write("<")
        writer.write(node.name)
        for ((key, value) in node.attributes) {
            writer.write(" ")
            writer.write(key)
            writer.write("=\"")
            writer.write(escape(value, attribute = true))
            writer.write("\"")
        }
        val secret = node.secret
        val content = when {
            secret != null && secret.isNotEmpty() -> {
                // The value is wiped once its ciphertext is in the document.
                val hidden = secret.copyOf()
                try {
                    protect(hidden)
                    Base64.getEncoder().encodeToString(hidden)
                } finally {
                    hidden.fill(0)
                }
            }
            secret != null -> ""
            else -> node.text?.let { escape(it, attribute = false) }.orEmpty()
        }
        when {
            node.children.isNotEmpty() -> {
                writer.write(">\n")
                node.children.forEach { writeNode(writer, it, depth + 1, protect) }
                repeat(depth) { writer.write('\t'.code) }
                writer.write("</")
                writer.write(node.name)
                writer.write(">\n")
            }
            content.isEmpty() -> writer.write(" />\n")
            else -> {
                writer.write(">")
                writer.write(content)
                writer.write("</")
                writer.write(node.name)
                writer.write(">\n")
            }
        }
    }

    /**
     * Escapes text so a parser reads back the same characters: a carriage return, and in attributes
     * also tabs and line feeds, are written as references, which line-end handling leaves alone.
     */
    private fun escape(text: String, attribute: Boolean): String {
        val escaped = xmlText(text)
        if (!attribute && '\r' !in escaped) return escaped
        return buildString(escaped.length) {
            for (char in escaped) {
                when {
                    char == '\r' -> append("&#13;")
                    attribute && char == '\n' -> append("&#10;")
                    attribute && char == '\t' -> append("&#9;")
                    else -> append(char)
                }
            }
        }
    }

    companion object {
        /**
         * Reads a decrypted payload whole, checking every block. [payload] is still compressed if the
         * header says so. KDBX 3 names its inner stream in the header, KDBX 4 in an inner header.
         */
        fun read(
            header: KdbxHeader,
            payload: InputStream,
            chaCha20: (ByteArray, ByteArray) -> Cipher,
            checkCancelled: () -> Unit,
        ): KdbxDocument {
            val decompressed = if (header.compression == 1) GZIPInputStream(payload, 8192) else payload
            val source = DataInputStream(BoundedInput(decompressed, 256L * 1024 * 1024, checkCancelled))
            val binaries = mutableListOf<ByteArray>()
            var root: XmlNode? = null
            var success = false
            try {
                val decrypt = if (header.major == 3) {
                    innerStream(header.legacyStreamId, header.legacyStreamKey, chaCha20)
                } else readInnerHeader(source, binaries, chaCha20)
                val handler = TreeBuilder(decrypt)
                try {
                    parseXml(source, handler)
                } catch (error: SAXException) {
                    handler.clear()
                    val reason = error.cause
                    if (reason is KdbxException) throw reason
                    throw KdbxException(KdbxFailure.CORRUPT)
                } catch (_: IllegalArgumentException) {
                    handler.clear()
                    throw KdbxException(KdbxFailure.CORRUPT)
                }
                root = handler.root ?: throw KdbxException(KdbxFailure.CORRUPT)
                checkKdbx(root.name == "KeePassFile" && root.child("Root") != null)
                // Reaching the end authenticates the last blocks too.
                source.drain()
                if (decompressed !== payload) payload.drain()
                success = true
                return KdbxDocument(header, binaries, root)
            } finally {
                if (!success) {
                    root?.clear()
                    binaries.forEach { it.fill(0) }
                }
            }
        }

        private fun readInnerHeader(
            source: DataInputStream,
            binaries: MutableList<ByteArray>,
            chaCha20: (ByteArray, ByteArray) -> Cipher,
        ): ((ByteArray) -> Unit)? {
            var id: Int? = null
            var key: ByteArray? = null
            try {
                while (true) {
                    val field = source.readUnsignedByte()
                    val size = source.readLittleInt()
                    checkKdbx(size >= 0)
                    when (field) {
                        0 -> {
                            checkKdbx(size == 0)
                            return innerStream(id ?: throw KdbxException(KdbxFailure.CORRUPT), key ?: ByteArray(0), chaCha20)
                        }
                        1 -> {
                            checkKdbx(size == 4 && id == null)
                            id = source.readLittleInt()
                        }
                        2 -> {
                            checkKdbx(key == null && size in 1..1024)
                            key = source.takeBytes(size)
                        }
                        // An attachment: a flags byte, then its content.
                        3 -> {
                            checkKdbx(size >= 1)
                            binaries.add(source.takeBytes(size))
                        }
                        else -> source.takeBytes(size).fill(0)
                    }
                }
            } finally {
                key?.fill(0)
            }
        }
    }
}

/** The most text a document may hold, so a save can't exhaust memory on a huge database. */
private const val MAX_TEXT_CHARS = 64L * 1024 * 1024

/** Builds the [XmlNode] tree, decrypting protected values in document order as the reader does. */
private class TreeBuilder(private val decrypt: ((ByteArray) -> Unit)?) : StrictXmlHandler() {
    private val path = ArrayDeque<XmlNode>()
    private val texts = ArrayDeque<StringBuilder>()
    private var chars = 0L
    var root: XmlNode? = null
        private set

    override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
        checkKdbx(path.size < 128, KdbxFailure.LIMIT)
        val parent = path.lastOrNull()
        // KDBX has no mixed content, so text before a child element is a damaged document.
        checkKdbx(texts.lastOrNull()?.isBlank() != false)
        val node = XmlNode(qName, MutableList(attributes.length) { attributes.getQName(it) to attributes.getValue(it) })
        if (parent == null) {
            checkKdbx(root == null)
            root = node
        } else parent.children.add(node)
        path.addLast(node)
        texts.addLast(StringBuilder())
    }

    override fun characters(ch: CharArray, start: Int, length: Int) {
        val text = texts.lastOrNull() ?: return
        chars += length
        checkKdbx(chars <= MAX_TEXT_CHARS, KdbxFailure.LIMIT)
        text.append(ch, start, length)
    }

    override fun endElement(uri: String, localName: String, qName: String) {
        val node = path.removeLast()
        val text = texts.removeLast()
        try {
            if (node.children.isNotEmpty()) {
                checkKdbx(text.isBlank())
                return
            }
            if (node.protected) {
                val bytes = decodeBase64(text)
                if (bytes.isNotEmpty()) (decrypt ?: throw KdbxException(KdbxFailure.CORRUPT))(bytes)
                node.secret = bytes
            } else node.text = text.toString()
        } finally {
            for (index in text.indices) text.setCharAt(index, '\u0000')
        }
    }

    fun clear() {
        root?.clear()
        texts.forEach { text -> for (index in text.indices) text.setCharAt(index, '\u0000') }
    }
}

/** A value to store in an entry. [value] is UTF-8, which the caller wipes. */
internal class EntryField(val name: String, val value: ByteArray, val protected: Boolean)

/** A new expiry for an entry: [time] in milliseconds, or null for one that no longer expires. */
internal class ExpiryChange(val time: Long?)

/** Thrown when the entry being edited is no longer in the database, for example deleted elsewhere. */
internal class EntryMissingException : Exception()

/** Thrown when a field an edit changes was changed elsewhere too, to another value, since the edit began. */
internal class EntryChangedException : Exception()

/**
 * The fields an entry holding [current] gets when an edit turns [base] into [edited]: the edited
 * value of each field the edit changes, and what the entry holds now of every other one, so changes
 * made elsewhere since [base] was read are kept. The edited fields come first, in their order, then
 * those only [current] has. A field changed elsewhere to another value than the edit's throws
 * [EntryChangedException]. The result shares its values with [edited] and [current].
 */
internal fun mergeFields(base: List<EntryField>, edited: List<EntryField>, current: List<EntryField>): List<EntryField> {
    val names = LinkedHashSet<String>()
    edited.mapTo(names) { it.name }
    current.mapTo(names) { it.name }
    return names.flatMap { name ->
        val was = base.filter { it.name == name }
        val mine = edited.filter { it.name == name }
        val now = current.filter { it.name == name }
        when {
            same(mine, was) -> now
            alike(now, was) || alike(now, mine) -> mine
            else -> throw EntryChangedException()
        }
    }
}

private fun same(a: List<EntryField>, b: List<EntryField>): Boolean =
    a.size == b.size && a.indices.all { a[it].protected == b[it].protected && a[it].value.contentEquals(b[it].value) }

/** Like [same], but a field that's missing and one that's empty count as the same, as a form shows both. */
private fun alike(a: List<EntryField>, b: List<EntryField>): Boolean =
    same(a, b) || (a.all { it.value.isEmpty() } && b.all { it.value.isEmpty() })

/** What [apply] stored in an entry: its UUID, and the fields it now holds, copies the caller wipes. */
internal class StoredEntry(val uuid: ByteArray, val fields: List<EntryField>)

/** Thrown when the group chosen for a new entry is no longer in the database. */
internal class GroupMissingException : Exception()

/** Thrown when the recycle bin no longer holds the entries shown, so emptying it would lose others. */
internal class BinChangedException : Exception()

/**
 * Thrown when the group to delete holds the recycle bin, which it can't be deleted into, and which
 * deleting it for good would empty without a word.
 */
internal class GroupHoldsBinException : Exception()

/**
 * Thrown when an entry was to move to the recycle bin, but the database stopped using one since,
 * so deleting it now would delete it for good.
 */
internal class RecycleBinOffException : Exception()

/**
 * What the user confirmed a delete as. A change made elsewhere since the entry was shown, such as
 * deleting it there too, never makes the delete go further: above all, an entry meant for the
 * recycle bin is never deleted for good.
 */
internal enum class Deletion {
    /** An entry in the list moves to the recycle bin, where it can be restored. */
    TO_BIN,

    /** An entry in the list is deleted for good, as the database doesn't use a recycle bin. */
    FOR_GOOD,

    /** An entry in the recycle bin is deleted for good. */
    FROM_BIN;

    /** Whether [database], read again after deleting [uuid], shows it deleted as confirmed. */
    fun isDoneIn(database: Database, uuid: ByteArray): Boolean {
        val listed = database.entries.any { it.uuid.contentEquals(uuid) }
        val binned = database.binned.any { it.uuid.contentEquals(uuid) }
        return !listed && when (this) {
            TO_BIN -> binned
            FROM_BIN -> !binned
            // In the bin if the database uses one again: further than that isn't asked for.
            FOR_GOOD -> true
        }
    }
}

/** Thrown when an entry no longer has the attachment asked for, or the file it names is missing. */
internal class AttachmentMissingException : Exception()

/** Thrown when an entry's history no longer holds the versions shown, changed elsewhere since. */
internal class HistoryChangedException : Exception()

/**
 * The changes KeeBerry makes to a document: a new entry, new values for an existing one or a new
 * group for it, deleting one, restoring one from the recycle bin, or emptying the bin; adding or
 * removing an attachment; restoring or deleting a past version; and adding, renaming, moving,
 * deleting or restoring a group. Like KeePass, an edit keeps the entry's previous version in its history.
 */
internal class EntryEdits(private val random: SecureRandom, private val now: () -> Long) {
    /**
     * Stores [fields] in the entry [uuid], or in a new entry when [uuid] is null. A new entry goes in
     * [group], or in the root group when that is null; an existing one moves to [group] if it's given
     * and the entry is elsewhere. [expiry], if given, changes when it expires. [base], if given, is
     * what [fields] were edited from: then only the fields that differ from it are stored, and the
     * entry keeps what it holds now of the others, as [mergeFields] says.
     */
    fun apply(
        document: KdbxDocument,
        uuid: ByteArray?,
        fields: List<EntryField>,
        group: ByteArray? = null,
        expiry: ExpiryChange? = null,
        base: List<EntryField>? = null,
    ): StoredEntry {
        val root = document.root.child("Root") ?: throw KdbxException(KdbxFailure.CORRUPT)
        val time = documentTime(document.header, now())
        if (uuid == null) {
            val top = root.child("Group") ?: throw KdbxException(KdbxFailure.CORRUPT)
            val target = if (group == null) top else findGroup(top, group) ?: throw GroupMissingException()
            val created = ByteArray(16).also(random::nextBytes)
            val entry = newEntry(created, time)
            setFields(entry, fields)
            expiry?.let { setExpiry(document, entry, it) }
            addEntry(target, entry)
            return StoredEntry(created, fields.map(::copyOf))
        }
        val path = findPath(root, uuid) ?: throw EntryMissingException()
        val entry = path.last()
        val stored = if (base == null) {
            fields.map(::copyOf)
        } else {
            val current = currentFields(entry)
            try {
                mergeFields(base, fields, current).map(::copyOf)
            } finally {
                current.forEach { it.value.fill(0) }
            }
        }
        try {
            keepHistory(document, entry)
            setFields(entry, stored)
            expiry?.let { setExpiry(document, entry, it) }
            val parent = path[path.size - 2]
            if (group != null && uuidOf(parent)?.contentEquals(group) != true) {
                val top = root.child("Group") ?: throw KdbxException(KdbxFailure.CORRUPT)
                val target = findGroup(top, group)?.takeUnless { inBin(document, top, it) } ?: throw GroupMissingException()
                move(document, entry, parent, target, time)
            }
            touch(entry, time)
            // The version the history no longer has room for may have been the last to name an attachment.
            dropUnusedAttachments(document)
            return StoredEntry(uuid, stored)
        } catch (error: Throwable) {
            stored.forEach { it.value.fill(0) }
            throw error
        }
    }

    /**
     * Attaches [content] to the entry [uuid] as [name], in place of an attachment it already has by
     * that name. Like an edit, this keeps the entry's previous version in its history.
     */
    fun attach(document: KdbxDocument, uuid: ByteArray, name: String, content: ByteArray) {
        val entry = entryNode(document, uuid)
        keepHistory(document, entry)
        val binary = XmlNode("Binary").apply {
            add("Key", name)
            children.add(XmlNode("Value", mutableListOf("Ref" to addToPool(document, content))))
        }
        val existing = entry.children.indexOfFirst { it.name == "Binary" && it.child("Key")?.text == name }
        if (existing >= 0) {
            entry.children[existing].clear()
            entry.children[existing] = binary
        } else {
            // KeePass keeps an entry's attachments right after its strings.
            val last = entry.children.indexOfLast { it.name == "String" || it.name == "Binary" }
            val at = if (last >= 0) last + 1 else entry.children.indexOfFirst { it.name in AFTER_STRINGS }.takeIf { it >= 0 }
            entry.children.add(at ?: entry.children.size, binary)
        }
        touch(entry, documentTime(document.header, now()))
        dropUnusedAttachments(document)
    }

    /** Removes the attachment [name] from the entry [uuid]. Its previous version, in the history, keeps it. */
    fun detach(document: KdbxDocument, uuid: ByteArray, name: String) {
        val entry = entryNode(document, uuid)
        val binary = entry.children.firstOrNull { it.name == "Binary" && it.child("Key")?.text == name }
            ?: throw AttachmentMissingException()
        keepHistory(document, entry)
        entry.children.remove(binary)
        binary.clear()
        touch(entry, documentTime(document.header, now()))
        dropUnusedAttachments(document)
    }

    /**
     * The content of the attachment [name] of the entry [uuid], or of its past [version], which the
     * caller wipes.
     */
    fun attachment(document: KdbxDocument, uuid: ByteArray, name: String, version: VersionKey? = null): ByteArray {
        val entry = entryNode(document, uuid)
        val source = if (version == null) entry else pastVersion(entry, version)
        val binary = source.children.firstOrNull { it.name == "Binary" && it.child("Key")?.text == name }
            ?: throw AttachmentMissingException()
        val value = binary.child("Value") ?: throw KdbxException(KdbxFailure.CORRUPT)
        val ref = refOf(value) ?: return stored(value)
        if (document.header.major != 3) {
            val pooled = ref.trim().toIntOrNull()?.let(document.binaries::getOrNull) ?: throw AttachmentMissingException()
            return pooled.copyOfRange(1, pooled.size)
        }
        val pooled = document.root.child("Meta")?.child("Binaries")?.childrenNamed("Binary")?.firstOrNull { idOf(it) == ref }
            ?: throw AttachmentMissingException()
        return stored(pooled)
    }

    /** The past versions of the entry [uuid], which the caller clears. */
    fun history(document: KdbxDocument, uuid: ByteArray): EntryHistory {
        val entry = entryNode(document, uuid)
        val versions = mutableListOf<PastVersion>()
        try {
            entry.child("History")?.childrenNamed("Entry")?.forEachIndexed { index, version ->
                val stamp = modifiedText(version)
                val past = DatabaseEntry("", fieldsOf(version), uuid.copyOf(), null, attachmentsOf(document, version), expires = expiresOf(version))
                versions.add(PastVersion(past, parseDocumentTime(stamp), VersionKey(index, stamp)))
            }
        } catch (error: Throwable) {
            versions.forEach { it.entry.clear() }
            throw error
        }
        return EntryHistory(parseDocumentTime(modifiedText(entry)), versions)
    }

    /**
     * Puts the past [version] of the entry [uuid] back, as KeePass restores one: the entry takes its
     * fields, attachments, icon, colours, tags, auto-type settings and expiry, and keeps its UUID, its
     * place and the rest of its times. What it held until now is kept in its history, like an edit.
     */
    fun restoreVersion(document: KdbxDocument, uuid: ByteArray, version: VersionKey) {
        val entry = entryNode(document, uuid)
        // Copied first: keeping the current version may drop the oldest one to stay within the limit.
        val restored = pastVersion(entry, version).deepCopy()
        try {
            keepHistory(document, entry)
            val own = setOf("UUID", "Times", "History", "PreviousParentGroup")
            val replaced = entry.children.filter { it.name !in own }
            entry.children.removeAll(replaced)
            replaced.forEach(XmlNode::clear)
            // KeePass writes an entry's settings before its times, and its strings and the rest after.
            val timesAt = restored.children.indexOfFirst { it.name == "Times" }
            val content = restored.children.withIndex().filter { (_, child) -> child.name !in own }
            val before = content.filter { (at, _) -> at < timesAt }.map { it.value }
            val after = content.filter { (at, _) -> at > timesAt }.map { it.value }
            val settingsAt = entry.children.indexOfFirst { it.name == "PreviousParentGroup" || it.name == "Times" }
                .takeIf { it >= 0 } ?: (entry.children.indexOfFirst { it.name == "UUID" } + 1)
            entry.children.addAll(settingsAt, before)
            val historyAt = entry.children.indexOfFirst { it.name == "History" }.takeIf { it >= 0 } ?: entry.children.size
            entry.children.addAll(historyAt, after)
            restored.children.removeAll(before + after)
            val time = documentTime(document.header, now())
            val times = timesOf(entry, time)
            for (name in listOf("Expires", "ExpiryTime")) {
                val text = restored.child("Times")?.child(name)?.text ?: continue
                (times.child(name) ?: times.add(name)).text = text
            }
            touch(entry, time)
        } finally {
            restored.clear()
        }
        dropUnusedAttachments(document)
    }

    /** Deletes the past [version] of the entry [uuid] for good. */
    fun deleteVersion(document: KdbxDocument, uuid: ByteArray, version: VersionKey) {
        val entry = entryNode(document, uuid)
        val past = pastVersion(entry, version)
        entry.child("History")?.children?.remove(past)
        past.clear()
        dropUnusedAttachments(document)
    }

    /**
     * Deletes every past version of the entry [uuid] for good, if its history still holds just the
     * versions the user saw, [expected] by the modification times they were stored with.
     */
    fun deleteHistory(document: KdbxDocument, uuid: ByteArray, expected: List<String>) {
        val entry = entryNode(document, uuid)
        val history = entry.child("History") ?: XmlNode("History")
        val versions = history.childrenNamed("Entry")
        if (versions.map(::modifiedText) != expected) throw HistoryChangedException()
        history.children.removeAll(versions)
        versions.forEach(XmlNode::clear)
        dropUnusedAttachments(document)
    }

    /** The past [version] of [entry], if its history still has it where it was. */
    private fun pastVersion(entry: XmlNode, version: VersionKey): XmlNode =
        entry.child("History")?.childrenNamed("Entry")?.getOrNull(version.index)?.takeIf { modifiedText(it) == version.stamp }
            ?: throw HistoryChangedException()

    /** When an entry element expires, as the reader reads it. */
    private fun expiresOf(entry: XmlNode): Long? {
        val times = entry.child("Times") ?: return null
        if (!documentFlag(times.child("Expires")?.text.orEmpty())) return null
        return parseDocumentTime(times.child("ExpiryTime")?.text.orEmpty())
    }

    /**
     * Sets when [entry] expires. One that no longer expires keeps its expiry time, as KeePass keeps it,
     * so turning the expiry back on in another app offers the same time.
     */
    private fun setExpiry(document: KdbxDocument, entry: XmlNode, expiry: ExpiryChange) {
        val times = timesOf(entry, documentTime(document.header, now()))
        val at = expiry.time
        if (at != null) (times.child("ExpiryTime") ?: times.add("ExpiryTime")).text = documentTime(document.header, at)
        (times.child("Expires") ?: times.add("Expires")).text = if (at != null) "True" else "False"
    }

    /** The times of [entry], added after its UUID with every time [time] if it has none. */
    private fun timesOf(entry: XmlNode, time: String): XmlNode = entry.child("Times") ?: XmlNode("Times").also { node ->
        addTimes(node, time)
        entry.children.add(entry.children.indexOfFirst { it.name == "UUID" } + 1, node)
    }

    private fun modifiedText(entry: XmlNode): String = entry.child("Times")?.child("LastModificationTime")?.text?.trim().orEmpty()

    /** An entry element's strings, as the reader lists them, which the caller wipes. */
    private fun fieldsOf(entry: XmlNode): List<DatabaseField> {
        val fields = mutableListOf<DatabaseField>()
        for (string in entry.childrenNamed("String")) {
            val name = string.child("Key")?.text ?: continue
            val value = string.child("Value") ?: continue
            val secret = value.secret
            fields.add(DatabaseField(name, secret?.copyOf() ?: value.text.orEmpty().toByteArray(), secret != null))
        }
        return fields
    }

    /** An entry element's attachments, with their sizes where the file knows them without unpacking. */
    private fun attachmentsOf(document: KdbxDocument, entry: XmlNode): List<DatabaseAttachment> =
        entry.childrenNamed("Binary").mapNotNull { binary ->
            val name = binary.child("Key")?.text?.takeIf { it.isNotEmpty() && it.length <= 1024 } ?: return@mapNotNull null
            val value = binary.child("Value") ?: return@mapNotNull null
            val ref = refOf(value)
            val size = when {
                ref == null -> sizeOf(value)
                document.header.major != 3 -> ref.trim().toIntOrNull()?.let(document.binaries::getOrNull)?.let { it.size - 1L }
                else -> document.root.child("Meta")?.child("Binaries")?.childrenNamed("Binary")?.firstOrNull { idOf(it) == ref }?.let(::sizeOf)
            }
            DatabaseAttachment(name, size)
        }

    /** The size of content stored in [node], or null if it's compressed or damaged. */
    private fun sizeOf(node: XmlNode): Long? {
        if (node.attributes.any { (key, value) -> key == "Compressed" && value.equals("true", ignoreCase = true) }) return null
        node.secret?.let { return it.size.toLong() }
        return runCatching { decodeBase64(node.text.orEmpty()) }.getOrNull()?.let { bytes -> bytes.size.toLong().also { bytes.fill(0) } }
    }

    private fun entryNode(document: KdbxDocument, uuid: ByteArray): XmlNode {
        val root = document.root.child("Root") ?: throw KdbxException(KdbxFailure.CORRUPT)
        return findPath(root, uuid)?.last() ?: throw EntryMissingException()
    }

    /** Notes that [entry] changed at [time]. */
    private fun touch(entry: XmlNode, time: String) {
        val times = entry.child("Times") ?: entry.add("Times").also { addTimes(it, time) }
        for (name in listOf("LastModificationTime", "LastAccessTime")) {
            (times.child(name) ?: times.add(name)).text = time
        }
    }

    /**
     * Puts [content] in the database's attachments and returns what an entry names it by. KDBX 4 lists
     * the same content once, as KeePass does; KDBX 3 stores it compressed, as KeePass does.
     */
    private fun addToPool(document: KdbxDocument, content: ByteArray): String {
        if (document.header.major != 3) {
            val binaries = document.binaries
            val same = binaries.indexOfFirst { pooled ->
                pooled.size == content.size + 1 && content.indices.all { pooled[it + 1] == content[it] }
            }
            if (same >= 0) return same.toString()
            // Flagged for protection in memory, as KeePassXC flags them.
            binaries.add(ByteArray(content.size + 1).also { pooled ->
                pooled[0] = 1
                content.copyInto(pooled, 1)
            })
            return (binaries.size - 1).toString()
        }
        val meta = document.root.child("Meta") ?: throw KdbxException(KdbxFailure.CORRUPT)
        val pool = meta.child("Binaries") ?: XmlNode("Binaries").also { node ->
            // Where KeePass writes it: last in Meta but for its custom data.
            val at = meta.children.indexOfFirst { it.name == "CustomData" }
            if (at < 0) meta.children.add(node) else meta.children.add(at, node)
        }
        val id = ((pool.childrenNamed("Binary").mapNotNull { idOf(it)?.trim()?.toIntOrNull() }.maxOrNull() ?: -1) + 1).toString()
        val zipped = ByteArrayOutputStream(content.size / 2 + 64)
        GZIPOutputStream(zipped).use { it.write(content) }
        pool.children.add(XmlNode("Binary", mutableListOf("ID" to id, "Compressed" to "True")).also {
            it.text = Base64.getEncoder().encodeToString(zipped.toByteArray())
        })
        return id
    }

    /**
     * Drops attachments that no entry, and no past version of one, names any more, as KeePass does when
     * it saves, so removed files don't stay in the database. KDBX 4 numbers the rest again.
     */
    private fun dropUnusedAttachments(document: KdbxDocument) {
        val root = document.root.child("Root") ?: return
        val values = mutableListOf<XmlNode>()
        fun collect(node: XmlNode) {
            for (child in node.children) {
                if (child.name == "Binary") child.child("Value")?.takeIf { refOf(it) != null }?.let(values::add)
                else collect(child)
            }
        }
        collect(root)
        if (document.header.major == 3) {
            val used = values.mapNotNull(::refOf).toSet()
            val pool = document.root.child("Meta")?.child("Binaries") ?: return
            val unused = pool.childrenNamed("Binary").filter { idOf(it)?.let { id -> id !in used } == true }
            pool.children.removeAll(unused)
            unused.forEach(XmlNode::clear)
            return
        }
        val binaries = document.binaries
        val used = values.mapNotNull { refOf(it)?.trim()?.toIntOrNull() }.filter { it in binaries.indices }.toSortedSet()
        if (used.size == binaries.size) return
        val renumbered = used.withIndex().associate { (now, was) -> was to now.toString() }
        for (value in values) {
            val number = renumbered[refOf(value)?.trim()?.toIntOrNull()] ?: continue
            value.attributes.replaceAll { (key, old) -> key to if (key == "Ref") number else old }
        }
        for (index in binaries.indices.reversed()) {
            if (index !in used) binaries.removeAt(index).fill(0)
        }
    }

    private fun refOf(value: XmlNode): String? = value.attributes.firstOrNull { it.first == "Ref" }?.second

    private fun idOf(pooled: XmlNode): String? = pooled.attributes.firstOrNull { it.first == "ID" }?.second

    /** An element's content, protected or not, unpacked if it says it's compressed. */
    private fun stored(node: XmlNode): ByteArray {
        val raw = node.secret?.copyOf() ?: decodeBase64(node.text.orEmpty())
        val compressed = node.attributes.any { (key, value) -> key == "Compressed" && value.equals("true", ignoreCase = true) }
        if (!compressed) return raw
        try {
            val output = ByteArrayOutputStream(raw.size * 2)
            GZIPInputStream(raw.inputStream()).use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    // As much as a whole database may hold, so a damaged file can't unpack without end.
                    checkKdbx(output.size() <= 256 * 1024 * 1024, KdbxFailure.LIMIT)
                }
                buffer.fill(0)
            }
            return output.toByteArray()
        } catch (_: ZipException) {
            throw KdbxException(KdbxFailure.CORRUPT)
        } finally {
            raw.fill(0)
        }
    }

    /**
     * Deletes the entry [uuid] as KeePass does: it moves to the recycle bin, which is created if the
     * database has none yet. With the recycle bin turned off, or for an entry already in it, the entry
     * is removed and listed under the deleted objects, so syncing with another copy doesn't restore it.
     *
     * The file may have changed since the user confirmed [deletion], and the delete never goes further
     * than that. An entry meant for the bin that is in it already, moved there elsewhere directly or
     * with its group, stays as it is; one meant for the bin of a database that no longer uses one
     * throws [RecycleBinOffException]. An entry meant to go from the bin that has left it, restored
     * elsewhere, throws [EntryMissingException]. An entry meant to go for good still goes to the bin
     * if the database uses one again.
     */
    fun delete(document: KdbxDocument, uuid: ByteArray, deletion: Deletion) {
        val root = document.root.child("Root") ?: throw KdbxException(KdbxFailure.CORRUPT)
        val top = root.child("Group") ?: throw KdbxException(KdbxFailure.CORRUPT)
        val path = findPath(top, uuid) ?: throw EntryMissingException()
        val entry = path.last()
        val parent = path[path.size - 2]
        val meta = document.root.child("Meta")
        val time = documentTime(document.header, now())
        val bin = meta?.let(::named)?.let { findGroup(top, it) }
        val binned = bin != null && path.any { it === bin }
        if (binned) {
            if (deletion == Deletion.TO_BIN) return
        } else {
            if (deletion == Deletion.FROM_BIN) throw EntryMissingException()
            val useBin = meta != null && meta.child("RecycleBinEnabled")?.text?.trim()?.equals("false", ignoreCase = true) != true
            if (useBin) {
                move(document, entry, parent, recycleBin(meta, top, time), time)
                return
            }
            if (deletion == Deletion.TO_BIN) throw RecycleBinOffException()
        }
        parent.children.remove(entry)
        entry.clear()
        val deleted = root.child("DeletedObjects") ?: root.add("DeletedObjects")
        deleted.add("DeletedObject").apply {
            add("UUID", Base64.getEncoder().encodeToString(uuid))
            add("DeletionTime", time)
        }
        dropUnusedAttachments(document)
    }

    /**
     * Moves the entry [uuid] out of the recycle bin, where it may sit in a deleted group, as KeePass
     * restores it: back to the group it was deleted from, or to the root group when that group is
     * gone or is in the bin too.
     */
    fun restore(document: KdbxDocument, uuid: ByteArray) {
        val root = document.root.child("Root") ?: throw KdbxException(KdbxFailure.CORRUPT)
        val top = root.child("Group") ?: throw KdbxException(KdbxFailure.CORRUPT)
        val bin = document.root.child("Meta")?.let(::named)?.let { findGroup(top, it) }
        // Restored from elsewhere since the unlock, or never deleted.
        if (bin == null || bin === top) throw EntryMissingException()
        val path = findPath(bin, uuid) ?: throw EntryMissingException()
        val entry = path.last()
        val previous = entry.child("PreviousParentGroup")?.text?.let(::decodeUuid)?.let { findGroup(top, it) }
        val outside = previous?.takeIf { group -> uuidOf(group)?.let { findGroup(bin, it) } == null }
        move(document, entry, path[path.size - 2], outside ?: top, documentTime(document.header, now()))
    }

    /**
     * Deletes everything in the recycle bin for good, as KeePass empties it: its entries and groups
     * go, each listed under the deleted objects, and the bin itself stays. [expected] names the entries
     * the user saw there, by [hexString] UUID or an empty string for one without a valid UUID. If the
     * bin holds others now, nothing is deleted.
     */
    fun emptyBin(document: KdbxDocument, expected: List<String>) {
        val root = document.root.child("Root") ?: throw KdbxException(KdbxFailure.CORRUPT)
        val top = root.child("Group") ?: throw KdbxException(KdbxFailure.CORRUPT)
        val bin = document.root.child("Meta")?.let(::named)?.let { findGroup(top, it) }?.takeIf { it !== top }
        val contents = bin?.children?.filter { it.name == "Entry" || it.name == "Group" }.orEmpty()
        val entries = mutableListOf<XmlNode>()
        val groups = mutableListOf<XmlNode>()
        fun collect(node: XmlNode) {
            if (node.name == "Entry") entries.add(node)
            else {
                groups.add(node)
                node.children.filter { it.name == "Entry" || it.name == "Group" }.forEach(::collect)
            }
        }
        contents.forEach(::collect)
        val found = entries.map { entry -> uuidOf(entry)?.takeIf { it.size == 16 }?.hexString().orEmpty() }
        if (found.sorted() != expected.sorted()) throw BinChangedException()
        if (bin == null) return
        val time = documentTime(document.header, now())
        val deleted = root.child("DeletedObjects") ?: root.add("DeletedObjects")
        for (node in entries + groups) {
            val uuid = uuidOf(node)?.takeIf { it.size == 16 } ?: continue
            deleted.add("DeletedObject").apply {
                add("UUID", Base64.getEncoder().encodeToString(uuid))
                add("DeletionTime", time)
            }
        }
        bin.children.removeAll(contents)
        contents.forEach(XmlNode::clear)
        dropUnusedAttachments(document)
    }

    /** Adds an empty group called [name], with the UUID [uuid], at the end of the group [parent]. */
    fun addGroup(document: KdbxDocument, parent: ByteArray, uuid: ByteArray, name: String) {
        val top = topGroup(document)
        val target = findGroup(top, parent)?.takeUnless { inBin(document, top, it) } ?: throw GroupMissingException()
        target.children.add(newGroup(uuid, name, documentTime(document.header, now())))
    }

    /** Renames the group [uuid], which can be the root group. */
    fun renameGroup(document: KdbxDocument, uuid: ByteArray, name: String) {
        val top = topGroup(document)
        val group = findGroup(top, uuid)?.takeUnless { inBin(document, top, it) } ?: throw GroupMissingException()
        val node = group.child("Name") ?: XmlNode("Name").also { node ->
            val at = group.children.indexOfFirst { it.name == "UUID" }
            group.children.add(at + 1, node)
        }
        node.text = name
        val time = documentTime(document.header, now())
        val times = group.child("Times") ?: group.add("Times").also { addTimes(it, time) }
        for (field in listOf("LastModificationTime", "LastAccessTime")) {
            (times.child(field) ?: times.add(field)).text = time
        }
    }

    /**
     * Moves the group [uuid], with everything in it, to the end of the group [target]. The root group
     * stays put, and no group can move into itself or a group inside it.
     */
    fun moveGroup(document: KdbxDocument, uuid: ByteArray, target: ByteArray) {
        val top = topGroup(document)
        val path = findGroupPath(top, uuid)?.takeUnless { inBin(document, top, it.last()) } ?: throw GroupMissingException()
        require(path.size > 1) { "The root group can't move" }
        val group = path.last()
        val destination = findGroup(top, target)?.takeUnless { inBin(document, top, it) } ?: throw GroupMissingException()
        require(findGroup(group, target) == null) { "A group can't move into itself" }
        moveNode(document, group, path[path.size - 2], destination, documentTime(document.header, now()))
    }

    /**
     * Deletes the group [uuid] with everything in it, as KeePass does: it moves to the recycle bin,
     * which is created if the database has none yet. With the recycle bin turned off, or for a group
     * already in it, the group and all it holds are removed and listed under the deleted objects. The
     * root group and the recycle bin itself can't be deleted this way, and a group the bin is in,
     * which may have been moved there elsewhere since the group was shown, throws
     * [GroupHoldsBinException], whether the bin is turned on or off.
     */
    fun deleteGroup(document: KdbxDocument, uuid: ByteArray) {
        val root = document.root.child("Root") ?: throw KdbxException(KdbxFailure.CORRUPT)
        val top = topGroup(document)
        val path = findGroupPath(top, uuid) ?: throw GroupMissingException()
        require(path.size > 1) { "The root group can't be deleted" }
        val group = path.last()
        val parent = path[path.size - 2]
        val meta = document.root.child("Meta")
        val time = documentTime(document.header, now())
        val binUuid = meta?.let(::named)
        val named = binUuid?.let { findGroup(top, it) }
        require(group !== named) { "The recycle bin can't be deleted into itself" }
        // Moved into the bin, the group would hold itself and drop out of the file with all it holds.
        if (binUuid != null && group.childrenNamed("Group").any { findGroup(it, binUuid) != null }) throw GroupHoldsBinException()
        val useBin = meta != null && meta.child("RecycleBinEnabled")?.text?.trim()?.equals("false", ignoreCase = true) != true
        if (useBin) {
            val bin = recycleBin(meta, top, time)
            if (path.none { it === bin }) {
                moveNode(document, group, parent, bin, time)
                return
            }
        }
        parent.children.remove(group)
        purge(root, listOf(group), time)
        dropUnusedAttachments(document)
    }

    /**
     * Moves the group [uuid] out of the recycle bin, with everything in it, back to the group it was
     * deleted from, or to the root group when that group is gone or is in the bin too.
     */
    fun restoreGroup(document: KdbxDocument, uuid: ByteArray) {
        val top = topGroup(document)
        val bin = document.root.child("Meta")?.let(::named)?.let { findGroup(top, it) }
        if (bin == null || bin === top) throw GroupMissingException()
        val path = findGroupPath(bin, uuid)?.takeIf { it.size > 1 } ?: throw GroupMissingException()
        val group = path.last()
        val previous = group.child("PreviousParentGroup")?.text?.let(::decodeUuid)?.let { findGroup(top, it) }
        val outside = previous?.takeIf { candidate -> uuidOf(candidate)?.let { findGroup(bin, it) } == null }
        moveNode(document, group, path[path.size - 2], outside ?: top, documentTime(document.header, now()))
    }

    /** Removes [nodes] for good, listing every entry and group in them under the deleted objects. */
    private fun purge(root: XmlNode, nodes: List<XmlNode>, time: String) {
        val all = mutableListOf<XmlNode>()
        fun collect(node: XmlNode) {
            all.add(node)
            if (node.name == "Group") node.children.filter { it.name == "Entry" || it.name == "Group" }.forEach(::collect)
        }
        nodes.forEach(::collect)
        val deleted = root.child("DeletedObjects") ?: root.add("DeletedObjects")
        for (node in all) {
            val uuid = uuidOf(node)?.takeIf { it.size == 16 } ?: continue
            deleted.add("DeletedObject").apply {
                add("UUID", Base64.getEncoder().encodeToString(uuid))
                add("DeletionTime", time)
            }
        }
        nodes.forEach(XmlNode::clear)
    }

    private fun topGroup(document: KdbxDocument): XmlNode =
        document.root.child("Root")?.child("Group") ?: throw KdbxException(KdbxFailure.CORRUPT)

    /** Whether [node] is the recycle bin or inside it. */
    private fun inBin(document: KdbxDocument, top: XmlNode, node: XmlNode): Boolean {
        val bin = document.root.child("Meta")?.let(::named)?.let { findGroup(top, it) } ?: return false
        if (bin === top) return false
        val uuid = uuidOf(node) ?: return false
        return findGroup(bin, uuid) != null
    }

    /** The groups from [node] down to the group [uuid], itself last. */
    private fun findGroupPath(node: XmlNode, uuid: ByteArray): List<XmlNode>? {
        if (uuidOf(node)?.contentEquals(uuid) == true) return listOf(node)
        for (child in node.childrenNamed("Group")) findGroupPath(child, uuid)?.let { return listOf(node) + it }
        return null
    }

    /**
     * Moves [entry] from [parent] to [target] and notes when. KDBX 4.1 also records where it came
     * from, which is how a restore from the recycle bin finds its group.
     */
    private fun move(document: KdbxDocument, entry: XmlNode, parent: XmlNode, target: XmlNode, time: String) {
        parent.children.remove(entry)
        addEntry(target, entry)
        noteMove(document, entry, parent, time) { node ->
            // Where KeePass writes it: just before the entry's times.
            val at = entry.children.indexOfFirst { it.name == "Times" }
            if (at < 0) entry.children.add(node) else entry.children.add(at, node)
        }
    }

    /** Moves the group [group] from [parent] to the end of [target], noted as [move] notes an entry's move. */
    private fun moveNode(document: KdbxDocument, group: XmlNode, parent: XmlNode, target: XmlNode, time: String) {
        parent.children.remove(group)
        target.children.add(group)
        noteMove(document, group, parent, time) { node ->
            // Where KeePass writes it: after the group's own settings, before its tags, data and contents.
            val after = group.children.indexOfFirst { it.name == "LastTopVisibleEntry" }
            val before = group.children.indexOfFirst { it.name in setOf("Tags", "CustomData", "Entry", "Group") }
            when {
                after >= 0 -> group.children.add(after + 1, node)
                before >= 0 -> group.children.add(before, node)
                else -> group.children.add(node)
            }
        }
    }

    private fun noteMove(document: KdbxDocument, node: XmlNode, parent: XmlNode, time: String, place: (XmlNode) -> Unit) {
        val times = node.child("Times") ?: node.add("Times").also { addTimes(it, time) }
        (times.child("LocationChanged") ?: times.add("LocationChanged")).text = time
        val from = uuidOf(parent) ?: return
        if (document.header.major != 4 || document.header.minor < 1) return
        val previous = node.child("PreviousParentGroup") ?: XmlNode("PreviousParentGroup").also(place)
        previous.text = Base64.getEncoder().encodeToString(from)
    }

    /** A new group as KeePass makes one. */
    private fun newGroup(uuid: ByteArray, name: String, time: String): XmlNode = XmlNode("Group").apply {
        add("UUID", Base64.getEncoder().encodeToString(uuid))
        add("Name", name)
        add("Notes")
        add("IconID", "48")
        addTimes(add("Times"), time)
        add("IsExpanded", "True")
        add("DefaultAutoTypeSequence")
        add("EnableAutoType", "null")
        add("EnableSearching", "null")
        add("LastTopVisibleEntry", Base64.getEncoder().encodeToString(ByteArray(16)))
    }

    /** The recycle bin's UUID as [meta] names it, if the database has one. */
    private fun named(meta: XmlNode): ByteArray? = meta.child("RecycleBinUUID")?.text?.let(::decodeUuid)
        ?.takeIf { uuid -> uuid.size == 16 && uuid.any { it != 0.toByte() } }

    /** The recycle bin Meta names, or a new one in the root group, as KeePass creates it. */
    private fun recycleBin(meta: XmlNode, top: XmlNode, time: String): XmlNode {
        named(meta)?.let { uuid -> findGroup(top, uuid)?.let { return it } }
        val uuid = ByteArray(16).also(random::nextBytes)
        val bin = XmlNode("Group").apply {
            add("UUID", Base64.getEncoder().encodeToString(uuid))
            add("Name", "Recycle Bin")
            add("Notes")
            add("IconID", "43")
            addTimes(add("Times"), time)
            add("IsExpanded", "False")
            add("DefaultAutoTypeSequence")
            add("EnableAutoType", "false")
            add("EnableSearching", "false")
            add("LastTopVisibleEntry", Base64.getEncoder().encodeToString(ByteArray(16)))
        }
        top.children.add(bin)
        (meta.child("RecycleBinUUID") ?: meta.add("RecycleBinUUID")).text = Base64.getEncoder().encodeToString(uuid)
        (meta.child("RecycleBinChanged") ?: meta.add("RecycleBinChanged")).text = time
        return bin
    }

    /** KeePass lists a group's entries before its subgroups. */
    private fun addEntry(group: XmlNode, entry: XmlNode) {
        val firstGroup = group.children.indexOfFirst { it.name == "Group" }
        if (firstGroup < 0) group.children.add(entry) else group.children.add(firstGroup, entry)
    }

    /** The groups from [node] down to the entry [uuid], then the entry. History isn't searched. */
    private fun findPath(node: XmlNode, uuid: ByteArray): List<XmlNode>? {
        for (child in node.children) {
            when (child.name) {
                "Entry" -> if (uuidOf(child)?.contentEquals(uuid) == true) return listOf(node, child)
                "Group" -> findPath(child, uuid)?.let { return listOf(node) + it }
            }
        }
        return null
    }

    /** [node] itself or the group inside it with [uuid]. */
    private fun findGroup(node: XmlNode, uuid: ByteArray): XmlNode? {
        if (uuidOf(node)?.contentEquals(uuid) == true) return node
        for (child in node.childrenNamed("Group")) findGroup(child, uuid)?.let { return it }
        return null
    }

    private fun uuidOf(node: XmlNode): ByteArray? = node.child("UUID")?.text?.let(::decodeUuid)

    private fun decodeUuid(text: String): ByteArray? = runCatching { decodeBase64(text) }.getOrNull()

    /** Copies the entry, without its own history, to the end of its history, within the limit. */
    private fun keepHistory(document: KdbxDocument, entry: XmlNode) {
        val snapshot = entry.deepCopy()
        snapshot.children.removeAll { it.name == "History" }
        val history = entry.child("History") ?: entry.add("History")
        history.children.add(snapshot)
        val limit = document.root.child("Meta")?.child("HistoryMaxItems")?.text?.trim()?.toIntOrNull() ?: 10
        // A negative limit means no limit.
        if (limit < 0) return
        while (history.children.size > limit) history.children.removeAt(0).clear()
    }

    /** The strings an entry element holds now, to merge an edit with: copies the caller wipes. */
    private fun currentFields(entry: XmlNode): List<EntryField> {
        val fields = mutableListOf<EntryField>()
        try {
            for (string in entry.childrenNamed("String")) {
                val name = string.child("Key")?.text ?: throw KdbxException(KdbxFailure.CORRUPT)
                val value = string.child("Value") ?: throw KdbxException(KdbxFailure.CORRUPT)
                val secret = value.secret
                fields.add(EntryField(name, secret?.copyOf() ?: utf8(value.text.orEmpty()), secret != null))
            }
            return fields
        } catch (error: Throwable) {
            fields.forEach { it.value.fill(0) }
            throw error
        }
    }

    private fun copyOf(field: EntryField) = EntryField(field.name, field.value.copyOf(), field.protected)

    /** Replaces the entry's strings where they were, keeping KeePass's element order. */
    private fun setFields(entry: XmlNode, fields: List<EntryField>) {
        var at = entry.children.indexOfFirst { it.name == "String" }
        if (at < 0) {
            at = entry.children.indexOfFirst { it.name in AFTER_STRINGS }.takeIf { it >= 0 } ?: entry.children.size
        }
        val removed = entry.children.filter { it.name == "String" }
        entry.children.removeAll { it.name == "String" }
        removed.forEach(XmlNode::clear)
        at = at.coerceAtMost(entry.children.size)
        val strings = fields.map { field ->
            XmlNode("String").apply {
                add("Key", field.name)
                val value = XmlNode("Value", if (field.protected) mutableListOf("Protected" to "True") else mutableListOf())
                if (field.protected) value.secret = field.value.copyOf()
                else value.text = field.value.toString(Charsets.UTF_8)
                children.add(value)
            }
        }
        entry.children.addAll(at, strings)
    }

    private fun newEntry(uuid: ByteArray, time: String): XmlNode = XmlNode("Entry").apply {
        add("UUID", Base64.getEncoder().encodeToString(uuid))
        add("IconID", "0")
        add("ForegroundColor")
        add("BackgroundColor")
        add("OverrideURL")
        add("Tags")
        addTimes(add("Times"), time)
        add("AutoType").apply {
            add("Enabled", "True")
            add("DataTransferObfuscation", "0")
        }
        add("History")
    }

    private fun addTimes(times: XmlNode, time: String) {
        times.add("CreationTime", time)
        times.add("LastModificationTime", time)
        times.add("LastAccessTime", time)
        times.add("ExpiryTime", time)
        times.add("Expires", "False")
        times.add("UsageCount", "0")
        times.add("LocationChanged", time)
    }

    private companion object {
        val AFTER_STRINGS = setOf("Binary", "AutoType", "History", "CustomData", "QualityCheck", "PreviousParentGroup")
    }
}

/** The largest attachment KeeBerry adds, which keeps a database small enough to save and open again. */
internal const val MAX_ATTACHMENT_BYTES = 32 * 1024 * 1024

/**
 * Saves one entry change to a KDBX 4 database: decrypts [current] with [key], applies the change
 * to the whole document and encrypts it again, keeping everything else as it was.
 */
internal class KdbxSaver(
    private val chaCha20: (ByteArray, ByteArray) -> Cipher = ::platformChaCha20,
    private val checkCancelled: () -> Unit = {},
    private val random: SecureRandom = SecureRandom(),
    private val now: () -> Long = System::currentTimeMillis,
    private val argon2: Argon2Kdf = BouncyCastleArgon2(),
    private val aesKdf: AesKdf = JcaAesKdf,
    private val onStage: (KdbxStage) -> Unit = {},
) {
    private val reader = KdbxReader(chaCha20 = chaCha20, checkCancelled = checkCancelled)

    /** A saved entry change: the new file, the entry's UUID and the fields it now holds, which [clear] wipes. */
    class Saved(val bytes: ByteArray, val uuid: ByteArray, val fields: List<EntryField>) {
        fun clear() = fields.forEach { it.value.fill(0) }
    }

    /** A database encrypted under a new master key, and that key. */
    class Rekeyed(val bytes: ByteArray, val key: KdbxKey)

    /**
     * Encrypts [current], which [key] opens, under a new master key made of whichever of [password],
     * the key file [keyFile] opens and the YubiKey's [challengeResponse] are given, combined as
     * [KdbxReader] combines them. The KDF keeps its settings but gets a new salt, as in KeePass, and
     * the document notes when its master key changed. [keyFile] is read and closed; a KeePass
     * database there, such as [current] itself, throws [DatabaseAsKeyFileException] before the KDF runs.
     */
    fun changeKey(
        current: ByteArray,
        key: KdbxKey,
        password: CharArray?,
        keyFile: (() -> InputStream)? = null,
        challengeResponse: ((ByteArray) -> ByteArray)? = null,
    ): Rekeyed {
        require(password != null || keyFile != null || challengeResponse != null)
        val document = reader.decryptWithKey(ByteArrayInputStream(current), key) { header, payload ->
            KdbxDocument.read(header, payload, chaCha20, checkCancelled)
        }
        if (document.header.major == 3) return changeLegacyKey(current, document, password, keyFile, challengeResponse)
        var transformed: ByteArray? = null
        try {
            val parameters = kdfParametersWithNewSalt(document.header.kdfParameters, random)
            val header = KdbxHeader.read(DataInputStream(ByteArrayInputStream(document.header.rebuilt(mapOf(11 to parameters)))))
            transformed = if (keyFile == null) {
                transformKey(header, password, null, argon2, aesKdf, checkCancelled, challengeResponse, onStage)
            } else openNewKeyFile(keyFile).use {
                transformKey(header, password, it, argon2, aesKdf, checkCancelled, challengeResponse, onStage)
            }
            document.root.child("Meta")?.let { meta ->
                (meta.child("MasterKeyChanged") ?: meta.add("MasterKeyChanged")).text = documentTime(document.header, now())
            }
            val output = ByteArrayOutputStream(current.size + 4096)
            KdbxWriter(random = random, now = now, chaCha20 = chaCha20)
                .save(output, header, transformed, document.binaries, document::write)
            return Rekeyed(output.toByteArray(), KdbxKey(transformed.copyOf()))
        } finally {
            transformed?.fill(0)
            document.clear()
        }
    }

    /**
     * [changeKey] for a KDBX 3 database, which stays KDBX 3. Its master seed and AES-KDF seed are new,
     * the rounds stay, and a YubiKey answers the new master seed, as KDBX 3 asks it. Clears [document].
     */
    private fun changeLegacyKey(
        current: ByteArray,
        document: KdbxDocument,
        password: CharArray?,
        keyFile: (() -> InputStream)?,
        challengeResponse: ((ByteArray) -> ByteArray)?,
    ): Rekeyed {
        var transformed: ByteArray? = null
        var encryptionKey: ByteArray? = null
        try {
            val masterSeed = ByteArray(32).also(random::nextBytes)
            val transformSeed = ByteArray(32).also(random::nextBytes)
            val encoded = document.header.rebuilt(mapOf(4 to masterSeed, 5 to transformSeed))
            val header = KdbxHeader.read(DataInputStream(ByteArrayInputStream(encoded)))
            // KDBX 3 adds the YubiKey's response after the KDF, not to the composite key.
            transformed = if (keyFile == null) {
                transformKey(header, password, null, argon2, aesKdf, checkCancelled, null, onStage)
            } else openNewKeyFile(keyFile).use {
                transformKey(header, password, it, argon2, aesKdf, checkCancelled, null, onStage)
            }
            val digest = MessageDigest.getInstance("SHA-256").apply {
                update(masterSeed)
                if (challengeResponse != null) {
                    checkCancelled()
                    updateYubiKeyResponse(masterSeed, challengeResponse)
                    checkCancelled()
                }
            }
            val finalKey = digest.digest(transformed)
            encryptionKey = finalKey
            document.root.child("Meta")?.let { meta ->
                (meta.child("MasterKeyChanged") ?: meta.add("MasterKeyChanged")).text = documentTime(header, now())
            }
            val output = ByteArrayOutputStream(current.size + 4096)
            KdbxWriter(random = random, now = now, chaCha20 = chaCha20).saveLegacy(output, header, finalKey, document)
            return Rekeyed(output.toByteArray(), KdbxKey(finalKey.copyOf()))
        } finally {
            transformed?.fill(0)
            encryptionKey?.fill(0)
            document.clear()
        }
    }

    /**
     * Stores [fields] in entry [uuid], or in a new entry in [group] when it is null, and changes when it
     * expires if [expiry] is given. With [base], what [fields] were edited from, only the fields that
     * differ from it are stored, over what the entry holds in [current].
     */
    fun save(
        current: ByteArray,
        key: KdbxKey,
        uuid: ByteArray?,
        fields: List<EntryField>,
        group: ByteArray? = null,
        expiry: ExpiryChange? = null,
        base: List<EntryField>? = null,
    ): Saved {
        var stored: StoredEntry? = null
        val bytes = try {
            rewrite(current, key) { stored = EntryEdits(random, now).apply(it, uuid, fields, group, expiry, base) }
        } catch (error: Throwable) {
            stored?.fields?.forEach { it.value.fill(0) }
            throw error
        }
        val entry = checkNotNull(stored)
        return Saved(bytes, entry.uuid, entry.fields)
    }

    /** Deletes entry [uuid], into the recycle bin when the database uses one, no further than [deletion]. */
    fun delete(current: ByteArray, key: KdbxKey, uuid: ByteArray, deletion: Deletion): ByteArray =
        rewrite(current, key) { EntryEdits(random, now).delete(it, uuid, deletion) }

    /** Moves entry [uuid] out of the recycle bin, back to the group it was deleted from. */
    fun restore(current: ByteArray, key: KdbxKey, uuid: ByteArray): ByteArray =
        rewrite(current, key) { EntryEdits(random, now).restore(it, uuid) }

    /** Applies [edit], any of [EntryEdits]' changes, to [current] and encrypts it again. */
    fun edit(current: ByteArray, key: KdbxKey, edit: EntryEdits.(KdbxDocument) -> Unit): ByteArray =
        rewrite(current, key) { EntryEdits(random, now).edit(it) }

    /** Deletes everything in the recycle bin for good, if it still holds just the [expected] entries. */
    fun emptyBin(current: ByteArray, key: KdbxKey, expected: List<String>): ByteArray =
        rewrite(current, key) { EntryEdits(random, now).emptyBin(it, expected) }

    private fun rewrite(current: ByteArray, key: KdbxKey, edit: (KdbxDocument) -> Unit): ByteArray {
        val document = reader.decryptWithKey(ByteArrayInputStream(current), key) { header, payload ->
            KdbxDocument.read(header, payload, chaCha20, checkCancelled)
        }
        // For KDBX 3, the kept key is the final encryption key rather than the KDF's output.
        val transformed = key.transformed()
        try {
            edit(document)
            val output = ByteArrayOutputStream(current.size + 4096)
            val writer = KdbxWriter(random = random, now = now, chaCha20 = chaCha20)
            if (document.header.major == 3) writer.saveLegacy(output, document.header, transformed, document)
            else writer.save(output, document.header, transformed, document.binaries, document::write)
            return output.toByteArray()
        } finally {
            transformed.fill(0)
            document.clear()
        }
    }

    /**
     * The content of the attachment [name] of the entry [uuid] in [current], or of its past [version],
     * which the caller wipes.
     */
    fun attachment(current: ByteArray, key: KdbxKey, uuid: ByteArray, name: String, version: VersionKey? = null): ByteArray =
        read(current, key) { EntryEdits(random, now).attachment(it, uuid, name, version) }

    /** The past versions of the entry [uuid] in [current], which the caller clears. */
    fun history(current: ByteArray, key: KdbxKey, uuid: ByteArray): EntryHistory =
        read(current, key) { EntryEdits(random, now).history(it, uuid) }

    /** Decrypts [current] and returns what [work] finds in it. */
    private fun <T> read(current: ByteArray, key: KdbxKey, work: (KdbxDocument) -> T): T {
        val document = reader.decryptWithKey(ByteArrayInputStream(current), key) { header, payload ->
            KdbxDocument.read(header, payload, chaCha20, checkCancelled)
        }
        try {
            return work(document)
        } finally {
            document.clear()
        }
    }

    /** Opens what [save] wrote, which also shows that it can be read back. */
    fun open(bytes: ByteArray, key: KdbxKey): Database = reader.open(ByteArrayInputStream(bytes), key)
}
