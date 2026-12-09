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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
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

    @Test
    fun anOtpFieldWithoutACodeIsListedWithTheOtherFieldsAndSavesUnchanged() {
        withEntry("otp" to "backup codes: 1234 5678") { form, current, key ->
            val field = form.custom.single()
            assertEquals("otp", field.name.text.toString())
            assertFalse(field.otp)
            assertNull(form.otp)
            form.notes.setTextAndPlaceCursorAtEnd("edited notes")
            reopen(save(form, current, key), key) { after ->
                assertEquals("backup codes: 1234 5678", after.text("otp"))
                assertEquals("edited notes", after.text("Notes"))
            }
        }
    }

    @Test
    fun aLoneHmacCounterIsListedAndCanBeRemoved() {
        withEntry("HmacOtp-Counter" to "5") { form, current, key ->
            val field = form.custom.single()
            assertFalse(field.otp)
            assertNull(form.otp)
            form.removeField(field)
            reopen(save(form, current, key), key) { after -> assertTrue(after.fields.none { it.name == "HmacOtp-Counter" }) }
        }
    }

    @Test
    fun aReadableOtpFieldStaysInTheOtpSection() {
        withEntry("otp" to LINK) { form, _, _ ->
            assertTrue(form.custom.single().otp)
            assertEquals("287082", form.otp?.code(59_000))
        }
    }

    @Test
    fun settingUpACodeKeepsListedOtpFieldsUntilTheyAreRenamedOrRemoved() {
        withEntry("otp" to "backup codes", "HmacOtp-Counter" to "5") { form, current, key ->
            form.setOtp(Otp.parseUri(LINK))
            // The code goes beside what the form lists, which saving then asks to be dealt with.
            val listed = form.custom.filterNot { it.otp }
            assertEquals(listOf("otp" to "backup codes", "HmacOtp-Counter" to "5"), listed.map { it.name.text.toString() to it.value.text.toString() })
            assertEquals(LINK, form.custom.single { it.otp }.value.text.toString())
            assertEquals(R.string.entry_field_name_otp, form.problem())
            listed[0].name.setTextAndPlaceCursorAtEnd("Backup codes")
            assertEquals(R.string.entry_field_name_otp, form.problem())
            form.removeField(listed[1])
            assertNull(form.problem())
            reopen(save(form, current, key), key) { after ->
                assertEquals(LINK, after.text("otp"))
                assertEquals("backup codes", after.text("Backup codes"))
                assertTrue(after.fields.none { it.name == "HmacOtp-Counter" })
            }
        }
    }

    @Test
    fun aLinkWaitingWhenTheFormOpensKeepsAListedOtpField() {
        withEntry("otp" to "backup codes") { form, _, _ ->
            form.applyLink(Otp.parseUri(LINK))
            assertEquals("With OTP fields", form.title.text.toString())
            assertEquals("backup codes", form.custom.single { !it.otp }.value.text.toString())
            assertEquals(R.string.entry_field_name_otp, form.problem())
            assertTrue(form.changed)
        }
    }

    @Test
    fun anUntouchedEntryWithOtpFieldsIsUnchanged() {
        val entries = listOf(
            listOf("otp" to "backup codes"),
            listOf("HmacOtp-Counter" to "5"),
            listOf("TimeOtp-Length" to "8"),
            listOf("otp" to LINK, "TimeOtp-Length" to "8"),
        )
        for (fields in entries) {
            withEntry(*fields.toTypedArray()) { form, _, _ ->
                assertFalse(form.changed)
                assertNull(form.problem())
                // The save compares these, so none of the fields reads as changed.
                assertEquals(form.initialFields()!!.map(::describe), form.fields().map(::describe))
            }
        }
    }

    @Test
    fun aFieldNamedOtpIsListedUnlessTheEntryHasACode() {
        withEntry { form, current, key ->
            form.addField()
            form.custom.last().name.setTextAndPlaceCursorAtEnd("otp")
            form.custom.last().value.setTextAndPlaceCursorAtEnd(LINK)
            assertNull(form.problem())
            assertNull(form.otp)
            // Once saved it holds a code, which the form shows in its section the next time.
            reopen(save(form, current, key), key) { after -> assertTrue(EntryEditor(after).custom.single().otp) }
        }
        withEntry("otp" to LINK) { form, _, _ ->
            form.addField()
            form.custom.last().name.setTextAndPlaceCursorAtEnd("otp")
            form.custom.last().value.setTextAndPlaceCursorAtEnd("backup codes")
            assertEquals(R.string.entry_field_name_otp, form.problem())
        }
    }

    @Test
    fun aLinkForAnEntryWithACodeReplacesItOnlyOnceConfirmed() {
        withEntry("otp" to LINK) { form, current, key ->
            form.receiveLink(Otp.parseUri(OTHER_LINK))
            // Until the user says so, the form is as the entry was.
            assertNotNull(form.offeredLink)
            assertEquals(LINK, form.custom.single { it.otp }.value.text.toString())
            assertFalse(form.changed)
            form.acceptLink()
            assertNull(form.offeredLink)
            assertEquals(OTHER_LINK, form.custom.single { it.otp }.value.text.toString())
            assertTrue(form.changed)
            reopen(save(form, current, key), key) { after -> assertEquals(OTHER_LINK, after.text("otp")) }
        }
    }

    @Test
    fun aDeclinedLinkIsHandedBackWholeAndTheEntryKeepsItsCode() {
        withEntry("otp" to LINK) { form, current, key ->
            val link = Otp.parseUri(OTHER_LINK)
            form.receiveLink(link)
            val declined = form.declineLink()
            assertSame(link, declined)
            assertNull(form.offeredLink)
            // The caller owns it again, so it isn't wiped: it can wait for another entry.
            assertEquals(OTHER_LINK, declined!!.uri())
            assertFalse(form.changed)
            form.acceptLink()
            assertEquals(LINK, form.custom.single { it.otp }.value.text.toString())
            form.notes.setTextAndPlaceCursorAtEnd("edited notes")
            reopen(save(form, current, key), key) { after -> assertEquals(LINK, after.text("otp")) }
        }
    }

    @Test
    fun aLinkForAnEntryWithoutACodeIsAddedRightAway() {
        withEntry { form, _, _ ->
            val link = Otp.parseUri(OTHER_LINK)
            form.receiveLink(link)
            assertNull(form.offeredLink)
            assertEquals(OTHER_LINK, form.custom.single { it.otp }.value.text.toString())
            // The form holds the link's text, so the one handed over is wiped.
            assertTrue(link.secret.all { it == 0.toByte() })
        }
        // Backup codes in an otp field aren't a code, and stay listed beside the link's.
        withEntry("otp" to "backup codes") { form, _, _ ->
            form.receiveLink(Otp.parseUri(OTHER_LINK))
            assertNull(form.offeredLink)
            assertEquals(OTHER_LINK, form.custom.single { it.otp }.value.text.toString())
            assertEquals("backup codes", form.custom.single { !it.otp }.value.text.toString())
        }
    }

    @Test
    fun clearingTheFormWipesALinkStillOffered() {
        withEntry("otp" to LINK) { form, _, _ ->
            val link = Otp.parseUri(OTHER_LINK)
            form.receiveLink(link)
            form.clear()
            assertNull(form.offeredLink)
            assertTrue(link.secret.all { it == 0.toByte() })
        }
    }

    /**
     * Runs [check] on the form for an entry with a title, a password and [fields], added to the
     * fixture, with the file that holds it and its key.
     */
    private fun withEntry(vararg fields: Pair<String, String>, check: (EntryEditor, ByteArray, KdbxKey) -> Unit) {
        reader.open(bytes("modern-argon2id.kdbx").inputStream(), password()).use { database ->
            val key = database.key!!
            val stored = (listOf("Title" to "With OTP fields", "Password" to "entry-password") + fields).map { (name, value) ->
                EntryField(name, value.toByteArray(), protected = name == "Password")
            }
            val created = saver.save(bytes("modern-argon2id.kdbx"), key, null, stored)
            saver.open(created.bytes, key).use { opened ->
                check(EntryEditor(opened.entries.single { it.uuid.contentEquals(created.uuid) }, opened.groups), created.bytes, key)
            }
        }
    }

    private fun describe(field: EntryField) = Triple(field.name, String(field.value), field.protected)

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

    private companion object {
        /** A time-based one-time password, written as the form stores it. */
        const val LINK = "otpauth://totp/Example:alice?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&period=30&digits=6&issuer=Example&algorithm=SHA1"

        /** Another one, as a link a website could open while the entry already has [LINK]. */
        const val OTHER_LINK = "otpauth://totp/Other:bob?secret=JBSWY3DPEHPK3PXP&period=30&digits=6&issuer=Other&algorithm=SHA1"
    }
}
