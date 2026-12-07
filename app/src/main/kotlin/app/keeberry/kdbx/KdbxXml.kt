package app.keeberry.kdbx

import java.io.FilterInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.Base64
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.ext.DefaultHandler2

internal open class StrictXmlHandler : DefaultHandler2() {
    override fun startDTD(name: String?, publicId: String?, systemId: String?) {
        throw SAXException("Document types are disabled")
    }

    override fun resolveEntity(publicId: String?, systemId: String?): InputSource {
        throw SAXException("External entities are disabled")
    }

    override fun resolveEntity(name: String?, publicId: String?, baseURI: String?, systemId: String?): InputSource {
        throw SAXException("External entities are disabled")
    }
}

internal fun parseXml(source: InputStream, handler: StrictXmlHandler) {
    val reader = SAXParserFactory.newInstance().newSAXParser().xmlReader
    reader.setFeature("http://xml.org/sax/features/external-general-entities", false)
    reader.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
    reader.setProperty("http://xml.org/sax/properties/lexical-handler", handler)
    reader.contentHandler = handler
    reader.entityResolver = handler
    reader.errorHandler = handler
    // The KDBX reader still needs the stream to check framing and cipher finalization.
    reader.parse(InputSource(object : FilterInputStream(source) {
        override fun close() = Unit
    }))
}

internal fun decodeBase64(text: CharSequence): ByteArray =
    Base64.getDecoder().decode(text.filterNot(Char::isWhitespace).toString())

/**
 * Reads the entries of a decrypted document. [binarySizes] are the sizes of a KDBX 4 database's
 * attachments, from its inner header; a KDBX 3 document keeps its attachments itself, and passes null.
 */
internal fun readDatabaseXml(
    source: InputStream,
    decrypt: ((ByteArray) -> Unit)?,
    legacyHeaderHash: ByteArray?,
    binarySizes: List<Long>? = null,
): Database {
    val handler = DatabaseXml(decrypt, legacyHeaderHash, binarySizes)
    var success = false
    try {
        parseXml(source, handler)
        return handler.database().also { success = true }
    } catch (error: SAXException) {
        val reason = error.cause
        if (reason is KdbxException) throw reason
        throw KdbxException(KdbxFailure.CORRUPT)
    } catch (_: IllegalArgumentException) {
        throw KdbxException(KdbxFailure.CORRUPT)
    } finally {
        if (!success) handler.clear()
    }
}

