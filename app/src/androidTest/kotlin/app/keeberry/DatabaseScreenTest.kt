package app.keeberry

import android.app.Instrumentation
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.net.Uri
import android.text.format.Formatter
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.keeberry.kdbx.Database
import app.keeberry.kdbx.KdbxException
import app.keeberry.kdbx.KdbxFailure
import app.keeberry.kdbx.KdbxHeader
import app.keeberry.kdbx.KdbxReader
import app.keeberry.kdbx.KdbxSaver
import app.keeberry.kdbx.XmlNode
import app.keeberry.kdbx.NativeArgon2
import app.keeberry.ui.TestTags
import java.io.File
import java.time.Instant
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DatabaseScreenTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** Settings left by another test, or by trying the app on this device, would change what leaving it does. */
    @Before
    @After
    fun resetSettings() {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
        AppSettings(context).theme = AppSettings.Theme.SYSTEM
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            PendingOtp.cancel()
            DatabaseClipboard.cancelClear(context)
        }
        DatabaseActivity.pickerAllowanceMs = 3 * 60_000L
        File(context.noBackupFilesDir, "save-backups").deleteRecursively()
    }

    @Test
    fun unlocksAndListsEntries() = withDatabase {
        unlock()
        compose.onNodeWithText("Second entry").assertIsDisplayed()
        compose.onNodeWithText("Fixture vault").assertIsDisplayed()
        // A writable KDBX 4 file can be changed.
        compose.onNodeWithText(context.getString(R.string.database_read_only)).assertDoesNotExist()
        compose.onNodeWithTag(TestTags.NEW_ENTRY).assertIsDisplayed()
    }

    @Test
    fun savesChangesToKdbx3DatabasesAsKdbx3() = withDatabase("password.kdbx") {
        unlock()
        compose.onNodeWithText(context.getString(R.string.database_read_only)).assertDoesNotExist()
        compose.onNodeWithText("Sample entry").performClick()
        compose.onNodeWithTag(TestTags.EDIT_ENTRY).performClick()
        compose.onNodeWithTag(TestTags.ENTRY_USERNAME).performTextClearance()
        compose.onNodeWithTag(TestTags.ENTRY_USERNAME).performTextInput("kdbx3-user")
        compose.onNodeWithTag(TestTags.SAVE_ENTRY).performClick()
        waitForSaved()
        savedFile().use { database ->
            assertEquals("kdbx3-user", database.entries.single().fields.single { it.name == "UserName" }.text())
        }
        val header = File(context.cacheDir, "fixtures/password.kdbx").inputStream().use { KdbxHeader.read(java.io.DataInputStream(it)) }
        assertEquals(3, header.major)
    }

    @Test
    fun addsAnEntryAndSavesItToTheFile() = withDatabase {
        unlock()
        compose.onNodeWithTag(TestTags.NEW_ENTRY).performClick()
        compose.onNodeWithTag(TestTags.ENTRY_TITLE).performTextInput("Added entry")
        compose.onNodeWithTag(TestTags.ENTRY_USERNAME).performTextInput("added-user")
        compose.onNodeWithTag(TestTags.ENTRY_PASSWORD).performTextInput("added-password")
        compose.onNodeWithTag(TestTags.SAVE_ENTRY).performClick()
        waitForSaved()
        // The saved entry opens.
        waitForText("added-user")
        compose.onNodeWithText("added-password").assertDoesNotExist()
        savedFile().use { database ->
            val added = database.entries.single { it.title == "Added entry" }
            assertEquals("added-password", added.fields.single { it.name == "Password" }.text())
            assertEquals(3, database.entries.size)
        }
        // The copy kept while the file was replaced is gone once the save is checked.
        assertTrue(File(context.noBackupFilesDir, "save-backups").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun generatesAPasswordAndAPassphraseForAnEntry() = withDatabase {
        val settings = AppSettings(context)
        try {
            settings.generatorMode = AppSettings.GeneratorMode.PASSWORD
            settings.passwordOptions = PasswordOptions()
            settings.passphraseOptions = PassphraseOptions()
            unlock()
            compose.onNodeWithTag(TestTags.NEW_ENTRY).performClick()
            compose.onNodeWithTag(TestTags.ENTRY_TITLE).performTextInput("Generated")
            compose.onNodeWithTag(TestTags.GENERATE_PASSWORD).performClick()
            compose.onNodeWithTag(TestTags.USE_GENERATED).performScrollTo().performClickWhenSettled(compose)
            compose.onAllNodes(hasTestTag(TestTags.GENERATOR)).assertCountEquals(0)

            // A passphrase replaces it, and the choice of a passphrase is kept for next time.
            compose.onNodeWithTag(TestTags.GENERATE_PASSWORD).performClick()
            compose.onNodeWithTag(TestTags.generatorMode("PASSPHRASE")).performClickWhenSettled(compose)
            compose.waitUntil(5_000) { generated().contains(' ') }
            val passphrase = generated()
            compose.onNodeWithTag(TestTags.USE_GENERATED).performScrollTo().performClickWhenSettled(compose)
            assertEquals(AppSettings.GeneratorMode.PASSPHRASE, settings.generatorMode)

            compose.onNodeWithTag(TestTags.SAVE_ENTRY).performClick()
            waitForSaved()
            savedFile().use { database ->
                val saved = database.entries.single { it.title == "Generated" }.fields.single { it.name == "Password" }.text()
                assertEquals(passphrase, saved)
                assertEquals(7, saved.split(' ').size)
            }
        } finally {
            settings.generatorMode = AppSettings.GeneratorMode.PASSWORD
        }
    }

    private fun generated(): String =
        compose.onNodeWithTag(TestTags.GENERATED_VALUE).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("")

    @Test
    fun browsesIntoAGroupAndBack() = withDatabase("recycle-bin.kdbx") {
        unlock(waitFor = "Live entry")
        // The root group lists its own entries and its groups; entries in a group stay in it.
        compose.onNodeWithText("Work entry").assertDoesNotExist()
        compose.onNodeWithTag(TestTags.groupRow("Work")).performClick()
        waitForText("Work entry")
        compose.onNodeWithText("Live entry").assertDoesNotExist()
        Espresso.pressBack()
        waitForText("Live entry")
        compose.onNodeWithText("Work entry").assertDoesNotExist()
    }

    @Test
    fun aNewEntryGoesInTheGroupShown() = withDatabase("recycle-bin.kdbx") {
        unlock(waitFor = "Live entry")
        compose.onNodeWithTag(TestTags.groupRow("Work")).performClick()
        compose.onNodeWithTag(TestTags.NEW_ENTRY).performClick()
        compose.onNodeWithTag(TestTags.ENTRY_TITLE).performTextInput("In work")
        compose.onNodeWithTag(TestTags.SAVE_ENTRY).performClick()
        waitForSaved()
        savedFile().use { database ->
            assertEquals("Passwords / Work", database.entries.single { it.title == "In work" }.group)
        }
    }

    @Test
    fun movesAnEntryToAnotherGroup() = withDatabase("recycle-bin.kdbx") {
        unlock(waitFor = "Live entry")
        compose.onNodeWithText("Live entry").performClick()
        compose.onNodeWithTag(TestTags.EDIT_ENTRY).performClick()
        compose.onNodeWithTag(TestTags.ENTRY_GROUP).performClick()
        compose.onNodeWithText("Passwords / Work").performClick()
        compose.onNodeWithTag(TestTags.SAVE_ENTRY).performClick()
        waitForSaved()
        savedFile().use { database ->
            assertEquals("Passwords / Work", database.entries.single { it.title == "Live entry" }.group)
        }
    }

    @Test
    fun createsRenamesDeletesAndRestoresAGroup() = withDatabase("recycle-bin.kdbx") {
        unlock(waitFor = "Live entry")
        compose.onNodeWithTag(TestTags.MORE_OPTIONS).performClick()
        compose.onNodeWithTag(TestTags.NEW_GROUP).performClick()
        compose.onNodeWithTag(TestTags.SAVE_GROUP).performClick()
        compose.onNodeWithText(context.getString(R.string.group_name_required)).assertIsDisplayed()
        compose.onNodeWithTag(TestTags.GROUP_NAME).performTextInput("Banking")
        compose.onNodeWithTag(TestTags.SAVE_GROUP).performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag(TestTags.groupRow("Banking"))).fetchSemanticsNodes().isNotEmpty() }
        savedFile().use { database -> assertTrue(database.groups.any { it.path == "Passwords / Banking" }) }

        compose.onNodeWithTag(TestTags.groupRow("Banking")).performClick()
        compose.onNodeWithText(context.getString(R.string.group_empty)).assertIsDisplayed()
        compose.onNodeWithTag(TestTags.MORE_OPTIONS).performClick()
        compose.onNodeWithTag(TestTags.RENAME_GROUP).performClick()
        compose.onNodeWithTag(TestTags.GROUP_NAME).performTextClearance()
        compose.onNodeWithTag(TestTags.GROUP_NAME).performTextInput("Bank")
        compose.onNodeWithTag(TestTags.SAVE_GROUP).performClick()
        waitForText("Bank")
        savedFile().use { database -> assertTrue(database.groups.any { it.path == "Passwords / Bank" }) }

        compose.onNodeWithTag(TestTags.MORE_OPTIONS).performClick()
        compose.onNodeWithTag(TestTags.DELETE_GROUP).performClick()
        compose.onNodeWithTag(TestTags.CONFIRM_DELETE_GROUP).performClick()
        // Back at the root group, which no longer lists it.
        waitForText("Live entry")
        compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag(TestTags.groupRow("Bank"))).fetchSemanticsNodes().isEmpty() }
        savedFile().use { database ->
            assertTrue(database.groups.none { it.name == "Bank" })
            assertTrue(database.binnedGroups.any { it.name == "Bank" })
        }

        compose.onNodeWithTag(TestTags.RECYCLE_BIN).performClick()
        compose.onNodeWithTag(TestTags.groupRow("Bank")).performClick()
        compose.onNodeWithTag(TestTags.RESTORE_GROUP).performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag(TestTags.groupRow("Bank"))).fetchSemanticsNodes().isEmpty() }
        savedFile().use { database -> assertTrue(database.groups.any { it.path == "Passwords / Bank" }) }
    }

    @Test
    fun movesAGroupIntoAnother() = withDatabase("recycle-bin.kdbx") {
        unlock(waitFor = "Live entry")
        compose.onNodeWithTag(TestTags.MORE_OPTIONS).performClick()
        compose.onNodeWithTag(TestTags.NEW_GROUP).performClick()
        compose.onNodeWithTag(TestTags.GROUP_NAME).performTextInput("Archive")
        compose.onNodeWithTag(TestTags.SAVE_GROUP).performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag(TestTags.groupRow("Archive"))).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(TestTags.groupRow("Work")).performClick()
        compose.onNodeWithTag(TestTags.MORE_OPTIONS).performClick()
        compose.onNodeWithTag(TestTags.MOVE_GROUP).performClick()
        compose.onNodeWithText("Archive").performClick()
        compose.onNodeWithTag(TestTags.CONFIRM_MOVE_GROUP).performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag(TestTags.CONFIRM_MOVE_GROUP)).fetchSemanticsNodes().isEmpty() }
        savedFile().use { database ->
            assertEquals("Passwords / Archive / Work", database.entries.single { it.title == "Work entry" }.group)
        }
    }

    @Test
    fun keepsAutofillServicesOutOfTheScreenAndItsDialogsAndSheets() = withDatabase {
        // Another app's autofill service, such as Google's, would be shown what's typed in each.
        assertKeptFromAutofill(TestTags.PASSWORD)
        unlock()
        compose.onNodeWithTag(TestTags.MORE_OPTIONS).performClick()
        compose.onNodeWithTag(TestTags.NEW_GROUP).performClick()
        assertKeptFromAutofill(TestTags.GROUP_NAME)
        Espresso.pressBack()
        compose.onNodeWithText("Sample entry").performClick()
        compose.onNodeWithTag(TestTags.EDIT_ENTRY).performClick()
        assertKeptFromAutofill(TestTags.ENTRY_PASSWORD)
        compose.onNodeWithTag(TestTags.SET_UP_OTP).performScrollTo().performClick()
        assertKeptFromAutofill(TestTags.OTP_SECRET)
    }

    @Test
    fun setsUpATimeBasedOneTimePasswordAndShowsItsCode() = withDatabase {
        unlock()
        compose.onNodeWithText("Sample entry").performClick()
        compose.onNodeWithTag(TestTags.EDIT_ENTRY).performClick()
        compose.onNodeWithTag(TestTags.SET_UP_OTP).performScrollTo().performClick()
        compose.onNodeWithTag(TestTags.OTP_SECRET).performTextInput("not base 32!")
        compose.onNodeWithTag(TestTags.ADD_OTP).performScrollTo().performClickWhenSettled(compose)
        compose.onNodeWithText(context.getString(R.string.otp_invalid)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(TestTags.OTP_SECRET).performTextClearance()
        compose.onNodeWithTag(TestTags.OTP_SECRET).performTextInput(RFC_SECRET)
        compose.onNodeWithTag(TestTags.ADD_OTP).performScrollTo().performClickWhenSettled(compose)
        compose.onAllNodes(hasTestTag(TestTags.OTP_SETUP)).assertCountEquals(0)
        compose.onNodeWithTag(TestTags.SAVE_ENTRY).performClick()
        waitForSaved()
        // The details show the code of the moment, which may have just turned over.
        val config = Otp.fromFields(mapOf("otp" to "otpauth://totp/x?secret=$RFC_SECRET")::get)!!
        // The code is one part of its row, which reads as a whole.
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag(TestTags.OTP_CODE), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val shown = compose.onNodeWithTag(TestTags.OTP_CODE, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsProperties.ContentDescription].single()
        val now = System.currentTimeMillis()
        assertTrue(shown, shown in listOf(now - 30_000, now, now + 30_000).map(config::code))
        savedFile().use { database ->
            val stored = database.entries.single { it.title == "Sample entry" }.fields.single { it.name == "otp" }
            assertTrue(stored.text().startsWith("otpauth://totp/"))
            assertTrue(stored.protected)
        }
    }

    @Test
    fun movesACounterBasedOneTimePasswordOnToItsNextCode() = withDatabase {
        unlock()
        compose.onNodeWithText("Sample entry").performClick()
        compose.onNodeWithTag(TestTags.EDIT_ENTRY).performClick()
        compose.onNodeWithTag(TestTags.SET_UP_OTP).performScrollTo().performClick()
        compose.onNodeWithTag(TestTags.OTP_SECRET).performTextInput("otpauth://hotp/Bank?secret=$RFC_SECRET&counter=0")
        compose.onNodeWithTag(TestTags.ADD_OTP).performScrollTo().performClickWhenSettled(compose)
        compose.onNodeWithTag(TestTags.SAVE_ENTRY).performClick()
        waitForSaved()
        // RFC 4226's codes for counters 0 and 1.
        compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription("755224")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(TestTags.NEXT_OTP).performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasContentDescription("287082")).fetchSemanticsNodes().isNotEmpty() }
        savedFile().use { database ->
            val stored = database.entries.single { it.title == "Sample entry" }.fields.single { it.name == "otp" }.text()
            assertTrue(stored, stored.contains("counter=1"))
        }
    }

    @Test
    fun aLinkFromAnotherAppWaitsForTheEntryChosen() = withDatabase {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            PendingOtp.offer(Otp.parseUri("otpauth://totp/Example:alice?secret=$RFC_SECRET&issuer=Example"))
        }
        unlock()
        compose.onNodeWithTag(TestTags.PENDING_OTP).assertIsDisplayed()
        // Choosing an entry opens its form with the one-time password added.
        compose.onNodeWithText("Second entry").performClick()
        compose.onNodeWithTag(TestTags.REMOVE_OTP).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(TestTags.SAVE_ENTRY).performClick()
        waitForSaved()
        compose.onAllNodes(hasTestTag(TestTags.PENDING_OTP)).assertCountEquals(0)
        savedFile().use { database ->
            val otp = database.entries.single { it.title == "Second entry" }.fields.single { it.name == "otp" }.text()
            assertTrue(otp, otp.startsWith("otpauth://totp/Example:alice?secret=$RFC_SECRET"))
        }
    }

    @Test
    fun aLinkReplacesAnEntrysOneTimePasswordOnlyOnceConfirmed() = withDatabase(edit = { root ->
        val second = root.child("Root")!!.child("Group")!!.childrenNamed("Entry").first { entry ->
            entry.childrenNamed("String").any { it.child("Key")?.text == "Title" && it.child("Value")?.text == "Second entry" }
        }
        second.add("String").apply {
            add("Key", "otp")
            add("Value", "otpauth://totp/Old:carol?secret=$RFC_SECRET&issuer=Old")
        }
    }) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            PendingOtp.offer(Otp.parseUri("otpauth://totp/Example:alice?secret=JBSWY3DPEHPK3PXP&issuer=Example"))
        }
        unlock()
        // The entry has a one-time password, so choosing it asks before the link's takes its place.
        compose.onNodeWithText("Second entry").performClick()
        compose.onNodeWithText(context.getString(R.string.otp_replace_message_named, "Example · alice")).assertIsDisplayed()
        // Cancelling closes its form, and the link waits for another entry.
        compose.onNodeWithTag(TestTags.KEEP_OTP).performClick()
        compose.onAllNodes(hasTestTag(TestTags.SAVE_ENTRY)).assertCountEquals(0)
        compose.onNodeWithTag(TestTags.PENDING_OTP).assertIsDisplayed()
        // Replacing it, then saving, stores the link's.
        compose.onNodeWithText("Second entry").performClick()
        compose.onNodeWithTag(TestTags.REPLACE_OTP).performClick()
        compose.onNodeWithTag(TestTags.SAVE_ENTRY).performClick()
        waitForSaved()
        compose.onAllNodes(hasTestTag(TestTags.PENDING_OTP)).assertCountEquals(0)
        savedFile().use { database ->
            val otp = database.entries.single { it.title == "Second entry" }.fields.single { it.name == "otp" }.text()
            assertTrue(otp, otp.startsWith("otpauth://totp/Example:alice?secret=JBSWY3DPEHPK3PXP"))
        }
    }

    @Test
    fun addsAnEntryToTheChosenGroup() = withDatabase("recycle-bin.kdbx") {
        unlock(waitFor = "Live entry")
        compose.onNodeWithTag(TestTags.NEW_ENTRY).performClick()
        compose.onNodeWithTag(TestTags.ENTRY_GROUP).performClick()
        compose.onNodeWithText("Passwords / Work").performClick()
        compose.onNodeWithTag(TestTags.ENTRY_TITLE).performTextInput("Grouped entry")
        compose.onNodeWithTag(TestTags.SAVE_ENTRY).performClick()
        waitForSaved()
        savedFile().use { database ->
            assertEquals("Passwords / Work", database.entries.single { it.title == "Grouped entry" }.group)
        }
    }

    @Test
    fun listsAndRemovesAnEntrysAttachments() = withDatabase("attachments-modern.kdbx") {
        unlock()
        compose.onNodeWithText("Sample entry").performClick()
        compose.onNodeWithTag(TestTags.attachment("note.txt")).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(Formatter.formatShortFileSize(context, 3000)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(TestTags.removeAttachment("note.txt")).performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.attachment_remove_message, "note.txt")).assertIsDisplayed()
        compose.onNodeWithTag(TestTags.CONFIRM_REMOVE_ATTACHMENT).performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag(TestTags.attachment("note.txt"))).fetchSemanticsNodes().isEmpty() }
        // The dialog closes once it's gone.
        compose.onNodeWithTag(TestTags.CONFIRM_REMOVE_ATTACHMENT).assertDoesNotExist()
        compose.onNodeWithTag(TestTags.attachment("blob.bin")).performScrollTo().assertIsDisplayed()
        savedFile().use { database ->
            assertEquals(listOf("blob.bin"), database.entries.single { it.title == "Sample entry" }.attachments.map { it.name })
        }
    }

    @Test
    fun attachesAFileUnderANameTheEntryDoesntUseYet() = withDatabase("attachments-modern.kdbx") { scenario ->
        unlock()
        compose.onNodeWithText("Sample entry").performClick()
        compose.scrollListTo(TestTags.ENTRY_DETAILS, hasTestTag(TestTags.ADD_ATTACHMENT)).assertIsDisplayed()
        // What the file picker hands back, twice: the second copy gets a number.
        val source = Fixtures.uri("fixture.keyx")
        for (name in listOf("fixture.keyx", "fixture (2).keyx")) {
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[DatabaseViewModel::class.java]
                model.attachingTo = model.database!!.entries.single { it.title == "Sample entry" }.key
                model.attach(source)
            }
            compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag(TestTags.attachment(name))).fetchSemanticsNodes().isNotEmpty() }
        }
        val expected = File(context.cacheDir, "fixtures/fixture.keyx").readBytes()
        val bytes = File(context.cacheDir, "fixtures/$fixture").readBytes()
        savedFile().use { database ->
            val entry = database.entries.single { it.title == "Sample entry" }
            assertEquals(listOf("blob.bin", "fixture (2).keyx", "fixture.keyx", "note.txt"), entry.attachments.map { it.name }.sorted())
            assertTrue(KdbxSaver().attachment(bytes, database.key!!, entry.uuid!!, "fixture (2).keyx").contentEquals(expected))
        }
    }

    @Test
    fun showsAPastVersionAndRestoresIt() = withDatabase("history-modern.kdbx") {
        unlock()
        compose.onNodeWithText("Renamed entry").performClick()
        compose.scrollListTo(TestTags.ENTRY_DETAILS, hasTestTag(TestTags.OPEN_HISTORY)).performClick()
        compose.onNodeWithTag(TestTags.HISTORY).assertIsDisplayed()
        // The second-oldest version: alice, with the attachment KeePassXC added.
        compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag(TestTags.pastVersion(1))).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(TestTags.pastVersion(1)).performScrollTo().performClick()
        compose.onNodeWithText("alice").assertIsDisplayed()
        compose.scrollListTo(TestTags.ENTRY_DETAILS, hasTestTag(TestTags.attachment("note.txt"))).assertIsDisplayed()
        compose.onNodeWithTag(TestTags.RESTORE_ENTRY).performClick()
        compose.onNodeWithText(context.getString(R.string.history_restore_message, "Renamed entry")).assertIsDisplayed()
        compose.onNodeWithTag(TestTags.CONFIRM_RESTORE_VERSION).performClick()
        // The history closes on the entry as restored.
        compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag(TestTags.HISTORY)).fetchSemanticsNodes().isEmpty() }
        waitForText("History entry")
        compose.onNodeWithText("alice").assertIsDisplayed()
        compose.scrollListTo(TestTags.ENTRY_DETAILS, hasTestTag(TestTags.attachment("note.txt"))).assertIsDisplayed()
        compose.scrollListTo(TestTags.ENTRY_DETAILS, hasText(context.resources.getQuantityString(R.plurals.history_versions, 5, 5)))
            .assertIsDisplayed()
        savedFile().use { database ->
            val entry = database.entries.single { it.title == "History entry" }
            assertEquals("alice", entry.fields.single { it.name == "UserName" }.text())
            assertEquals(5, entry.history)
        }
    }

    @Test
    fun deletesAPastVersionThenTheWholeHistory() = withDatabase("history-modern.kdbx") {
        unlock()
        compose.onNodeWithText("Renamed entry").performClick()
        compose.scrollListTo(TestTags.ENTRY_DETAILS, hasTestTag(TestTags.OPEN_HISTORY)).performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag(TestTags.pastVersion(0))).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(TestTags.pastVersion(0)).performScrollTo().performClick()
        compose.onNodeWithTag(TestTags.DELETE_ENTRY).performClick()
        compose.onNodeWithTag(TestTags.CONFIRM_DELETE_VERSION).performClick()
        // Back at the list, which has one version fewer. It isn't there at all while a version is shown, so
        // only its return tells that the version is deleted.
        compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag(TestTags.pastVersion(0))).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(TestTags.pastVersion(2)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(TestTags.pastVersion(3)).assertDoesNotExist()
        savedFile().use { database -> assertEquals(3, database.entries.single { it.title == "Renamed entry" }.history) }
        compose.onNodeWithTag(TestTags.DELETE_HISTORY).performClick()
        compose.onNodeWithText(context.resources.getQuantityString(R.plurals.history_delete_all_message, 3, 3, "Renamed entry"))
            .assertIsDisplayed()
        compose.onNodeWithTag(TestTags.CONFIRM_DELETE_HISTORY).performClick()
        waitForText(context.getString(R.string.history_empty))
        compose.onNodeWithTag(TestTags.CONFIRM_DELETE_HISTORY).assertDoesNotExist()
        compose.onNodeWithTag(TestTags.DELETE_HISTORY).assertDoesNotExist()
        savedFile().use { database ->
            val entry = database.entries.single { it.title == "Renamed entry" }
            assertEquals(0, entry.history)
            assertEquals("bob", entry.fields.single { it.name == "UserName" }.text())
        }
        // Going back leaves an entry with nothing to show in its history.
        Espresso.pressBack()
        compose.onNodeWithTag(TestTags.HISTORY).assertDoesNotExist()
        compose.onNodeWithTag(TestTags.OPEN_HISTORY).assertDoesNotExist()
    }

    @Test
    fun deletesAnEntryIntoTheRecycleBin() = withDatabase {
        unlock()
        compose.onNodeWithText("Sample entry").performClick()
        compose.onNodeWithTag(TestTags.DELETE_ENTRY).performClick()
        compose.onNodeWithText(context.getString(R.string.entry_delete_to_bin, "Sample entry")).assertIsDisplayed()
        compose.onNodeWithTag(TestTags.CONFIRM_DELETE).performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("Sample entry")).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Second entry").assertIsDisplayed()
        savedFile().use { database ->
            assertEquals(listOf("Second entry"), database.entries.map { it.title })
            assertEquals(listOf("Sample entry"), database.binned.map { it.title })
        }
        // It waits in the recycle bin.
        compose.onNodeWithTag(TestTags.RECYCLE_BIN).performClick()
        compose.onNodeWithText("Sample entry").assertIsDisplayed()
    }

    @Test
    fun restoresAnEntryFromTheRecycleBin() = withDatabase("recycle-bin.kdbx") {
        unlock(waitFor = "Live entry")
        compose.onNodeWithText("Deleted entry").assertDoesNotExist()
        compose.onNodeWithTag(TestTags.RECYCLE_BIN).performClick()
        compose.onNodeWithText("Deleted entry").performClick()
        // Entries in the bin can't be edited, only restored or deleted.
        compose.onNodeWithTag(TestTags.EDIT_ENTRY).assertDoesNotExist()
        compose.onNodeWithTag(TestTags.RESTORE_ENTRY).performClick()
        compose.onNodeWithText(context.getString(R.string.entry_restore_to_group, "Deleted entry", "Passwords")).assertIsDisplayed()
        compose.onNodeWithTag(TestTags.CONFIRM_RESTORE).performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("Deleted entry")).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Old entry").assertIsDisplayed()
        // Back from the bin, the entry is in the list again.
        Espresso.pressBack()
        compose.onNodeWithText("Deleted entry").assertIsDisplayed()
        savedFile().use { database ->
            assertEquals("Passwords", database.entries.single { it.title == "Deleted entry" }.group)
            assertEquals(listOf("Old entry"), database.binned.map { it.title })
        }
    }

    @Test
    fun deletesAnEntryInTheRecycleBinForGood() = withDatabase("recycle-bin.kdbx") {
        unlock(waitFor = "Live entry")
        compose.onNodeWithTag(TestTags.RECYCLE_BIN).performClick()
        compose.onNodeWithText("Old entry").performClick()
        compose.onNodeWithTag(TestTags.DELETE_ENTRY).performClick()
        compose.onNodeWithText(context.getString(R.string.entry_delete_for_good, "Old entry")).assertIsDisplayed()
        compose.onNodeWithTag(TestTags.CONFIRM_DELETE).performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("Old entry")).fetchSemanticsNodes().isEmpty() }
        savedFile().use { database ->
            assertEquals(listOf("Deleted entry"), database.binned.map { it.title })
            assertTrue(database.entries.none { it.title == "Old entry" })
        }
    }

    @Test
    fun emptiesTheRecycleBin() = withDatabase("recycle-bin.kdbx") {
        unlock(waitFor = "Live entry")
        compose.onNodeWithTag(TestTags.RECYCLE_BIN).performClick()
        compose.onNodeWithTag(TestTags.EMPTY_BIN).performClick()
        val message = context.resources.getQuantityString(R.plurals.recycle_bin_empty_message, 2, 2)
        compose.onNodeWithText(message).assertIsDisplayed()
        compose.onNodeWithTag(TestTags.CONFIRM_EMPTY_BIN).performClick()
        waitForText(context.getString(R.string.recycle_bin_empty))
        compose.onNodeWithText("Deleted entry").assertDoesNotExist()
        compose.onNodeWithText("Old entry").assertDoesNotExist()
        // Nothing left to empty.
        compose.onNodeWithTag(TestTags.EMPTY_BIN).assertDoesNotExist()
        savedFile().use { database ->
            assertTrue(database.binned.isEmpty())
            assertEquals(listOf("Live entry", "Work entry"), database.entries.map { it.title }.sorted())
        }
    }

    @Test
    fun marksAnExpiredEntryAndTurnsItsExpiryOff() = withDatabase("expiry-legacy.kdbx") {
        unlock()
        // KeePassXC set "Sample entry" to expire in 2020 and "Second entry" in 2099.
        val expired = context.getString(R.string.expiry_expired)
        compose.onAllNodes(hasText(expired)).assertCountEquals(1)
        compose.onNodeWithText("Sample entry").performClick()
        compose.onNode(hasTestTag(TestTags.ENTRY_EXPIRY) and hasText(expired)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(TestTags.EDIT_ENTRY).performClick()
        compose.onNodeWithTag(TestTags.EXPIRES).performScrollTo().assertIsOn()
        compose.onNodeWithText(context.getString(R.string.expiry_in_past)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(TestTags.EXPIRES).performClick()
        compose.onNodeWithTag(TestTags.EXPIRY_DATE).assertDoesNotExist()
        compose.onNodeWithTag(TestTags.SAVE_ENTRY).performClick()
        waitForSaved()
        compose.onNodeWithTag(TestTags.ENTRY_EXPIRY).assertDoesNotExist()
        compose.onAllNodes(hasText(expired)).assertCountEquals(0)
        savedFile().use { database ->
            assertNull(database.entries.single { it.title == "Sample entry" }.expires)
            assertEquals(Instant.parse("2099-01-01T00:00:00Z").toEpochMilli(), database.entries.single { it.title == "Second entry" }.expires)
        }
    }

    @Test
    fun setsAnExpiryWithTheDateAndTimePickers() = withDatabase {
        unlock()
        compose.onNodeWithText("Sample entry").performClick()
        compose.onNodeWithTag(TestTags.ENTRY_EXPIRY).assertDoesNotExist()
        compose.onNodeWithTag(TestTags.EDIT_ENTRY).performClick()
        val before = System.currentTimeMillis()
        compose.onNodeWithTag(TestTags.EXPIRES).performScrollTo().assertIsOff().performClick()
        // Each picker, confirmed as it opens, keeps the day and time the form had: a year from now.
        compose.onNodeWithTag(TestTags.EXPIRY_DATE).performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.expiry_pick)).performClick()
        compose.onNodeWithTag(TestTags.EXPIRY_TIME).performClick()
        compose.onNodeWithText(context.getString(R.string.expiry_pick)).performClick()
        compose.onNodeWithText(context.getString(R.string.expiry_in_past)).assertDoesNotExist()
        compose.onNodeWithTag(TestTags.SAVE_ENTRY).performClick()
        waitForSaved()
        compose.onNode(hasTestTag(TestTags.ENTRY_EXPIRY) and hasText(context.getString(R.string.expiry_expires)))
            .performScrollTo().assertIsDisplayed()
        savedFile().use { database ->
            val expires = checkNotNull(database.entries.single { it.title == "Sample entry" }.expires)
            val year = 365L * 24 * 60 * 60 * 1000
            assertTrue(expires in before + year - 60_000..System.currentTimeMillis() + year)
            assertEquals(0L, expires % 60_000)
        }
    }

    @Test
    fun editsAnEntryAndSavesItToTheFile() = withDatabase {
        unlock()
        compose.onNodeWithText("Sample entry").performClick()
        compose.onNodeWithTag(TestTags.EDIT_ENTRY).performClick()
        compose.onNodeWithTag(TestTags.ENTRY_USERNAME).performTextClearance()
        compose.onNodeWithTag(TestTags.ENTRY_USERNAME).performTextInput("changed-user")
        compose.onNodeWithTag(TestTags.SAVE_ENTRY).performClick()
        waitForSaved()
        waitForText("changed-user")
        compose.onNodeWithText("fixture-user").assertDoesNotExist()
        savedFile().use { database ->
            val entry = database.entries.single { it.title == "Sample entry" }
            assertEquals("changed-user", entry.fields.single { it.name == "UserName" }.text())
            assertEquals("sample-password", entry.fields.single { it.name == "Password" }.text())
        }
    }

    @Test
    fun closingTheFormWithChangesAsksFirst() = withDatabase {
        unlock()
        compose.onNodeWithText("Sample entry").performClick()
        compose.onNodeWithTag(TestTags.EDIT_ENTRY).performClick()
        compose.onNodeWithTag(TestTags.ENTRY_USERNAME).performTextInput("-more")
        // With the keyboard up, back would only close it.
        Espresso.closeSoftKeyboard()
        Espresso.pressBack()
        compose.onNodeWithText(context.getString(R.string.entry_keep_editing)).performClick()
        compose.onNodeWithTag(TestTags.ENTRY_USERNAME).assertIsDisplayed()
        Espresso.closeSoftKeyboard()
        Espresso.pressBack()
        compose.onNodeWithText(context.getString(R.string.entry_discard)).performClick()
        // Back on the entry, unchanged.
        compose.onNodeWithText("fixture-user").assertIsDisplayed()
        compose.onNodeWithTag(TestTags.ENTRY_USERNAME).assertDoesNotExist()
    }

    @Test
    fun showsAnErrorForAWrongPassword() = withDatabase {
        compose.onNodeWithTag(TestTags.PASSWORD).performTextInput("wrong")
        compose.onNodeWithTag(TestTags.UNLOCK).performClickWhenSettled(compose)
        waitForText(context.getString(R.string.database_credentials_error))
        compose.onNodeWithTag(TestTags.UNLOCK).assertIsEnabled()
    }

    @Test
    fun searchMatchesVisibleFieldsButNotPasswords() = withDatabase {
        unlock()
        compose.onNodeWithTag(TestTags.SEARCH).performClick()
        compose.onNodeWithTag(TestTags.SEARCH_INPUT).performTextInput("fixture-user")
        result("Sample entry").assertIsDisplayed()
        result("Second entry").assertDoesNotExist()
        compose.onNodeWithTag(TestTags.SEARCH_INPUT).performTextClearance()
        compose.onNodeWithTag(TestTags.SEARCH_INPUT).performTextInput("sample-password")
        compose.onNodeWithText(context.getString(R.string.database_no_matches)).assertIsDisplayed()
    }

    @Test
    fun choosingAResultOpensItAndClosesTheSearch() = withDatabase {
        unlock()
        compose.onNodeWithTag(TestTags.SEARCH).performClick()
        compose.onNodeWithTag(TestTags.SEARCH_INPUT).performTextInput("second")
        result("Second entry").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(TestTags.SEARCH_INPUT).assertDoesNotExist()
        compose.onNodeWithContentDescription(showPassword()).assertIsDisplayed()
        // Back from the entry returns to the whole list, with the search cleared.
        backToTheList()
        compose.onNodeWithText("Sample entry").assertIsDisplayed()
        // A wide window still shows the entry beside the list, under the same title.
        compose.onNode(hasText("Second entry") and hasClickAction()).assertIsDisplayed()
    }

    @Test
    fun showsStandardFieldsInOrderAndRevealsHiddenOnes() = withDatabase {
        unlock()
        compose.onNodeWithText("Sample entry").performClick()
        val tops = listOf(R.string.field_username, R.string.field_password, R.string.field_url).map {
            compose.onNodeWithText(context.getString(it)).fetchSemanticsNode().boundsInRoot.top
        }
        assertEquals(tops.sorted(), tops)
        compose.onNodeWithContentDescription(context.getString(R.string.database_hidden)).assertIsDisplayed()
        compose.onNodeWithText("sample-password").assertDoesNotExist()
        compose.onNodeWithContentDescription(showPassword()).performClick()
        compose.onNodeWithText("sample-password").assertIsDisplayed()
    }

    @Test
    fun anotherEntryOpensWithItsFieldsHidden() = withDatabase {
        unlock()
        compose.onNodeWithText("Sample entry").performClick()
        compose.onNodeWithContentDescription(showPassword()).performClick()
        compose.onNodeWithText("sample-password").assertIsDisplayed()
        backToTheList()
        compose.onNodeWithText("Second entry").performClick()
        compose.onNodeWithContentDescription(showPassword()).assertIsDisplayed()
        compose.onNodeWithText("second-password").assertDoesNotExist()
    }

    @Test
    fun copiesAPasswordFlaggedAsSensitive() = withDatabase {
        unlock()
        compose.onNodeWithText("Sample entry").performClick()
        val password = context.getString(R.string.field_password)
        compose.onNodeWithContentDescription(context.getString(R.string.database_copy_field, password)).performClick()
        var copied: String? = null
        var sensitive = false
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
            copied = clip?.getItemAt(0)?.text?.toString()
            sensitive = clip?.description?.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true
        }
        assertEquals("sample-password", copied)
        assertTrue(sensitive)
        // Copying doesn't reveal the field.
        compose.onNodeWithText("sample-password").assertDoesNotExist()
    }

    @Test
    fun aCopiedPasswordIsClearedByAnAlarmThatOutlivesTheProcess() = withDatabase {
        unlock()
        compose.onNodeWithText("Sample entry").performClick()
        copyPassword()
        assertEquals("sample-password", clipboardText())
        // Android delivers the alarm itself, starting KeeBerry again if its process was ended.
        val alarm = DatabaseClipboard.pendingAlarm(context)
        assertNotNull(alarm)
        alarm!!.send()
        compose.waitUntil(5_000) { clipboardText() == null }
    }

    @Test
    fun anAlarmLeavesANewerCopyAlone() = withDatabase {
        unlock()
        compose.onNodeWithText("Sample entry").performClick()
        copyPassword()
        val stale = Intent(context, ClipboardClearReceiver::class.java).putExtra(ClipboardClearReceiver.EXTRA_COPY_ID, 1L)
        InstrumentationRegistry.getInstrumentation().runOnMainSync { ClipboardClearReceiver().onReceive(context, stale) }
        assertEquals("sample-password", clipboardText())
    }

    @Test
    fun copyingSomethingThatIsntSecretCancelsTheAlarm() = withDatabase {
        unlock()
        compose.onNodeWithText("Sample entry").performClick()
        copyPassword()
        assertNotNull(DatabaseClipboard.pendingAlarm(context))
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            DatabaseClipboard.copy(context, "Username", "sample-user", sensitive = false)
        }
        assertNull(DatabaseClipboard.pendingAlarm(context))
        assertEquals("sample-user", clipboardText())
    }

    private fun copyPassword() {
        val password = context.getString(R.string.field_password)
        compose.onNodeWithContentDescription(context.getString(R.string.database_copy_field, password)).performClick()
    }

    /** What the clipboard holds, read on the main thread while KeeBerry is in the foreground. */
    private fun clipboardText(): String? {
        var text: String? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            text = context.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString()
        }
        return text
    }

    @Test
    fun keepsTheDatabaseAndOpenEntryAcrossRecreation() = withDatabase { scenario ->
        unlock()
        compose.onNodeWithText("Sample entry").performClick()
        compose.onNodeWithContentDescription(showPassword()).performClick()
        scenario.recreate()
        // Still open, with the field the user revealed still revealed.
        compose.onNodeWithText("sample-password").assertIsDisplayed()
        backToTheList()
        compose.onNodeWithText("Second entry").assertIsDisplayed()
    }

    @Test
    fun keepsTheTypedPasswordAcrossRecreation() = withDatabase { scenario ->
        compose.onNodeWithTag(TestTags.PASSWORD).performTextInput("fixture-only")
        scenario.recreate()
        compose.onNodeWithTag(TestTags.UNLOCK).performClickWhenSettled(compose)
        waitForText("Sample entry")
    }

    @Test
    fun leavingTheAppLocksTheDatabase() = withDatabase { scenario ->
        unlock()
        scenario.moveToState(Lifecycle.State.CREATED)
        assertEquals(Lifecycle.State.DESTROYED, scenario.state)
    }

    @Test
    fun aLockTimeoutKeepsTheDatabaseOpenInTheBackground() = withDatabase { scenario ->
        val settings = AppSettings(context)
        try {
            settings.lockTimeout = 60
            unlock()
            scenario.moveToState(Lifecycle.State.CREATED)
            assertEquals(Lifecycle.State.CREATED, scenario.state)
            scenario.moveToState(Lifecycle.State.RESUMED)
            compose.onNodeWithText("Second entry").assertIsDisplayed()
        } finally {
            settings.lockTimeout = 0
        }
    }

    @Test
    fun offersBiometricUnlockOnlyForRecentDatabases() = withDatabase {
        // The fixture isn't a recent database, so there's nothing to keep biometric unlock with.
        compose.onNodeWithTag(TestTags.PASSWORD).assertIsDisplayed()
        compose.onAllNodes(hasTestTag(TestTags.REMEMBER_DEVICE)).assertCountEquals(0)
        compose.onAllNodes(hasTestTag(TestTags.DEVICE_UNLOCK)).assertCountEquals(0)
    }

    @Test
    fun changesTheMasterKeyToANewPassword() = withDatabase {
        unlock()
        compose.onNodeWithTag(TestTags.MORE_OPTIONS).performClick()
        compose.onNodeWithTag(TestTags.CHANGE_MASTER_KEY).performClick()
        compose.onNodeWithTag(TestTags.NEW_PASSWORD).performTextInput("changed")
        compose.onNodeWithTag(TestTags.NEW_CONFIRMATION).performTextInput("chagned")
        compose.onNodeWithTag(TestTags.SAVE_MASTER_KEY).performScrollTo().performClickWhenSettled(compose)
        compose.onNodeWithText(context.getString(R.string.create_database_password_mismatch)).performScrollTo().assertIsDisplayed()

        compose.onNodeWithTag(TestTags.NEW_CONFIRMATION).performTextClearance()
        compose.onNodeWithTag(TestTags.NEW_CONFIRMATION).performTextInput("changed")
        compose.onNodeWithTag(TestTags.SAVE_MASTER_KEY).performScrollTo().performClickWhenSettled(compose)
        waitForText(context.getString(R.string.master_key_changed_title), 30_000)
        compose.onNodeWithText(context.getString(R.string.close_dialog)).performClick()
        compose.onNodeWithText("Second entry").assertIsDisplayed()

        savedFile("changed").use { assertEquals(listOf("Sample entry", "Second entry"), it.entries.map { entry -> entry.title }) }
        val old = assertThrows(KdbxException::class.java) { savedFile().close() }
        assertEquals(KdbxFailure.CREDENTIALS, old.failure)

        // The open database carries the new key, so changes still save.
        compose.onNodeWithText("Sample entry").performClick()
        compose.onNodeWithTag(TestTags.DELETE_ENTRY).performClick()
        compose.onNodeWithTag(TestTags.CONFIRM_DELETE).performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("Sample entry")).fetchSemanticsNodes().isEmpty() }
        savedFile("changed").use { assertEquals(listOf("Second entry"), it.entries.map { entry -> entry.title }) }
    }

    @Test
    fun neverWritesOverTheOpenDatabaseOrItsKeyFile() = withDatabase("attachments-modern.kdbx") { scenario ->
        fun document(name: String, content: ByteArray): Pair<File, Uri> {
            val file = File(context.cacheDir, "fixtures/$name").apply { writeBytes(content) }
            return file to FileProvider.getUriForFile(context, "app.keeberry.fixtures", file)
        }
        // Any file can be a key file, and these don't look like one.
        val first = document("first.jpg", ByteArray(20_000) { (it * 3).toByte() })
        val second = document("second.jpg", ByteArray(20_000) { (it * 5).toByte() })
        val original = File(context.cacheDir, "fixtures/$fixture").readBytes()
        val rekeyed = savedFile().use { KdbxSaver(argon2 = context.nativeArgon2()).changeKey(original, it.key!!, null, first.first::inputStream) }
        rekeyed.key.close()
        val database = document(fixture, rekeyed.bytes)

        lateinit var model: DatabaseViewModel
        scenario.onActivity {
            model = ViewModelProvider(it)[DatabaseViewModel::class.java]
            model.setKeyFile(first.second, "first.jpg")
            model.unlock(database.second, it)
        }
        compose.waitUntil(30_000) { model.database != null || model.error != null }
        fun onMain(block: () -> Unit) = scenario.onActivity { block() }
        fun saveNote(target: Uri) = onMain {
            val entry = model.database!!.entries.single { it.title == "Sample entry" }
            model.savingAttachment = DatabaseViewModel.AttachmentRef(entry.key!!, "note.txt", null)
            model.saveAttachment(target)
        }
        fun assertRefused(document: Pair<File, Uri>, message: Int) {
            val (file, uri) = document
            val content = file.readBytes()
            // The second is how another provider would list the same file.
            for (target in listOf(uri, uri.buildUpon().appendQueryParameter("link", "2").build())) {
                onMain {
                    model.startKeyChange()
                    model.createKeyFile(target, "new.keyx")
                }
                compose.waitUntil(15_000) { model.keyChange!!.let { it.error != null || it.credentials.keyUri != null } }
                assertEquals(message, model.keyChange!!.error)
                onMain { model.discardKeyChange() }
                assertArrayEquals(content, file.readBytes())
                saveNote(target)
                compose.waitUntil(15_000) { !model.loadingAttachment }
                assertEquals(message, model.attachmentMessage)
                onMain { model.attachmentMessage = null }
                assertArrayEquals(content, file.readBytes())
            }
        }
        assertRefused(first, R.string.overwrite_key_file_error)
        assertRefused(database, R.string.overwrite_database_error)

        // With a new master key, it's the new key file that matters.
        scenario.onActivity {
            model.startKeyChange()
            model.keyChange!!.credentials.setKeyFile(second.second, "second.jpg")
            model.keyChange!!.credentials.onUsePasswordChanged(false)
            model.changeMasterKey(it)
        }
        compose.waitUntil(30_000) { model.keyChanged || model.keyChange?.error != null }
        onMain { model.keyChanged = false }
        assertRefused(second, R.string.overwrite_key_file_error)

        // Any other file is fine.
        saveNote(document("note.txt", ByteArray(0)).second)
        compose.waitUntil(15_000) { !model.loadingAttachment }
        assertNull(model.attachmentMessage)
        assertTrue(File(context.cacheDir, "fixtures/note.txt").length() > 0)
    }

    @Test
    fun showsFieldsGroupsAndEntriesStoredTwiceUnderOneName() = withDatabase(edit = { root ->
        val top = root.child("Root")!!.child("Group")!!
        fun title(entry: XmlNode) = entry.childrenNamed("String").first { it.child("Key")?.text == "Title" }.child("Value")!!
        fun string(entry: XmlNode, key: String, value: String) = entry.add("String").apply {
            add("Key", key)
            add("Value", value)
        }
        val sample = top.childrenNamed("Entry").first { title(it).text == "Sample entry" }
        string(sample, "Note", "first note")
        string(sample, "Note", "second note")
        string(sample, "UserName", "another-user")
        // A copy of the second entry, UUID and all, with its own user name.
        val second = top.childrenNamed("Entry").first { title(it).text == "Second entry" }
        top.children.add(second.deepCopy().also { copy ->
            title(copy).text = "Copied entry"
            string(copy, "UserName", "copied-user")
        })
        repeat(2) { index ->
            top.add("Group").apply {
                add("UUID", java.util.Base64.getEncoder().encodeToString(ByteArray(16) { 7 }))
                add("Name", if (index == 0) "Banking" else "Banking again")
            }
        }
    }) {
        unlock()
        compose.onNodeWithTag(TestTags.groupRow("Banking")).assertIsDisplayed()
        compose.onNodeWithTag(TestTags.groupRow("Banking again")).assertDoesNotExist()
        compose.onNodeWithText("Sample entry").performClick()
        for (value in listOf("first note", "second note", "another-user")) {
            compose.onNodeWithText(value).performScrollTo().assertIsDisplayed()
        }
        backToTheList()
        // The copy opens itself, not the entry whose UUID it shares.
        compose.onNodeWithText("Copied entry").performScrollTo().performClick()
        compose.onNodeWithText("copied-user").performScrollTo().assertIsDisplayed()
        compose.onAllNodes(hasTestTag(TestTags.EDIT_ENTRY)).assertCountEquals(0)
        backToTheList()

        // Editing keeps the second user name as a field to rename or remove, rather than dropping it.
        compose.onNodeWithText("Sample entry").performClick()
        compose.onNodeWithTag(TestTags.EDIT_ENTRY).performClick()
        compose.onNodeWithText("another-user").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(TestTags.SAVE_ENTRY).performClick()
        compose.onNodeWithText(context.getString(R.string.entry_field_name_taken)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun aKeyFilePickerLeftOpenLocksTheDatabase() = withDatabase { scenario ->
        DatabaseActivity.pickerAllowanceMs = 1_000
        unlock()
        compose.onNodeWithTag(TestTags.MORE_OPTIONS).performClick()
        compose.onNodeWithTag(TestTags.CHANGE_MASTER_KEY).performClick()
        compose.onNodeWithTag(TestTags.NEW_PASSWORD).performTextInput("changed")
        Espresso.closeSoftKeyboard()
        compose.onNodeWithTag(TestTags.PICK_KEY_FILE).performScrollTo().performClick()
        // The user may have gone on from the picker to another app, which this screen can't tell.
        waitForState(scenario, Lifecycle.State.DESTROYED)
        pressBackOutsideTheApp()
    }

    @Test
    fun aKeyFilePickerLeftOpenClearsTheTypedPassword() = withDatabase { scenario ->
        DatabaseActivity.pickerAllowanceMs = 1_000
        compose.onNodeWithTag(TestTags.PASSWORD).performTextInput("fixture-only")
        Espresso.closeSoftKeyboard()
        compose.onNodeWithTag(TestTags.PICK_KEY_FILE).performClick()
        waitForState(scenario, Lifecycle.State.CREATED)
        Thread.sleep(2_000)
        pressBackOutsideTheApp()
        waitForState(scenario, Lifecycle.State.RESUMED)
        // The password field hides its text, so unlocking shows that it was cleared.
        compose.onNodeWithTag(TestTags.UNLOCK).performClickWhenSettled(compose)
        waitForText(context.getString(R.string.database_credentials_error))
    }

    @Test
    fun comingBackFromAKeyFilePickerKeepsWhatWasTyped() = withDatabase { scenario ->
        compose.onNodeWithTag(TestTags.PASSWORD).performTextInput("fixture-only")
        Espresso.closeSoftKeyboard()
        compose.onNodeWithTag(TestTags.PICK_KEY_FILE).performClick()
        waitForState(scenario, Lifecycle.State.CREATED)
        pressBackOutsideTheApp()
        waitForState(scenario, Lifecycle.State.RESUMED)
        compose.onNodeWithTag(TestTags.UNLOCK).performClickWhenSettled(compose)
        waitForText("Sample entry")
    }

    @Test
    fun anAppOpeningAnAttachmentKeepsTheDatabaseOpenOnlyUntilTheUserIsBack() = withDatabase("attachments-modern.kdbx") { scenario ->
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        // Stands in for the app that opens it, which the device may not have: nothing is launched.
        val viewer = Instrumentation.ActivityMonitor(IntentFilter(Intent.ACTION_VIEW, "*/*"), null, true)
        instrumentation.addMonitor(viewer)
        try {
            unlock()
            compose.onNodeWithText("Sample entry").performClick()
            fun openNote(times: Int) {
                compose.onNodeWithTag(TestTags.attachment("note.txt")).performScrollTo().performClick()
                compose.waitUntil(15_000) { viewer.hits == times }
            }
            openNote(1)
            // The app showing it stops this screen, and the database stays open meanwhile.
            scenario.moveToState(Lifecycle.State.CREATED)
            assertEquals(Lifecycle.State.CREATED, scenario.state)
            scenario.moveToState(Lifecycle.State.RESUMED)
            openNote(2)
            // Backing out of the chooser that asks which app opens it only pauses this screen.
            scenario.moveToState(Lifecycle.State.STARTED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            // So leaving the app now locks the database right away.
            scenario.moveToState(Lifecycle.State.CREATED)
            assertEquals(Lifecycle.State.DESTROYED, scenario.state)
        } finally {
            instrumentation.removeMonitor(viewer)
        }
    }

    private fun waitForState(scenario: ActivityScenario<DatabaseActivity>, state: Lifecycle.State, timeout: Long = 15_000) {
        val end = System.currentTimeMillis() + timeout
        while (scenario.state != state) {
            check(System.currentTimeMillis() < end) { "Still ${scenario.state}, expected $state" }
            Thread.sleep(100)
        }
    }

    /** Back in the system's file picker, which Espresso can't reach. */
    private fun pressBackOutsideTheApp() {
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("input keyevent KEYCODE_BACK").close()
    }

    @Test
    fun closingTheMasterKeyFormLeavesTheKeyAsItWas() = withDatabase {
        unlock()
        compose.onNodeWithTag(TestTags.MORE_OPTIONS).performClick()
        compose.onNodeWithTag(TestTags.CHANGE_MASTER_KEY).performClick()
        compose.onNodeWithTag(TestTags.NEW_PASSWORD).performTextInput("changed")
        Espresso.closeSoftKeyboard()
        Espresso.pressBack()
        compose.onNodeWithText("Second entry").assertIsDisplayed()
        compose.onAllNodes(hasTestTag(TestTags.SAVE_MASTER_KEY)).assertCountEquals(0)
        savedFile().close()
    }

    @Test
    fun opensSettingsFromAnOpenDatabase() = withDatabase {
        unlock()
        compose.onNodeWithTag(TestTags.MORE_OPTIONS).performClick()
        compose.onNodeWithTag(TestTags.OPEN_SETTINGS).performClick()
        compose.scrollListTo(TestTags.SETTINGS, hasText(context.getString(R.string.settings_recent_limit))).assertIsDisplayed()
        Espresso.pressBack()
        // Still unlocked, where it was.
        compose.onNodeWithText("Second entry").assertIsDisplayed()
    }

    @Test
    fun changingTheThemeKeepsTheDatabaseOpen() = withDatabase { scenario ->
        val settings = AppSettings(context)
        fun nightMode(): Int {
            var mode = 0
            scenario.onActivity { mode = it.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK }
            return mode
        }
        try {
            unlock()
            val device = nightMode()
            compose.onNodeWithTag(TestTags.MORE_OPTIONS).performClick()
            compose.onNodeWithTag(TestTags.OPEN_SETTINGS).performClick()
            compose.onNodeWithTag(TestTags.DARK_THEME_SWITCH).performClick()
            assertNotEquals(AppSettings.Theme.SYSTEM, settings.theme)
            compose.waitUntil(10_000) { nightMode() != device }
            compose.onNodeWithTag(TestTags.DARK_THEME_SWITCH).assertExists()
            Espresso.pressBack()
            compose.onNodeWithText("Second entry").assertIsDisplayed()
        } finally {
            settings.theme = AppSettings.Theme.SYSTEM
        }
    }

    @Test
    fun leavingTheAppFromSettingsLocksTheDatabase() = withDatabase { scenario ->
        unlock()
        compose.onNodeWithTag(TestTags.MORE_OPTIONS).performClick()
        compose.onNodeWithTag(TestTags.OPEN_SETTINGS).performClick()
        scenario.moveToState(Lifecycle.State.CREATED)
        assertEquals(Lifecycle.State.DESTROYED, scenario.state)
    }

    private var fixture = ""

    /** RFC 4226's test secret, in base32. */
    private val RFC_SECRET = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"

    /** The fixture file as the app left it. */
    private fun savedFile(password: String = "fixture-only"): Database = File(context.cacheDir, "fixtures/$fixture").inputStream().use {
        KdbxReader(NativeArgon2(1L shl 30)).open(it, password.toCharArray())
    }

    /** Opens [fixture], changed first by [edit] when given, as another app could have written it. */
    private fun withDatabase(
        fixture: String = "modern-argon2id.kdbx",
        edit: ((XmlNode) -> Unit)? = null,
        test: (ActivityScenario<DatabaseActivity>) -> Unit,
    ) {
        this.fixture = fixture
        val uri = Fixtures.uri(fixture)
        if (edit != null) {
            val file = File(context.cacheDir, "fixtures/$fixture")
            val original = file.readBytes()
            savedFile().use { database ->
                file.writeBytes(KdbxSaver().edit(original, database.key!!) { document -> edit(document.root) })
            }
        }
        val intent = Intent(context, DatabaseActivity::class.java)
            .setData(uri)
            .putExtra(DatabaseActivity.EXTRA_DISPLAY_NAME, fixture)
        ActivityScenario.launch<DatabaseActivity>(intent).use(test)
    }

    private fun unlock(password: String = "fixture-only", waitFor: String = "Sample entry") {
        compose.onNodeWithTag(TestTags.PASSWORD).performTextInput(password)
        compose.onNodeWithTag(TestTags.UNLOCK).performClickWhenSettled(compose)
        waitForText(waitFor)
    }

    /** The window of the field tagged [tag] leaves it, and every view in it, out of what autofill services are given. */
    private fun assertKeptFromAutofill(tag: String) {
        val root = compose.onNodeWithTag(tag).fetchSemanticsNode().root as ViewRootForTest
        var important = true
        InstrumentationRegistry.getInstrumentation().runOnMainSync { important = root.view.isImportantForAutofill }
        assertFalse(tag, important)
    }

    /** Back from an entry's details to the list, which a wide window already shows beside them. */
    private fun backToTheList() {
        compose.waitForIdle()
        if (compose.onAllNodes(hasTestTag(TestTags.SEARCH)).fetchSemanticsNodes().isEmpty()) Espresso.pressBack()
        compose.onNodeWithTag(TestTags.SEARCH).assertIsDisplayed()
    }

    private fun result(title: String) =
        compose.onNode(hasText(title) and hasAnyAncestor(hasTestTag(TestTags.SEARCH_RESULTS)))

    private fun showPassword() =
        context.getString(R.string.database_show_field, context.getString(R.string.field_password))

    /** The form stays open until the file is written, and the typed text matches while it is open. */
    private fun waitForSaved() {
        compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag(TestTags.SAVE_ENTRY)).fetchSemanticsNodes().isEmpty() }
    }

    private fun waitForText(text: String, timeout: Long = 15_000) {
        compose.waitUntil(timeout) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
    }
}
