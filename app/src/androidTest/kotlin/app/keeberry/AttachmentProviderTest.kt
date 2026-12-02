package app.keeberry

import android.content.Context
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AttachmentProviderTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val resolver = context.contentResolver

    @After
    fun clear() = AttachmentProvider.clear()

    @Test
    fun servesASharedAttachmentFromMemoryUntilCleared() {
        val content = ByteArray(200_000) { (it * 31).toByte() }
        val uri = AttachmentProvider.share(context, "report.pdf", content.copyOf())
        assertEquals("application/pdf", resolver.getType(uri))
        resolver.query(uri, null, null, null, null)!!.use { cursor ->
            cursor.moveToFirst()
            assertEquals("report.pdf", cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)))
            assertEquals(200_000L, cursor.getLong(cursor.getColumnIndexOrThrow(OpenableColumns.SIZE)))
        }
        resolver.openFileDescriptor(uri, "r")!!.use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).use { input ->
                assertArrayEquals(content, input.readBytes())
                // Viewers such as PDF readers jump around the file.
                val channel = input.channel
                channel.position(150_000)
                val tail = ByteBuffer.allocate(10)
                channel.read(tail)
                assertArrayEquals(content.copyOfRange(150_000, 150_010), tail.array())
            }
        }
        assertThrows(SecurityException::class.java) { resolver.openFileDescriptor(uri, "w") }
        // Once the database locks, it's gone.
        AttachmentProvider.clear()
        assertNull(resolver.getType(uri))
        assertThrows(FileNotFoundException::class.java) { resolver.openFileDescriptor(uri, "r") }
    }

    @Test
    fun anUnknownFileTypeIsPlainBytes() {
        assertEquals("application/octet-stream", AttachmentProvider.typeOf("backup.kdbx-old"))
        assertEquals("text/plain", AttachmentProvider.typeOf("NOTES.TXT"))
    }
}
