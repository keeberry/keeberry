package app.keeberry.kdbx

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.ChaCha20ParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentsTest {
    // The JVM names the initial counter explicitly. Android Conscrypt starts at zero.
    private val jvmChaCha = { key: ByteArray, nonce: ByteArray ->
        Cipher.getInstance("ChaCha20").apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "ChaCha20"), ChaCha20ParameterSpec(nonce, 0))
        }
    }

    private val reader = KdbxReader(chaCha20 = jvmChaCha)
    private val saver = KdbxSaver(chaCha20 = jvmChaCha, now = { 1_700_000_000_000L })

    // What KeePassXC 2.8's keepassxc-cli attachment-import added to the fixtures' sample entry.
    private val note = "hello attachment\n".toByteArray()
    private val blob = ByteArray(3000) { (it * 7).toByte() }

    @Test
    fun listsAndOpensKeePassXcAttachments() {
        for (file in listOf("attachments-modern.kdbx", "attachments-legacy.kdbx")) {
            val bytes = bytes(file)
            open(bytes).use { database ->
                val entry = database.entries.single { it.title == "Sample entry" }
                // KeePassXC lists them by name in KDBX 4.
                assertEquals(file, listOf("blob.bin", "note.txt"), entry.attachments.map { it.name }.sorted())
                assertArrayEquals(file, note, saver.attachment(bytes, database.key!!, entry.uuid!!, "note.txt"))
                assertArrayEquals(file, blob, saver.attachment(bytes, database.key, entry.uuid, "blob.bin"))
            }
        }
        // KDBX 4 lists their sizes up front; KDBX 3 compresses them, so only unpacking would tell.
        open(bytes("attachments-modern.kdbx")).use { database ->
            val attachments = database.entries.single { it.title == "Sample entry" }.attachments
            assertEquals(mapOf("note.txt" to 17L, "blob.bin" to 3000L), attachments.associate { it.name to it.size })
        }
        open(bytes("attachments-legacy.kdbx")).use { database ->
            assertEquals(listOf(null, null), database.entries.single().attachments.map { it.size })
        }
    }

    @Test
    fun attachesAndRemovesInBothFormats() {
        for (file in listOf("modern-argon2id.kdbx", "password.kdbx")) {
            val original = bytes(file)
            open(original).use { database ->
                val uuid = database.entries.first().uuid!!
                val key = database.key!!
                val attached = saver.edit(original, key) { attach(it, uuid, "report.pdf", blob) }
                open(attached).use { reopened ->
                    val entry = reopened.entries.first { it.uuid.contentEquals(uuid) }
                    assertEquals(file, listOf("report.pdf"), entry.attachments.map { it.name })
                    if (file.startsWith("modern")) assertEquals(3000L, entry.attachments.single().size)
                }
                assertArrayEquals(file, blob, saver.attachment(attached, key, uuid, "report.pdf"))

                val removed = saver.edit(attached, key) { detach(it, uuid, "report.pdf") }
                open(removed).use { reopened ->
                    assertTrue(file, reopened.entries.first { it.uuid.contentEquals(uuid) }.attachments.isEmpty())
                }
                assertThrows(AttachmentMissingException::class.java) { saver.attachment(removed, key, uuid, "report.pdf") }
                // The version before the removal keeps it, as KeePass keeps it.
                val document = document(removed, key)
                val entry = entries(document.root).first()
                val past = entry.child("History")!!.childrenNamed("Entry").last()
                assertEquals(file, listOf("report.pdf"), past.childrenNamed("Binary").map { it.child("Key")!!.text })
                document.clear()
            }
        }
    }

    @Test
    fun replacesAnAttachmentWithTheSameName() {
        val original = bytes("attachments-modern.kdbx")
        open(original).use { database ->
            val uuid = database.entries.single { it.title == "Sample entry" }.uuid!!
            val replaced = saver.edit(original, database.key!!) { attach(it, uuid, "note.txt", "new note".toByteArray()) }
            open(replaced).use { reopened ->
                // It stays where it was, and isn't listed twice.
                assertEquals(listOf("blob.bin", "note.txt"), reopened.entries.single { it.uuid.contentEquals(uuid) }.attachments.map { it.name })
            }
            assertArrayEquals("new note".toByteArray(), saver.attachment(replaced, database.key, uuid, "note.txt"))
        }
    }

    @Test
    fun storesTheSameContentOnceInKdbx4() {
        val original = bytes("attachments-modern.kdbx")
        open(original).use { database ->
            val uuid = database.entries.single { it.title == "Sample entry" }.uuid!!
            val key = database.key!!
            val copied = saver.edit(original, key) { attach(it, uuid, "copy.bin", blob) }
            val document = document(copied, key)
            assertEquals(2, document.binaries.size)
            document.clear()
            assertArrayEquals(blob, saver.attachment(copied, key, uuid, "copy.bin"))
        }
    }

    @Test
    fun dropsAttachmentsNothingUsesAndKeepsTheRestOpening() {
        for (file in listOf("attachments-modern.kdbx", "attachments-legacy.kdbx")) {
            val key = open(bytes(file)).use { it.key!!.copy() }
            // Without history, a removed attachment isn't used by anything.
            val original = rewrite(bytes(file), key) { document ->
                val meta = document.root.child("Meta")!!
                (meta.child("HistoryMaxItems") ?: meta.add("HistoryMaxItems")).text = "0"
            }
            val uuid = open(original).use { database -> database.entries.single { it.title == "Sample entry" }.uuid!! }
            val removed = saver.edit(original, key) { detach(it, uuid, "note.txt") }
            val document = document(removed, key)
            if (file.contains("modern")) assertEquals(file, 1, document.binaries.size)
            else assertEquals(file, 1, document.root.child("Meta")!!.child("Binaries")!!.childrenNamed("Binary").size)
            document.clear()
            // The one left is still found, numbered again in KDBX 4.
            assertArrayEquals(file, blob, saver.attachment(removed, key, uuid, "blob.bin"))
            open(removed).use { database ->
                assertEquals(file, listOf("blob.bin"), database.entries.single { it.uuid.contentEquals(uuid) }.attachments.map { it.name })
            }
            key.close()
        }
    }

    @Test
    fun deletingForGoodTakesTheAttachmentsOutOfTheFile() {
        for (file in listOf("attachments-modern.kdbx", "attachments-legacy.kdbx")) {
            val original = bytes(file)
            val key = open(original).use { it.key!!.copy() }
            val uuid = open(original).use { database -> database.entries.single { it.title == "Sample entry" }.uuid!! }
            val others = pooled(original, key)

            // Deleted twice: into the recycle bin, then for good.
            val binned = saver.edit(original, key) { delete(it, uuid, Deletion.TO_BIN) }
            assertEquals(file, others, pooled(binned, key))
            assertEquals(file, others - 2, pooled(saver.edit(binned, key) { delete(it, uuid, Deletion.FROM_BIN) }, key))

            // Deleted with everything else in the bin.
            val emptied = saver.edit(binned, key) { emptyBin(it, listOf(uuid.hexString())) }
            assertEquals(file, others - 2, pooled(emptied, key))

            // Deleted with the group it's in, once that group is no longer the bin and the bin is off.
            val unbinned = rewrite(binned, key) { document ->
                val meta = document.root.child("Meta")!!
                (meta.child("RecycleBinEnabled") ?: meta.add("RecycleBinEnabled")).text = "False"
                meta.child("RecycleBinUUID")!!.text = "AAAAAAAAAAAAAAAAAAAAAA=="
            }
            val group = document(binned, key).let { document ->
                val id = decodeBase64(document.root.child("Meta")!!.child("RecycleBinUUID")!!.text!!)
                document.clear()
                id
            }
            assertEquals(file, others - 2, pooled(saver.edit(unbinned, key) { deleteGroup(it, group) }, key))
            key.close()
        }
    }

    @Test
    fun anEditThatTrimsTheHistoryTakesItsAttachmentsOutOfTheFile() {
        for (file in listOf("attachments-modern.kdbx", "attachments-legacy.kdbx")) {
            val key = open(bytes(file)).use { it.key!!.copy() }
            val original = rewrite(bytes(file), key) { document ->
                val meta = document.root.child("Meta")!!
                (meta.child("HistoryMaxItems") ?: meta.add("HistoryMaxItems")).text = "1"
                entries(document.root).forEach { entry -> entry.children.removeAll { it.name == "History" } }
            }
            val uuid = open(original).use { database -> database.entries.single { it.title == "Sample entry" }.uuid!! }
            // The version before the removal still holds the note, until an edit pushes it out.
            val removed = saver.edit(original, key) { detach(it, uuid, "note.txt") }
            assertEquals(file, 2, pooled(removed, key))
            val fields = listOf(EntryField("Title", "Sample entry".toByteArray(), false))
            val edited = saver.edit(removed, key) { apply(it, uuid, fields) }
            assertEquals(file, 1, pooled(edited, key))
            assertArrayEquals(file, blob, saver.attachment(edited, key, uuid, "blob.bin"))
            key.close()
        }
    }

    @Test
    fun anAttachmentThatIsGoneIsReportedAsMissing() {
        val original = bytes("attachments-modern.kdbx")
        open(original).use { database ->
            val uuid = database.entries.single { it.title == "Sample entry" }.uuid!!
            val key = database.key!!
            assertThrows(AttachmentMissingException::class.java) { saver.attachment(original, key, uuid, "other.txt") }
            assertThrows(AttachmentMissingException::class.java) { saver.edit(original, key) { detach(it, uuid, "other.txt") } }
            assertThrows(EntryMissingException::class.java) { saver.attachment(original, key, ByteArray(16), "note.txt") }
        }
    }

    @Test
    fun anEntryWithoutAttachmentsListsNone() {
        open(bytes("modern-argon2id.kdbx")).use { database -> assertTrue(database.entries.all { it.attachments.isEmpty() }) }
        assertNull(open(bytes("attachments-legacy.kdbx")).use { it.entries.single().attachments.first().size })
    }

    @Test
    fun oddAttachmentsDontStopTheDatabaseOpening() {
        // A damaged pool entry, an attachment without content and one without a name, as no KeePass
        // app writes them, opened before attachments were listed and still do.
        val xml = "<KeePassFile><Meta><Binaries><Binary ID=\"0\">not base64!</Binary><Binary ID=\"1\">aGk=</Binary>" +
            "</Binaries></Meta><Root><Group><Name>Root</Name><Entry><String><Key>Title</Key><Value>Odd</Value></String>" +
            "<Binary><Key>damaged.bin</Key><Value Ref=\"0\" /></Binary>" +
            "<Binary><Key>hi.txt</Key><Value Ref=\"1\" /></Binary>" +
            "<Binary><Key>empty</Key></Binary>" +
            "<Binary><Value Ref=\"1\" /></Binary>" +
            "<Binary><Key>inline.txt</Key><Value>aGVsbG8=</Value></Binary>" +
            "</Entry></Group></Root></KeePassFile>"
        readDatabaseXml(xml.byteInputStream(), null, null).use { database ->
            val attachments = database.entries.single().attachments
            assertEquals(listOf("damaged.bin", "hi.txt", "inline.txt"), attachments.map { it.name })
            assertEquals(listOf(null, 2L, 5L), attachments.map { it.size })
        }
    }

    private fun open(bytes: ByteArray): Database = reader.open(bytes.inputStream(), "fixture-only".toCharArray())

    private fun bytes(name: String): ByteArray = checkNotNull(javaClass.getResourceAsStream("/kdbx/$name")).use { it.readBytes() }

    private fun document(bytes: ByteArray, key: KdbxKey): KdbxDocument =
        reader.decryptWithKey(ByteArrayInputStream(bytes), key) { header, payload ->
            KdbxDocument.read(header, payload, jvmChaCha) {}
        }

    /** How many attachments the file holds, in KDBX 4's inner header or KDBX 3's Meta. */
    private fun pooled(bytes: ByteArray, key: KdbxKey): Int {
        val document = document(bytes, key)
        val count = if (document.header.major == 3) {
            document.root.child("Meta")?.child("Binaries")?.childrenNamed("Binary")?.size ?: 0
        } else {
            document.binaries.size
        }
        document.clear()
        return count
    }

    private fun rewrite(bytes: ByteArray, key: KdbxKey, edit: (KdbxDocument) -> Unit): ByteArray {
        val document = document(bytes, key)
        edit(document)
        val output = ByteArrayOutputStream()
        val transformed = key.transformed()
        val writer = KdbxWriter(chaCha20 = jvmChaCha)
        if (document.header.major == 3) writer.saveLegacy(output, document.header, transformed, document)
        else writer.save(output, document.header, transformed, document.binaries, document::write)
        document.clear()
        transformed.fill(0)
        return output.toByteArray()
    }

    private fun entries(node: XmlNode): List<XmlNode> = node.children.flatMap { child ->
        when (child.name) {
            "Entry" -> listOf(child)
            "Group", "Root" -> entries(child)
            else -> emptyList()
        }
    }
}
