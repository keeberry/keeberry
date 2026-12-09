package app.keeberry

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedAttachmentsTest {
    private val attachments = SharedAttachments()
    private val main = SharedAttachments.Owner()
    private val autofill = SharedAttachments.Owner()

    @Test
    fun clearingAnOwnerWipesOnlyWhatItShared() {
        val report = ByteArray(1_000) { (it * 31).toByte() }
        val reportContent = report.copyOf()
        val notesContent = ByteArray(100) { (it * 7).toByte() }
        val reportToken = attachments.add(main, "report.pdf", "application/pdf", reportContent)
        val notesToken = attachments.add(autofill, "notes.txt", "text/plain", notesContent)
        val notes = attachments.find(notesToken)!!
        assertEquals("notes.txt", notes.name)
        assertEquals("text/plain", notes.type)

        attachments.clear(autofill)
        // Served no more, and wiped. A viewer that still has it open gets nothing, not zeroed bytes.
        assertNull(attachments.find(notesToken))
        assertTrue(notesContent.all { it == 0.toByte() })
        assertNull(notes.read(0, 10, ByteArray(10)))
        // The other owner's attachment still reads in full.
        val read = ByteArray(1_000)
        assertEquals(1_000, attachments.find(reportToken)!!.read(0, 1_000, read))
        assertArrayEquals(report, read)

        attachments.clear(main)
        assertNull(attachments.find(reportToken))
        assertTrue(reportContent.all { it == 0.toByte() })
    }

    @Test
    fun anOwnerSharesAgainAfterClearing() {
        attachments.add(main, "old.txt", "text/plain", ByteArray(10))
        attachments.clear(main)
        val token = attachments.add(main, "new.txt", "text/plain", ByteArray(10) { 1 })
        assertEquals("new.txt", attachments.find(token)!!.name)
        // Clearing an owner with nothing shared does nothing.
        attachments.clear(autofill)
        assertEquals("new.txt", attachments.find(token)!!.name)
    }

    @Test
    fun readsFromAnOffsetUpToTheEnd() {
        val content = ByteArray(100) { it.toByte() }
        val shared = attachments.find(attachments.add(main, "a.bin", "application/octet-stream", content.copyOf()))!!
        val data = ByteArray(30)
        assertEquals(30, shared.read(10, 30, data))
        assertArrayEquals(content.copyOfRange(10, 40), data)
        assertEquals(20, shared.read(80, 30, data))
        assertArrayEquals(content.copyOfRange(80, 100), data.copyOf(20))
        assertEquals(0, shared.read(100, 30, data))
    }

    @Test
    fun eachAttachmentHasARandomTokenOfItsOwn() {
        val first = attachments.add(main, "a.txt", "text/plain", ByteArray(1))
        val second = attachments.add(main, "a.txt", "text/plain", ByteArray(1))
        assertNotEquals(first, second)
        assertTrue(Regex("[0-9a-f]{32}").matches(first))
        assertSame(main, attachments.find(first)!!.owner)
        assertNull(attachments.find("0".repeat(32)))
    }
}
