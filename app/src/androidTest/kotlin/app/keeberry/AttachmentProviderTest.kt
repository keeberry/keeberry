package app.keeberry

import android.content.Context
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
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
    private val owner = SharedAttachments.Owner()
    private val other = SharedAttachments.Owner()

    @After
    fun clear() {
        AttachmentProvider.clear(owner)
        AttachmentProvider.clear(other)
    }

    @Test
    fun servesASharedAttachmentFromMemoryUntilCleared() {
        val content = ByteArray(200_000) { (it * 31).toByte() }
        val uri = AttachmentProvider.share(context, owner, "report.pdf", content.copyOf())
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
        AttachmentProvider.clear(owner)
        assertNull(resolver.getType(uri))
        assertThrows(FileNotFoundException::class.java) { resolver.openFileDescriptor(uri, "r") }
    }

    @Test
    fun lockingOneDatabaseLeavesAnothersAttachmentsServed() {
        val report = ByteArray(200_000) { (it * 31).toByte() }
        val notes = ByteArray(1_000) { (it * 7).toByte() }
        // The main app opens a report, and autofill, with a database of its own, opens notes.
        val reportUri = AttachmentProvider.share(context, owner, "report.pdf", report.copyOf())
        val notesUri = AttachmentProvider.share(context, other, "notes.txt", notes.copyOf())
        resolver.openFileDescriptor(reportUri, "r")!!.use { reportDescriptor ->
            resolver.openFileDescriptor(notesUri, "r")!!.use { notesDescriptor ->
                // Autofill locks while viewers still have both open.
                AttachmentProvider.clear(other)
                FileInputStream(reportDescriptor.fileDescriptor).use { input -> assertArrayEquals(report, input.readBytes()) }
                FileInputStream(notesDescriptor.fileDescriptor).use { input ->
                    assertThrows(IOException::class.java) { input.readBytes() }
                }
            }
        }
        assertNull(resolver.getType(notesUri))
        assertThrows(FileNotFoundException::class.java) { resolver.openFileDescriptor(notesUri, "r") }
        // The main app's report is still served in full, to be opened again.
        assertEquals("application/pdf", resolver.getType(reportUri))
        resolver.openFileDescriptor(reportUri, "r")!!.use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).use { input -> assertArrayEquals(report, input.readBytes()) }
        }
        AttachmentProvider.clear(owner)
        assertThrows(FileNotFoundException::class.java) { resolver.openFileDescriptor(reportUri, "r") }
    }

    @Test
    fun anUnknownFileTypeIsPlainBytes() {
        assertEquals("application/octet-stream", AttachmentProvider.typeOf("backup.kdbx-old"))
        assertEquals("text/plain", AttachmentProvider.typeOf("NOTES.TXT"))
    }
}
