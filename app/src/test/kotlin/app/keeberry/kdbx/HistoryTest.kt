package app.keeberry.kdbx

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.ChaCha20ParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryTest {
    // The JVM names the initial counter explicitly. Android Conscrypt starts at zero.
    private val jvmChaCha = { key: ByteArray, nonce: ByteArray ->
        Cipher.getInstance("ChaCha20").apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "ChaCha20"), ChaCha20ParameterSpec(nonce, 0))
        }
    }

    private val now = 1_700_000_000_000L
    private val reader = KdbxReader(chaCha20 = jvmChaCha)
    private val saver = KdbxSaver(chaCha20 = jvmChaCha, now = { now })

    // keepassxc-cli 2.8 added "History entry" to a copy of each format's fixture as alice, attached
    // note.txt, changed the user to bob, removed the attachment and renamed the entry "Renamed entry",
    // leaving four past versions.
    private val note = "note v1\n".toByteArray()
    private val fixtures = listOf("history-modern.kdbx", "history-legacy.kdbx")

    @Test
    fun readsTheHistoryKeePassXcWrote() {
        for (file in fixtures) {
            val bytes = bytes(file)
            open(bytes).use { database ->
                val entry = database.entries.single { it.title == "Renamed entry" }
                assertEquals(file, 4, entry.history)
                val history = saver.history(bytes, database.key!!, entry.uuid!!)
                val versions = history.versions
                assertEquals(file, List(4) { "History entry" }, versions.map { it.entry.title })
                assertEquals(file, listOf("alice", "alice", "bob", "bob"), versions.map { field(it.entry, "UserName") })
                val password = versions.first().entry.fields.single { it.name == "Password" }
                assertTrue(file, password.protected)
                assertEquals(file, "first-password", password.text())
                assertEquals(file, listOf(emptyList(), listOf("note.txt"), listOf("note.txt"), emptyList()), versions.map { version ->
                    version.entry.attachments.map { it.name }
                })
                // KDBX 3 compresses attachments, so only unpacking would tell their size.
                assertEquals(file, if (file.contains("modern")) 8L else null, versions[1].entry.attachments.single().size)
                // Oldest first, each a little later, and the entry itself later still.
                val times = versions.map { checkNotNull(it.modified) } + checkNotNull(history.modified)
                assertEquals(file, times.sorted(), times)
                assertEquals(file, times.size, times.toSet().size)
                assertArrayEquals(file, note, saver.attachment(bytes, database.key, entry.uuid, "note.txt", versions[1].key))
                history.clear()
            }
        }
    }

    @Test
    fun countsAndListsPastVersionsInBothFormats() {
        for (file in listOf("modern-argon2id.kdbx", "password.kdbx")) {
            val original = bytes(file)
            open(original).use { database ->
                val entry = database.entries.first()
                val uuid = entry.uuid!!
                val key = database.key!!
                val before = entry.history
                val title = entry.title
                val once = saver.save(original, key, uuid, fields("Second", "user", "pass-2")).bytes
                val twice = saver.save(once, key, uuid, fields("Third", "user", "pass-3")).bytes
                open(twice).use { reopened ->
                    assertEquals(file, before + 2, reopened.entries.first { it.uuid.contentEquals(uuid) }.history)
                }
                val history = saver.history(twice, key, uuid)
                assertEquals(file, listOf(title, "Second"), history.versions.takeLast(2).map { it.entry.title })
                assertEquals(file, "pass-2", history.versions.last().entry.fields.single { it.name == "Password" }.text())
                // KeeBerry stored the second version at its clock's time, in either format's way.
                assertEquals(file, now, history.versions.last().modified)
                assertEquals(file, now, history.modified)
                history.clear()
            }
        }
    }

    @Test
    fun restoresAPastVersionAndKeepsTheCurrentOneInTheHistory() {
        for (file in fixtures) {
            val original = bytes(file)
            open(original).use { database ->
                val entry = database.entries.single { it.title == "Renamed entry" }
                val uuid = entry.uuid!!
                val key = database.key!!
                val history = saver.history(original, key, uuid)
                val restored = saver.edit(original, key) { restoreVersion(it, uuid, history.versions[1].key) }
                history.clear()
                open(restored).use { reopened ->
                    assertEquals(file, database.entries.size, reopened.entries.size)
                    val current = reopened.entries.single { it.uuid.contentEquals(uuid) }
                    assertEquals(file, "History entry", current.title)
                    assertEquals(file, "alice", field(current, "UserName"))
                    assertEquals(file, "first-password", field(current, "Password"))
                    assertEquals(file, listOf("note.txt"), current.attachments.map { it.name })
                    assertEquals(file, 5, current.history)
                }
                assertArrayEquals(file, note, saver.attachment(restored, key, uuid, "note.txt"))
                val after = saver.history(restored, key, uuid)
                assertEquals(file, "Renamed entry", after.versions.last().entry.title)
                assertEquals(file, now, after.modified)
                after.clear()
                // It keeps its creation time, and the password stays protected.
                val earlier = document(original, key)
                val before = entryNode(earlier, uuid)
                val document = document(restored, key)
                val node = entryNode(document, uuid)
                assertEquals(file, before.child("Times")!!.child("CreationTime")!!.text, node.child("Times")!!.child("CreationTime")!!.text)
                val password = node.childrenNamed("String").single { it.child("Key")!!.text == "Password" }.child("Value")!!
                assertTrue(file, password.protected)
                earlier.clear()
                document.clear()
            }
        }
    }

    @Test
    fun restoresAKdbx3VersionWithItsExpiry() {
        val file = "password.kdbx"
        val key = open(bytes(file)).use { it.key!!.copy() }
        // A version that expired, which a restore brings back with its fields.
        val original = rewrite(bytes(file), key) { document ->
            val times = entries(document.root).first().child("Times")!!
            (times.child("Expires") ?: times.add("Expires")).text = "True"
            (times.child("ExpiryTime") ?: times.add("ExpiryTime")).text = "2030-01-01T00:00:00Z"
        }
        val uuid = open(original).use { it.entries.first().uuid!! }
        val fields = open(original).use { database -> database.entries.first().fields.map { it.name to it.text() } }
        val saved = saver.save(original, key, uuid, fields("Changed", "user", "pass")).bytes
        val edited = rewrite(saved, key) { document ->
            entries(document.root).first().child("Times")!!.child("Expires")!!.text = "False"
        }
        val history = saver.history(edited, key, uuid)
        val restored = saver.edit(edited, key) { restoreVersion(it, uuid, history.versions.last().key) }
        history.clear()
        open(restored).use { reopened ->
            assertEquals(fields, reopened.entries.first { it.uuid.contentEquals(uuid) }.fields.map { it.name to it.text() })
        }
        val document = document(restored, key)
        val times = entries(document.root).first().child("Times")!!
        assertEquals("True", times.child("Expires")!!.text)
        assertEquals("2030-01-01T00:00:00Z", times.child("ExpiryTime")!!.text)
        assertEquals(isoTime(now), times.child("LastModificationTime")!!.text)
        document.clear()
        key.close()
    }

    @Test
    fun aRestoreStaysWithinTheHistoryLimit() {
        val bytes = bytes("history-modern.kdbx")
        val key = open(bytes).use { it.key!!.copy() }
        val original = rewrite(bytes, key) { document ->
            document.root.child("Meta")!!.child("HistoryMaxItems")!!.text = "4"
        }
        val uuid = open(original).use { database -> database.entries.single { it.title == "Renamed entry" }.uuid!! }
        val history = saver.history(original, key, uuid)
        // The oldest version, which keeping the current one pushes out of the history.
        val restored = saver.edit(original, key) { restoreVersion(it, uuid, history.versions.first().key) }
        history.clear()
        open(restored).use { reopened ->
            val entry = reopened.entries.single { it.uuid.contentEquals(uuid) }
            assertEquals("alice", field(entry, "UserName"))
            assertTrue(entry.attachments.isEmpty())
            assertEquals(4, entry.history)
        }
        key.close()
    }

    @Test
    fun deletesOneVersionThenAllAndDropsTheAttachmentsOnlyTheyUsed() {
        for (file in fixtures) {
            val original = bytes(file)
            open(original).use { database ->
                val uuid = database.entries.single { it.title == "Renamed entry" }.uuid!!
                val key = database.key!!
                val history = saver.history(original, key, uuid)
                val one = saver.edit(original, key) { deleteVersion(it, uuid, history.versions[1].key) }
                history.clear()
                val left = saver.history(one, key, uuid)
                assertEquals(file, listOf("alice", "bob", "bob"), left.versions.map { field(it.entry, "UserName") })
                assertEquals(file, listOf(0, 1, 2), left.versions.map { it.key.index })
                // Another version still has the attachment.
                assertEquals(file, 1, pooled(one, key))
                val none = saver.edit(one, key) { deleteHistory(it, uuid, left.versions.map { version -> version.key.stamp }) }
                left.clear()
                open(none).use { reopened ->
                    val entry = reopened.entries.single { it.uuid.contentEquals(uuid) }
                    assertEquals(file, 0, entry.history)
                    assertEquals(file, "Renamed entry", entry.title)
                }
                assertEquals(file, 0, pooled(none, key))
                assertTrue(file, saver.history(none, key, uuid).versions.isEmpty())
            }
        }
    }

    @Test
    fun refusesToChangeAHistoryThatChangedSinceItWasShown() {
        val original = bytes("history-modern.kdbx")
        open(original).use { database ->
            val uuid = database.entries.single { it.title == "Renamed entry" }.uuid!!
            val key = database.key!!
            val history = saver.history(original, key, uuid)
            val first = history.versions.first().key
            val moved = VersionKey(first.index + 1, first.stamp)
            assertThrows(HistoryChangedException::class.java) { saver.edit(original, key) { restoreVersion(it, uuid, moved) } }
            assertThrows(HistoryChangedException::class.java) { saver.edit(original, key) { deleteVersion(it, uuid, VersionKey(9, first.stamp)) } }
            assertThrows(HistoryChangedException::class.java) { saver.attachment(original, key, uuid, "note.txt", moved) }
            val seen = history.versions.drop(1).map { it.key.stamp }
            assertThrows(HistoryChangedException::class.java) { saver.edit(original, key) { deleteHistory(it, uuid, seen) } }
            assertThrows(EntryMissingException::class.java) { saver.history(original, key, ByteArray(16)) }
            history.clear()
        }
    }

    @Test
    fun countsTheHistoryOfEntriesInTheRecycleBin() {
        val original = bytes("recycle-bin.kdbx")
        open(original).use { database ->
            val entry = database.binned.first()
            val saved = saver.save(original, database.key!!, entry.uuid, entry.fields.map { EntryField(it.name, it.text().toByteArray(), it.protected) })
            open(saved.bytes).use { reopened ->
                assertEquals(entry.history + 1, reopened.binned.first { it.uuid.contentEquals(entry.uuid) }.history)
            }
        }
    }

    @Test
    fun parsesTimesInEitherFormat() {
        assertEquals(now, parseDocumentTime(isoTime(now)))
        assertEquals(now, parseDocumentTime(kdbxTime(now)))
        assertEquals(now, parseDocumentTime(" " + kdbxTime(now) + "\n"))
        assertNull(parseDocumentTime(""))
        assertNull(parseDocumentTime("yesterday"))
        assertNull(parseDocumentTime("AAAA"))
        assertNotNull(parseDocumentTime("2024-02-29T12:00:00Z"))
    }

    private fun field(entry: DatabaseEntry, name: String): String? = entry.fields.firstOrNull { it.name == name }?.text()

    private fun fields(title: String, user: String, password: String) = listOf(
        EntryField("Title", title.toByteArray(), false),
        EntryField("UserName", user.toByteArray(), false),
        EntryField("Password", password.toByteArray(), true),
    )

    private fun open(bytes: ByteArray): Database = reader.open(bytes.inputStream(), "fixture-only".toCharArray())

    private fun bytes(name: String): ByteArray = checkNotNull(javaClass.getResourceAsStream("/kdbx/$name")).use { it.readBytes() }

    private fun document(bytes: ByteArray, key: KdbxKey): KdbxDocument =
        reader.decryptWithKey(ByteArrayInputStream(bytes), key) { header, payload ->
            KdbxDocument.read(header, payload, jvmChaCha) {}
        }

    private fun entryNode(document: KdbxDocument, uuid: ByteArray): XmlNode = entries(document.root).single { entry ->
        decodeBase64(entry.child("UUID")!!.text!!).contentEquals(uuid)
    }

    /** How many attachments the database holds, in KDBX 4's inner header or KDBX 3's Meta. */
    private fun pooled(bytes: ByteArray, key: KdbxKey): Int {
        val document = document(bytes, key)
        val count = if (document.header.major == 3) {
            document.root.child("Meta")!!.child("Binaries")?.childrenNamed("Binary")?.size ?: 0
        } else document.binaries.size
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
