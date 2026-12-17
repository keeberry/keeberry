package app.keeberry

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.keeberry.kdbx.KeePassFile
import app.keeberry.kdbx.readKeyFile
import java.io.File
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Writing to what the picker returns for a new file, which can be a file the user chose to overwrite. */
@RunWith(AndroidJUnit4::class)
class DocumentsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val file = File(context.cacheDir, "fixtures/picked.bin").apply { parentFile?.mkdirs() }
    private val uri: Uri = FileProvider.getUriForFile(context, "app.keeberry.fixtures", file)
    private val old = ByteArray(200_000) { (it * 31).toByte() }
    private val new = ByteArray(1_000) { (it * 7).toByte() }

    @After
    fun reset() {
        FixtureProvider.failingWrites = 0
        FixtureProvider.truncates = true
        file.delete()
    }

    @Test
    fun replacesTheWholeOfALongerFile() {
        for (content in listOf(ByteArray(0), old)) {
            file.writeBytes(content)
            context.writePickedDocument(uri, new)
            assertArrayEquals(new, file.readBytes())
        }
    }

    @Test
    fun aFailedWriteGivesAnOverwrittenFileItsContentBack() {
        file.writeBytes(old)
        FixtureProvider.failingWrites = 1
        assertThrows(IOException::class.java) { context.writePickedDocument(uri, new) }
        assertArrayEquals(old, file.readBytes())
    }

    @Test
    fun aFailedWriteDeletesANewFile() {
        file.writeBytes(ByteArray(0))
        FixtureProvider.failingWrites = 1
        assertThrows(IOException::class.java) { context.writePickedDocument(uri, new) }
        assertFalse(file.exists())
    }

    @Test
    fun aProviderThatCantClearAFileStillTakesNewOnesAndKeepsLongerOnes() {
        FixtureProvider.truncates = false
        file.writeBytes(ByteArray(0))
        context.writePickedDocument(uri, new)
        assertArrayEquals(new, file.readBytes())
        // What's left of the longer file would follow the new content, so it's put back instead.
        file.writeBytes(old)
        assertThrows(IOException::class.java) { context.writePickedDocument(uri, new) }
        assertArrayEquals(old, file.readBytes())
    }

    @Test
    fun discardingDeletesOnlyAnEmptyFile() {
        file.writeBytes(old)
        context.discardPickedDocument(uri)
        assertArrayEquals(old, file.readBytes())
        file.writeBytes(ByteArray(0))
        context.discardPickedDocument(uri)
        assertFalse(file.exists())
        // Already gone, which is no reason to fail.
        context.discardPickedDocument(uri)
    }

    @Test
    fun aNewKeyFileReplacesTheWholeOfALongerFile() {
        file.writeBytes(old)
        assertEquals("picked.bin", context.writeNewKeyFile(uri, "fallback.keyx").name)
        assertTrue(file.readText().endsWith("</KeyFile>\n"))
        assertEquals(32, readKeyFile(file.inputStream()).size)

        file.writeBytes(old)
        FixtureProvider.failingWrites = 1
        val failed = context.writeNewKeyFile(uri, "fallback.keyx")
        assertNull(failed.name)
        assertEquals(R.string.create_database_key_file_save_error, failed.error)
        assertArrayEquals(old, file.readBytes())
    }

    @Test
    fun aNewKeyFileNeverReplacesAKeePassFile() {
        val key = Fixtures.bytes("fixture.keyx")
        val database = Fixtures.bytes("password.kdbx")
        for ((content, message) in listOf(key to R.string.overwrite_key_file_error, database to R.string.overwrite_database_error)) {
            file.writeBytes(content)
            val refused = context.writeNewKeyFile(uri, "fallback.keyx")
            assertNull(refused.name)
            assertEquals(message, refused.error)
            assertArrayEquals(content, file.readBytes())
        }
    }

    @Test
    fun refusesToOverwriteTheFilesADatabaseNeeds() {
        fun refusal(keyFile: Uri? = null, database: Uri? = null): Int? = try {
            context.checkOverwrite(uri, setOf(KeePassFile.KEY_FILE), keyFile, database)
            null
        } catch (error: OverwriteException) {
            error.messageId
        }
        val other = Fixtures.uri("password.kdbx")
        // Any file can be a key file, and one file can be listed under two links.
        file.writeBytes(old)
        val link = uri.buildUpon().appendQueryParameter("link", "2").build()
        for (same in listOf(uri, link)) {
            assertEquals(R.string.overwrite_key_file_error, refusal(keyFile = same))
            assertEquals(R.string.overwrite_database_error, refusal(database = same))
        }
        assertNull(refusal())
        assertNull(refusal(keyFile = other, database = other))
        // A database can be written over another one, which the picker asked about.
        file.writeBytes(Fixtures.bytes("modern-argon2d-chacha.kdbx"))
        assertNull(refusal(keyFile = other))
        // A new document.
        file.writeBytes(ByteArray(0))
        assertNull(refusal(keyFile = other, database = other))
        // One that can't be read is still known by its link.
        file.delete()
        assertNull(refusal(keyFile = other))
        assertEquals(R.string.overwrite_key_file_error, refusal(keyFile = uri))
    }
}
