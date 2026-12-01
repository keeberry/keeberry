package app.keeberry

import app.keeberry.kdbx.sha256
import java.io.File
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SaveBackupsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val original = "the database before the save".toByteArray()
    private val replacement = "the database after the save".toByteArray()

    private fun backups() = SaveBackups(File(folder.root, "backups"))

    @Test
    fun aBackupInUseIsNotPendingUntilReleased() {
        val backups = backups()
        val backup = backups.keep("content://docs/a.kdbx", "a.kdbx", original, replacement, 1_000)
        assertTrue(backups.pending().isEmpty())

        backups.release(backup)
        val pending = backups().pending().single()
        assertEquals("content://docs/a.kdbx", pending.uri)
        assertEquals("a.kdbx", pending.name)
        assertEquals(1_000L, pending.time)
        assertArrayEquals(original, backups.bytes(pending))
    }

    @Test
    fun discardingDeletesEverything() {
        val backups = backups()
        val backup = backups.keep("content://docs/a.kdbx", "a.kdbx", original, replacement, 1_000)
        backups.discard(backup)
        assertTrue(backups.pending().isEmpty())
        assertTrue(File(folder.root, "backups").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun theFileAsItIsNowTellsWhatBecameOfTheSave() {
        val backups = backups()
        val backup = backups.keep("content://docs/a.kdbx", "a.kdbx", original, replacement, 1_000)
        try {
            assertEquals(SaveBackups.Outcome.SAVED, backups.outcome(backup, sha256(replacement)))
            assertEquals(SaveBackups.Outcome.UNCHANGED, backups.outcome(backup, sha256(original)))
            assertEquals(SaveBackups.Outcome.CHANGED, backups.outcome(backup, sha256(replacement.copyOf(5))))
            assertEquals(SaveBackups.Outcome.UNREADABLE, backups.outcome(backup, null))
        } finally {
            backups.discard(backup)
        }
    }

    @Test
    fun pendingListsTheNewestFirst() {
        val backups = backups()
        backups.release(backups.keep("content://docs/a.kdbx", "a.kdbx", original, replacement, 1_000))
        backups.release(backups.keep("content://docs/b.kdbx", "b.kdbx", original, replacement, 3_000))
        backups.release(backups.keep("content://docs/a.kdbx", "a.kdbx", replacement, original, 2_000))
        assertEquals(listOf(3_000L, 2_000L, 1_000L), backups.pending().map { it.time })
    }

    @Test
    fun aDamagedCopyIsDropped() {
        val backups = backups()
        val backup = backups.keep("content://docs/a.kdbx", "a.kdbx", original, replacement, 1_000)
        backups.release(backup)
        File(folder.root, "backups/${backup.id}.kdbx").writeBytes("something else".toByteArray())
        assertTrue(backups.pending().isEmpty())
        assertTrue(File(folder.root, "backups").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun aCopyThatWasNeverFinishedIsCleanedUp() {
        val directory = File(folder.root, "backups").apply { mkdirs() }
        File(directory, "0123456789abcdef0123456789abcdef.kdbx").writeBytes(original)
        File(directory, "fedcba9876543210fedcba9876543210.properties.tmp").writeText("uri=content://docs/a.kdbx")
        assertTrue(backups().pending().isEmpty())
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun aCopyInUseIsNotCleanedUpByAnotherCheck() {
        val backups = backups()
        val backup = backups.keep("content://docs/a.kdbx", "a.kdbx", original, replacement, 1_000)
        try {
            assertTrue(backups().pending().isEmpty())
            assertTrue(File(folder.root, "backups/${backup.id}.kdbx").isFile)
        } finally {
            backups.discard(backup)
        }
    }

    @Test
    fun aCopyThatCantBeStoredLeavesNothingBehind() {
        // A file where the directory should be makes every write fail.
        val blocked = File(folder.root, "backups").apply { writeText("not a directory") }
        try {
            backups().keep("content://docs/a.kdbx", "a.kdbx", original, replacement, 1_000)
            fail("Expected the copy to fail")
        } catch (_: IOException) {
        }
        assertFalse(blocked.isDirectory)
        blocked.delete()
        assertTrue(backups().pending().isEmpty())
    }
}
