package app.keeberry

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import app.keeberry.kdbx.Database
import app.keeberry.kdbx.DatabaseEntry
import app.keeberry.kdbx.EntryField
import app.keeberry.kdbx.KdbxKey
import app.keeberry.kdbx.KdbxReader
import app.keeberry.kdbx.KdbxSaver
import javax.crypto.Cipher
import javax.crypto.spec.ChaCha20ParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Test

/** Saving the form the way the app does: over the file as it is now, with what the form started from. */
class EntryEditorTest {
    // The JVM names the initial counter explicitly. Android Conscrypt starts at zero.
    private val jvmChaCha = { key: ByteArray, nonce: ByteArray ->
        Cipher.getInstance("ChaCha20").apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "ChaCha20"), ChaCha20ParameterSpec(nonce, 0))
        }
    }

    private val reader = KdbxReader(chaCha20 = jvmChaCha)
    private val saver = KdbxSaver(chaCha20 = jvmChaCha)

    @Test
    fun savingANotesEditKeepsAPasswordChangedOnAnotherDevice() {
        val original = bytes("modern-argon2id.kdbx")
        reader.open(original.inputStream(), password()).use { database ->
            val key = database.key!!
            val entry = database.entries.first()
            val form = EntryEditor(entry, database.groups)
            // Another device changes only the password, after this one read the file.
            val elsewhere = saver.save(original, key, entry.uuid, entry.fields.map {
                EntryField(it.name, (if (it.name == "Password") "changed-elsewhere" else it.text()).toByteArray(), it.protected)
            }).bytes
            form.notes.setTextAndPlaceCursorAtEnd("edited notes")
            reopen(save(form, elsewhere, key), key) { after ->
                assertEquals("changed-elsewhere", after.text("Password"))
                assertEquals("edited notes", after.text("Notes"))
                assertEquals("Sample entry", after.text("Title"))
                assertEquals("fixture-user", after.text("UserName"))
            }
        }
    }

    @Test
    fun aStandardFieldTheEntryLackedIsStoredWhenTypedAndTakenFromTheFileWhenNot() {
        reader.open(bytes("modern-argon2id.kdbx").inputStream(), password()).use { database ->
            val key = database.key!!
            // An entry with only a title and a password, as another app may store it.
            val title = EntryField("Title", "Sparse".toByteArray(), false)
            val password = EntryField("Password", "sparse-password".toByteArray(), true)
            val created = saver.save(bytes("modern-argon2id.kdbx"), key, null, listOf(title, password))
            saver.open(created.bytes, key).use { opened ->
                val form = EntryEditor(opened.entries.single { it.uuid.contentEquals(created.uuid) }, opened.groups)
                // Another device adds a username, which the form shows empty.
                val elsewhere = saver.save(created.bytes, key, created.uuid, listOf(
                    title, password, EntryField("UserName", "added-elsewhere".toByteArray(), false),
                )).bytes
                form.url.setTextAndPlaceCursorAtEnd("https://example.org")
                reopen(save(form, elsewhere, key), key) { after ->
                    assertEquals("https://example.org", after.text("URL"))
                    assertEquals("added-elsewhere", after.text("UserName"))
                    assertEquals("sparse-password", after.text("Password"))
                }
            }
        }
    }

    /** What the app saves for [form] when the file holds [current]. */
    private fun save(form: EntryEditor, current: ByteArray, key: KdbxKey): KdbxSaver.Saved =
        saver.save(current, key, form.uuid, form.fields(), null, form.expiryChange(), form.initialFields())

    private fun reopen(saved: KdbxSaver.Saved, key: KdbxKey, check: (DatabaseEntry) -> Unit) =
        saver.open(saved.bytes, key).use { reopened: Database ->
            check(reopened.entries.single { it.uuid.contentEquals(saved.uuid) })
        }

    private fun DatabaseEntry.text(name: String): String = fields.single { it.name == name }.text()

    private fun bytes(name: String): ByteArray = checkNotNull(javaClass.getResourceAsStream("/kdbx/$name")).use { it.readBytes() }

    private fun password(): CharArray = "fixture-only".toCharArray()
}
