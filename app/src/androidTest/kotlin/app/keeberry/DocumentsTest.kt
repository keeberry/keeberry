package app.keeberry

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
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
        assertEquals("picked.bin", context.writeNewKeyFile(uri, "fallback.keyx"))
        assertTrue(file.readText().endsWith("</KeyFile>\n"))
        assertEquals(32, readKeyFile(file.inputStream()).size)

        file.writeBytes(old)
        FixtureProvider.failingWrites = 1
        assertNull(context.writeNewKeyFile(uri, "fallback.keyx"))
        assertArrayEquals(old, file.readBytes())
    }
}