private class DatabaseXml(
    private val decrypt: ((ByteArray) -> Unit)?,
    private val legacyHeaderHash: ByteArray?,
    private val binarySizes: List<Long>?,
) : StrictXmlHandler() {
    /** [content] marks an attachment's content, which is counted rather than kept. */
    private enum class Tag(val hasText: Boolean = false, val content: Boolean = false) {
        FILE, META, ROOT, GROUP, ENTRY, FIELD, KEY(true), VALUE(true),
        GROUP_NAME(true), GROUP_UUID(true), GROUP_PREVIOUS(true), ENTRY_UUID(true), PREVIOUS_GROUP(true), DATABASE_NAME(true),
        HEADER_HASH(true),
        RECYCLE_BIN_UUID(true), RECYCLE_BIN_ENABLED(true),
        BINARIES, POOL_BINARY(content = true), ENTRY_BINARY, BINARY_KEY(true), BINARY_VALUE(content = true),
        HISTORY, PAST_VERSION, TIMES, EXPIRES(true), EXPIRY_TIME(true),
        OTHER,
    }

    /**
     * [id] is an attachment's ID in a KDBX 3 pool, or the Ref by which an entry names one, and
     * [compressed] says whether the content is gzipped, so its size isn't the stored one.
     */
    private class Element(val tag: Tag, val protected: Boolean, val id: String?, val compressed: Boolean) {
        val text = if (tag.hasText) StringBuilder() else null

        // An attachment's content, and any protected value this reader doesn't keep, are only counted:
        // a protected one has to move the inner stream past its bytes, and the list shows how big an
        // attachment is. Counting them instead of buffering lifts the text limit.
        val skipped = if (!tag.hasText && (protected || tag.content)) Base64Length(strict = protected) else null
    }

    /** An attachment an entry names: by [ref] in the pool, or held in the entry itself, [size] bytes long. */
    private class Attachment(val name: String, val ref: String?, val size: Long?)

    /**
     * The decoded size of base64 text that arrives in pieces. A [strict] count, which the inner stream
     * relies on, is checked as strictly as a decode; any other just has no size if the text is damaged.
     */
    private class Base64Length(private val strict: Boolean) {
        private var symbols = 0L
        private var padding = 0
        private var damaged = false

        fun add(chars: CharArray, start: Int, length: Int) {
            for (index in start until start + length) {
                val char = chars[index]
                when {
                    char.isWhitespace() -> Unit
                    char == '=' -> padding++
                    padding == 0 && (char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' || char == '+' || char == '/') -> symbols++
                    else -> {
                        checkKdbx(!strict)
                        damaged = true
                    }
                }
            }
        }

        fun bytes(): Long? {
            val total = symbols + padding
            val valid = !damaged && total % 4 == 0L && padding <= 2
            checkKdbx(valid || !strict)
            return if (valid) total / 4 * 3 - padding else null
        }
    }

    private class Group {
        var name = ""
        var uuid: ByteArray? = null
        /** The group it was moved from, which a restore from the recycle bin puts it back in. */
        var previous: ByteArray? = null
        /** Entries in it, at any depth, outside the recycle bin unless it's in there itself. */
        var entries = 0
    }

    private val path = ArrayDeque<Element>()
    private val groups = ArrayDeque<Group>()
    // Every group with the groups it sits in, itself last, in document order.
    private val allGroups = mutableListOf<List<Group>>()
    private var recycleBinEnabled = true
    private val entries = mutableListOf<DatabaseEntry>()
    // The groups each entry sat in, so entries in the recycle bin can be told apart once its UUID is known.
    private val entryGroups = mutableListOf<List<Group>>()
    // The group each entry was moved from, which a restore from the recycle bin puts it back in.
    private val previousGroups = mutableListOf<ByteArray?>()
    private var recycleBin: ByteArray? = null
    private var fields = mutableListOf<DatabaseField>()
    private var entryUuid: ByteArray? = null
    private var previousGroup: ByteArray? = null
    private var fieldName: String? = null
    private var fieldValue: ByteArray? = null
    private var fieldProtected = false
    private var name = ""
    private var hasRoot = false
    private var retainedBytes = 0L
    private var retainedFields = 0
    // A KDBX 3 document's attachment pool: the size of each by ID, null if it's compressed.
    private val pool = HashMap<String, Long?>()
    private var attachments = mutableListOf<Attachment>()
    private val entryAttachments = mutableListOf<List<Attachment>>()
    private var attachmentName: String? = null
    private var attachmentRef: String? = null
    private var attachmentSize: Long? = null
    private var hasAttachmentValue = false
    // Past versions of the entry being read, which are counted and otherwise left in the file.
    private var history = 0
    private val entryHistories = mutableListOf<Int>()
    // When the entry being read expires, if its Expires flag is set and its time can be read.
    private var expiresFlag = false
    private var expiryTime: Long? = null

    override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
        val parent = path.lastOrNull()
        checkKdbx(path.size < 128, KdbxFailure.LIMIT)
        checkKdbx(parent?.text == null && parent?.skipped == null)
        val tag = tagFor(parent?.tag, qName)
        when (tag) {
            Tag.ROOT -> {
                checkKdbx(!hasRoot)
                hasRoot = true
            }
            Tag.GROUP -> {
                checkKdbx(allGroups.size < 25_000, KdbxFailure.LIMIT)
                groups.addLast(Group())
                allGroups.add(groups.toList())
            }
            Tag.PAST_VERSION -> history++
            else -> Unit
        }
        val id = when (tag) {
            Tag.POOL_BINARY -> attributes.getValue("ID")
            Tag.BINARY_VALUE -> attributes.getValue("Ref")
            else -> null
        }
        val compressed = "true".equals(attributes.getValue("Compressed"), ignoreCase = true)
        path.addLast(Element(tag, "true".equals(attributes.getValue("Protected"), ignoreCase = true), id, compressed))
    }

    override fun characters(chars: CharArray, start: Int, length: Int) {
        val element = path.lastOrNull() ?: return
        element.skipped?.add(chars, start, length)
        element.text?.let { text ->
            checkKdbx(length <= 4 * 1024 * 1024 - text.length, KdbxFailure.LIMIT)
            text.append(chars, start, length)
        }
    }

    override fun endElement(uri: String, localName: String, qName: String) {
        val element = path.removeLast()
        element.skipped?.let { counted ->
            // A protected count is strict, so it always has a size.
            val bytes = counted.bytes()
            if (element.protected) skipProtected(checkNotNull(bytes))
            if (element.tag.content) recordContent(element, bytes)
        }
        val text = element.text
        if (element.protected && text != null) {
            val bytes = decodeBase64(text)
            var retained = false
            try {
                if (bytes.isNotEmpty()) (decrypt ?: throw KdbxException(KdbxFailure.CORRUPT))(bytes)
                if (element.tag == Tag.VALUE) {
                    setFieldValue(bytes, true)
                    retained = true
                } else if (element.tag.hasText) {
                    recordText(element.tag, bytes.toString(Charsets.UTF_8))
                }
            } finally {
                if (!retained) bytes.fill(0)
            }
        } else if (text != null) {
            try {
                if (element.tag == Tag.VALUE) setFieldValue(utf8(text), false)
                else recordText(element.tag, text.toString())
            } finally {
                text.wipe()
            }
        }

        when (element.tag) {
            Tag.FIELD -> finishField()
            Tag.ENTRY_BINARY -> finishAttachment()
            Tag.ENTRY -> {
                checkKdbx(entries.size < 25_000, KdbxFailure.LIMIT)
                val group = groups.map { it.name }.filter(String::isNotBlank).joinToString(" / ")
                retain(group.length.toLong() * 2)
                val expires = expiryTime.takeIf { expiresFlag }
                entries.add(DatabaseEntry(group, fields, entryUuid, groups.lastOrNull()?.uuid, expires = expires))
                entryGroups.add(groups.toList())
                previousGroups.add(previousGroup)
                entryAttachments.add(attachments)
                entryHistories.add(history)
                history = 0
                expiresFlag = false
                expiryTime = null
                attachments = mutableListOf()
                fields = mutableListOf()
                entryUuid = null
                previousGroup = null
            }
            Tag.GROUP -> groups.removeLast()
            else -> Unit
        }
    }

    /** Moves the inner stream past [count] protected bytes that are not kept. */
    private fun skipProtected(count: Long) {
        if (count == 0L) return
        val decrypt = decrypt ?: throw KdbxException(KdbxFailure.CORRUPT)
        val buffer = ByteArray(minOf(count, 64L * 1024).toInt())
        var remaining = count
        while (remaining > 0) {
            val chunk = if (remaining >= buffer.size) buffer else ByteArray(remaining.toInt())
            decrypt(chunk)
            // The output is keystream, so it doesn't stay in memory.
            chunk.fill(0)
            remaining -= chunk.size
        }
    }

    private fun tagFor(parent: Tag?, name: String): Tag = when (parent) {
        null -> Tag.FILE.also { checkKdbx(name == "KeePassFile") }
        Tag.FILE -> when (name) {
            "Meta" -> Tag.META
            "Root" -> Tag.ROOT
            else -> Tag.OTHER
        }
        Tag.META -> when (name) {
            "DatabaseName" -> Tag.DATABASE_NAME
            "HeaderHash" -> Tag.HEADER_HASH
            "RecycleBinUUID" -> Tag.RECYCLE_BIN_UUID
            "RecycleBinEnabled" -> Tag.RECYCLE_BIN_ENABLED
            "Binaries" -> Tag.BINARIES
            else -> Tag.OTHER
        }
        Tag.BINARIES -> if (name == "Binary") Tag.POOL_BINARY else Tag.OTHER
        Tag.ROOT, Tag.GROUP -> when (name) {
            "Group" -> Tag.GROUP
            "Entry" -> Tag.ENTRY
            "Name" -> if (parent == Tag.GROUP) Tag.GROUP_NAME else Tag.OTHER
            "UUID" -> if (parent == Tag.GROUP) Tag.GROUP_UUID else Tag.OTHER
            "PreviousParentGroup" -> if (parent == Tag.GROUP) Tag.GROUP_PREVIOUS else Tag.OTHER
            else -> Tag.OTHER
        }
        Tag.ENTRY -> when (name) {
            "String" -> Tag.FIELD
            "Binary" -> Tag.ENTRY_BINARY
            "UUID" -> Tag.ENTRY_UUID
            "PreviousParentGroup" -> Tag.PREVIOUS_GROUP
            "History" -> Tag.HISTORY
            "Times" -> Tag.TIMES
            else -> Tag.OTHER
        }
        Tag.TIMES -> when (name) {
            "Expires" -> Tag.EXPIRES
            "ExpiryTime" -> Tag.EXPIRY_TIME
            else -> Tag.OTHER
        }
        Tag.HISTORY -> if (name == "Entry") Tag.PAST_VERSION else Tag.OTHER
        Tag.FIELD -> when (name) {
            "Key" -> Tag.KEY
            "Value" -> Tag.VALUE
            else -> Tag.OTHER
        }
        Tag.ENTRY_BINARY -> when (name) {
            "Key" -> Tag.BINARY_KEY
            "Value" -> Tag.BINARY_VALUE
            else -> Tag.OTHER
        }
        else -> Tag.OTHER
    }

    private fun recordText(tag: Tag, text: String) {
        when (tag) {
            Tag.KEY -> {
                checkKdbx(fieldName == null)
                checkKdbx(text.length <= 1024, KdbxFailure.LIMIT)
                fieldName = text
            }
            // Only the first name counts, and one too long to show leaves the attachment out.
            Tag.BINARY_KEY -> if (attachmentName == null) attachmentName = text.takeIf { it.length <= 1024 }.orEmpty()
            Tag.GROUP_NAME -> {
                checkKdbx(text.length <= 1024, KdbxFailure.LIMIT)
                retain(text.length.toLong() * 2)
                groups.last().name = text
            }
            Tag.GROUP_UUID -> groups.last().uuid = uuidOf(text)
            Tag.GROUP_PREVIOUS -> groups.last().previous = uuidOf(text)
            Tag.ENTRY_UUID -> entryUuid = uuidOf(text)
            Tag.PREVIOUS_GROUP -> previousGroup = uuidOf(text)
            Tag.EXPIRES -> expiresFlag = documentFlag(text)
            // A time that can't be read leaves the entry without an expiry, rather than failing the unlock.
            Tag.EXPIRY_TIME -> expiryTime = parseDocumentTime(text)
            // An all-zero UUID means the database has no recycle bin.
            Tag.RECYCLE_BIN_UUID -> recycleBin = uuidOf(text)?.takeIf { uuid -> uuid.any { it != 0.toByte() } }
            // KeePass treats anything but False as enabled.
            Tag.RECYCLE_BIN_ENABLED -> recycleBinEnabled = !text.trim().equals("false", ignoreCase = true)
            Tag.DATABASE_NAME -> {
                checkKdbx(text.length <= 1024, KdbxFailure.LIMIT)
                name = text
            }
            Tag.HEADER_HASH -> if (legacyHeaderHash != null && text.isNotBlank()) {
                checkKdbx(MessageDigest.isEqual(legacyHeaderHash, decodeBase64(text)))
            }
            else -> Unit
        }
    }

    /**
     * Notes the size of an attachment's content, [bytes] as stored, in the pool or in the entry. Null,
     * like a compressed size, means it isn't known.
     */
    private fun recordContent(element: Element, bytes: Long?) {
        val size = bytes.takeUnless { element.compressed }
        if (element.tag == Tag.POOL_BINARY) {
            element.id?.let { pool[it] = size }
            return
        }
        // Only the first value counts. One naming the pool has no content of its own.
        if (hasAttachmentValue) return
        hasAttachmentValue = true
        attachmentRef = element.id
        attachmentSize = size
    }

    /**
     * Lists the attachment just read. One without a name or a value isn't one KeePass would show, so
     * it's left out rather than failing the unlock, as it was before attachments were listed.
     */
    private fun finishAttachment() {
        val name = attachmentName
        if (!name.isNullOrEmpty() && hasAttachmentValue) {
            checkKdbx(++retainedFields <= 150_000, KdbxFailure.LIMIT)
            retain(name.length.toLong() * 2)
            attachments.add(Attachment(name, attachmentRef, attachmentSize))
        }
        attachmentName = null
        attachmentRef = null
        attachmentSize = null
        hasAttachmentValue = false
    }

    /** What an entry's attachment is called and, once the whole document is read, how big it is. */
    private fun resolve(attachment: Attachment): DatabaseAttachment {
        val ref = attachment.ref ?: return DatabaseAttachment(attachment.name, attachment.size)
        val sizes = binarySizes
        val size = if (sizes != null) ref.trim().toIntOrNull()?.let(sizes::getOrNull) else pool[ref]
        return DatabaseAttachment(attachment.name, size)
    }

    private fun setFieldValue(value: ByteArray, protected: Boolean) {
        if (fieldValue != null) {
            value.fill(0)
            throw KdbxException(KdbxFailure.CORRUPT)
        }
        fieldValue = value
        fieldProtected = protected
    }

    private fun finishField() {
        val key = fieldName ?: throw KdbxException(KdbxFailure.CORRUPT)
        val value = fieldValue ?: throw KdbxException(KdbxFailure.CORRUPT)
        checkKdbx(++retainedFields <= 150_000, KdbxFailure.LIMIT)
        retain(value.size + key.length.toLong() * 2)
        fields.add(DatabaseField(key, value, fieldProtected))
        fieldName = null
        fieldValue = null
    }

    private fun retain(bytes: Long) {
        retainedBytes += bytes
        checkKdbx(retainedBytes <= 24L * 1024 * 1024, KdbxFailure.LIMIT)
    }

    /** Lenient, since a UUID this reader can't decode only means it can't match the recycle bin. */
    private fun uuidOf(text: String): ByteArray? =
        if (text.length > 64) null else runCatching { decodeBase64(text) }.getOrNull()?.takeIf { it.size == 16 }

    /**
     * Keeps the entries in the recycle bin apart from the others. Each names the group a restore puts
     * it in, as [EntryEdits.restore] chooses it: the group it was deleted from, or else the root group.
     * Groups deleted into the bin name theirs the same way, as [EntryEdits.restoreGroup] chooses it.
     */
    fun database(): Database {
        checkKdbx(hasRoot)
        val bin = recycleBin
        fun binned(chain: List<Group>) = bin != null && chain.any { bin.contentEquals(it.uuid) }
        fun pathOf(chain: List<Group>) = chain.map { it.name }.filter(String::isNotBlank).joinToString(" / ")
        val outside = allGroups.filterNot(::binned)
        // A save finds a group or an entry by UUID, the first in document order with it, so only that
        // one can be named. A later group with the same UUID shows as part of the first: its entries and
        // groups are listed there. A later entry with the same UUID can't be changed on its own.
        val seenGroups = HashSet<String>()
        val repeatedGroups = allGroups.map { it.last() }.filter { group ->
            group.uuid?.let { !seenGroups.add(it.hexString()) } == true
        }.toSet()
        val seenEntries = HashSet<String>()
        val live = mutableListOf<DatabaseEntry>()
        val inBin = mutableListOf<DatabaseEntry>()
        entries.forEachIndexed { index, read ->
            val id = read.uuid
            val attachments = entryAttachments[index].map(::resolve)
            val unique = id == null || seenEntries.add(id.hexString())
            val entry = DatabaseEntry(
                read.group, read.fields, if (unique) id else null, read.groupUuid, attachments, entryHistories[index], read.expires,
            )
            val chain = entryGroups[index]
            // Deleted entries count toward the groups in the bin only, not toward the root group.
            chain.filter { !binned(chain) || binned(chain.subList(0, chain.indexOf(it) + 1)) }.forEach { it.entries++ }
            if (!binned(chain)) {
                live.add(entry)
                return@forEachIndexed
            }
            val previous = previousGroups[index]
            val target = previous?.let { uuid -> outside.firstOrNull { uuid.contentEquals(it.last().uuid) } }
                ?: allGroups.first()
            inBin.add(DatabaseEntry(pathOf(target), entry.fields, entry.uuid, target.last().uuid, entry.attachments, entry.history, entry.expires))
        }
        // The groups the recycle bin is in, at any depth.
        val holdingBin = if (bin == null) emptySet() else {
            allGroups.filter { bin.contentEquals(it.last().uuid) }.flatMapTo(HashSet()) { it.dropLast(1) }
        }
        val groups = outside.mapNotNull { chain ->
            // A group without a valid UUID can't be named in a save.
            val group = chain.last()
            val uuid = group.uuid ?: return@mapNotNull null
            if (group in repeatedGroups) return@mapNotNull null
            DatabaseGroup(
                uuid, pathOf(chain), chain.size - 1, group.name, chain.getOrNull(chain.size - 2)?.uuid, group.entries,
                holdsRecycleBin = group in holdingBin,
            )
        }
        // The bin's own subgroups, each the top of something deleted.
        val deletedGroups = if (bin == null) emptyList() else allGroups.mapNotNull { chain ->
            val group = chain.last()
            val uuid = group.uuid ?: return@mapNotNull null
            if (group in repeatedGroups) return@mapNotNull null
            if (chain.size < 2 || !bin.contentEquals(chain[chain.size - 2].uuid)) return@mapNotNull null
            val previous = group.previous
            val target = previous?.let { id -> outside.firstOrNull { id.contentEquals(it.last().uuid) } } ?: allGroups.first()
            BinnedGroup(uuid, group.name, group.entries, pathOf(target))
        }
        return Database(name, live, groups = groups, recycleBin = recycleBinEnabled, binned = inBin, binnedGroups = deletedGroups)
    }

    fun clear() {
        entries.forEach(DatabaseEntry::clear)
        fields.forEach(DatabaseField::clear)
        fieldValue?.fill(0)
        path.forEach { it.text?.wipe() }
    }

    private fun StringBuilder.wipe() {
        for (index in indices) setCharAt(index, '\u0000')
        setLength(0)
    }
}
