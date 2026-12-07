package app.keeberry.kdbx

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Instant
import javax.crypto.Cipher
import javax.crypto.spec.ChaCha20ParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpiryTest {
    // The JVM names the initial counter explicitly. Android Conscrypt starts at zero.
    private val jvmChaCha = { key: ByteArray, nonce: ByteArray ->
        Cipher.getInstance("ChaCha20").apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "ChaCha20"), ChaCha20ParameterSpec(nonce, 0))
        }
    }

    private val now = 1_700_000_000_000L
    private val reader = KdbxReader(chaCha20 = jvmChaCha)
    private val saver = KdbxSaver(chaCha20 = jvmChaCha, now = { now })

    private val year2020 = Instant.parse("2020-01-01T00:00:00Z").toEpochMilli()
    private val year2099 = Instant.parse("2099-01-01T00:00:00Z").toEpochMilli()

    @Test
    fun readsTheExpiryKeePassXcWrote() {
        // keepassxc-cli 2.8 imported a copy of modern-argon2id.kdbx with "Sample entry" set to expire
        // at the start of 2020 and "Second entry" at the start of 2099, and saved it as KDBX 3.1.
        open(bytes("expiry-legacy.kdbx")).use { database ->
            val sample = database.entries.single { it.title == "Sample entry" }
            val second = database.entries.single { it.title == "Second entry" }
            assertEquals(year2020, sample.expires)
            assertEquals(year2099, second.expires)
            assertTrue(sample.expired(now))
            assertFalse(second.expired(now))
            // Its past version, which doesn't expire, doesn't change what the entry says.
            assertEquals(1, sample.history)
        }
    }

    @Test
    fun anEntryWithoutAnExpiryHasNone() {
        open(bytes("modern-argon2id.kdbx")).use { database ->
            assertTrue(database.entries.all { it.expires == null && !it.expired(now) })
        }
    }

    @Test
    fun readsEitherTimeFormatAndAnyWayOfSayingTrue() {
        fun expiresWith(flag: String, time: String): Long? {
            val xml = "<KeePassFile><Root><Group><Name>Root</Name><Entry><String><Key>Title</Key><Value>A</Value></String>" +
                "<Times><ExpiryTime>$time</ExpiryTime><Expires>$flag</Expires></Times>" +
                "<History><Entry><Times><ExpiryTime>${kdbxTime(year2099)}</ExpiryTime><Expires>True</Expires></Times></Entry></History>" +
                "</Entry></Group></Root></KeePassFile>"
            return readDatabaseXml(xml.byteInputStream(), null, null).use { it.entries.single().expires }
        }
        assertEquals(year2020, expiresWith("True", kdbxTime(year2020)))
        assertEquals(year2020, expiresWith("true", "2020-01-01T00:00:00Z"))
        assertEquals(year2020, expiresWith("1", kdbxTime(year2020)))
        // A past version's expiry isn't the entry's.
        assertNull(expiresWith("False", kdbxTime(year2020)))
        assertNull(expiresWith("0", kdbxTime(year2020)))
        // A time that can't be read leaves the entry without an expiry rather than failing the unlock.
        assertNull(expiresWith("True", "not a time"))
        assertNull(expiresWith("True", ""))
    }

    @Test
    fun setsChangesAndClearsTheExpiryInBothFormats() {
        for (file in listOf("modern-argon2id.kdbx", "password.kdbx")) {
            val original = bytes(file)
            val key = open(original).use { it.key!!.copy() }
            val (uuid, fields) = open(original).use { database ->
                val entry = database.entries.first()
                entry.uuid!! to entry.fields.map { EntryField(it.name, it.text().toByteArray(), it.protected) }
            }
            val set = saver.save(original, key, uuid, fields, expiry = ExpiryChange(year2099)).bytes
            open(set).use { assertEquals(file, year2099, it.entry(uuid).expires) }
            // Stored the way each format stores times, as KeePass writes them.
            assertEquals(file, if (file.startsWith("modern")) kdbxTime(year2099) else "2099-01-01T00:00:00Z", times(set, key, uuid).first)

            val changed = saver.save(set, key, uuid, fields, expiry = ExpiryChange(year2020)).bytes
            open(changed).use { assertEquals(file, year2020, it.entry(uuid).expires) }

            // Saving without a change leaves it as it was.
            val kept = saver.save(changed, key, uuid, fields).bytes
            open(kept).use { assertEquals(file, year2020, it.entry(uuid).expires) }

            val cleared = saver.save(kept, key, uuid, fields, expiry = ExpiryChange(null)).bytes
            open(cleared).use { assertNull(file, it.entry(uuid).expires) }
            // The time stays, as KeePass keeps it, for turning the expiry back on.
            val (time, flag) = times(cleared, key, uuid)
            assertEquals(file, documentTime(file, year2020), time)
            assertEquals(file, "False", flag)
            // The version before keeps the expiry it had.
            val history = saver.history(cleared, key, uuid)
            assertEquals(file, year2020, history.versions.last().entry.expires)
            assertEquals(file, year2099, history.versions[history.versions.size - 3].entry.expires)
            history.clear()
            fields.forEach { it.value.fill(0) }
            key.close()
        }
    }

    @Test
    fun aNewEntryCanExpire() {
        val original = bytes("modern-argon2id.kdbx")
        open(original).use { database ->
            val fields = listOf(EntryField("Title", "New".toByteArray(), false))
            val saved = saver.save(original, database.key!!, null, fields, expiry = ExpiryChange(year2099))
            open(saved.bytes).use { assertEquals(year2099, it.entry(saved.uuid).expires) }
            val plain = saver.save(original, database.key, null, fields)
            open(plain.bytes).use { assertNull(it.entry(plain.uuid).expires) }
        }
    }

    @Test
    fun anEntryInTheRecycleBinKeepsItsExpiry() {
        val original = bytes("expiry-legacy.kdbx")
        open(original).use { database ->
            val uuid = database.entries.single { it.title == "Sample entry" }.uuid!!
            open(saver.delete(original, database.key!!, uuid, Deletion.TO_BIN)).use { deleted ->
                assertEquals(year2020, deleted.binned.single { it.uuid.contentEquals(uuid) }.expires)
            }
        }
    }

    private fun Database.entry(uuid: ByteArray): DatabaseEntry = entries.single { it.uuid.contentEquals(uuid) }

    private fun documentTime(file: String, millis: Long): String =
        if (file.startsWith("modern")) kdbxTime(millis) else isoTime(millis)

    /** The entry's ExpiryTime and Expires as the file stores them. */
    private fun times(bytes: ByteArray, key: KdbxKey, uuid: ByteArray): Pair<String?, String?> {
        val document = document(bytes, key)
        val entry = entries(document.root).single { decodeBase64(it.child("UUID")!!.text!!).contentEquals(uuid) }
        val times = entry.child("Times")!!
        return (times.child("ExpiryTime")?.text to times.child("Expires")?.text).also { document.clear() }
    }

    private fun open(bytes: ByteArray): Database = reader.open(bytes.inputStream(), "fixture-only".toCharArray())

    private fun bytes(name: String): ByteArray = checkNotNull(javaClass.getResourceAsStream("/kdbx/$name")).use { it.readBytes() }

    private fun document(bytes: ByteArray, key: KdbxKey): KdbxDocument =
        reader.decryptWithKey(ByteArrayInputStream(bytes), key) { header, payload ->
            KdbxDocument.read(header, payload, jvmChaCha) {}
        }

    private fun entries(node: XmlNode): List<XmlNode> = node.children.flatMap { child ->
        when (child.name) {
            "Entry" -> listOf(child)
            "Group", "Root" -> entries(child)
            else -> emptyList()
        }
    }
}
