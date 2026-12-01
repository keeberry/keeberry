package app.keeberry

import app.keeberry.kdbx.decodeHex
import app.keeberry.kdbx.hexString
import app.keeberry.kdbx.sha256
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Properties

/**
 * Copies of databases as they were just before a save replaced them, kept in app-private storage in
 * [directory] until the new file has been written and read back. Each copy is the encrypted file
 * byte for byte, so it opens with the same credentials and holds nothing the file didn't.
 *
 * A copy left here once no save is under way means a save was cut short, by the app being killed or
 * the device losing power while it wrote, and the original may be damaged. [outcome] tells from the
 * file as it is now whether that save in fact finished or never touched the file; otherwise the user
 * decides what to do with the copy.
 *
 * Saves under way in this process are tracked across instances, so [pending] leaves their copies
 * alone, even while a screen that has closed finishes one.
 */
internal class SaveBackups(private val directory: File, private val random: SecureRandom = SecureRandom()) {
    /** A kept copy of the file at [uri], named [name] when it was saved at [time], in milliseconds. */
    class Backup internal constructor(
        val id: String,
        val uri: String,
        val name: String,
        val time: Long,
        internal val original: ByteArray,
        internal val replacement: ByteArray,
    )

    /** What became of the save a backup was kept for, judged from the file as it is now. */
    enum class Outcome {
        /** The file holds what the save wrote, so it finished and the copy isn't needed. */
        SAVED,

        /** The file is as it was before the save, which never changed it or put it back. */
        UNCHANGED,

        /** The file is neither: cut short partway, or changed by another app since. */
        CHANGED,

        /** The file can't be read now, so what happened can't be told. */
        UNREADABLE,
    }

    /**
     * Writes [original], the file at [uri] about to be replaced with [replacement], to storage and
     * marks it as in use by a save under way, until [discard] or [release]. Throws [IOException] if it
     * can't be stored in full, in which case nothing is left behind and the file shouldn't be replaced.
     */
    fun keep(uri: String, name: String, original: ByteArray, replacement: ByteArray, time: Long): Backup {
        val id = ByteArray(16).also(random::nextBytes).hexString()
        val backup = Backup(id, uri, name, time, sha256(original), sha256(replacement))
        synchronized(active) { active.add(id) }
        try {
            if (!directory.isDirectory && !directory.mkdirs()) throw IOException("No backup directory")
            // The copy is complete on disk before its description, which is what marks it as kept.
            writeSynced(dataFile(id), original)
            val description = Properties().apply {
                setProperty(URI, uri)
                setProperty(NAME, name)
                setProperty(TIME, time.toString())
                setProperty(ORIGINAL, backup.original.hexString())
                setProperty(REPLACEMENT, backup.replacement.hexString())
            }
            val pending = File(directory, "$id$TEMPORARY")
            FileOutputStream(pending).use { output ->
                description.store(output, null)
                output.fd.sync()
            }
            if (!pending.renameTo(descriptionFile(id))) throw IOException("Couldn't store the backup")
            return backup
        } catch (error: Throwable) {
            discard(backup)
            throw error
        }
    }

    /** Ends the save [backup] was kept for, keeping the copy for the user to recover the file from. */
    fun release(backup: Backup) {
        synchronized(active) { active.remove(backup.id) }
    }

    /** Deletes [backup] for good, once the save it was kept for is no longer at risk. */
    fun discard(backup: Backup) {
        dataFile(backup.id).delete()
        descriptionFile(backup.id).delete()
        File(directory, "${backup.id}$TEMPORARY").delete()
        release(backup)
    }

    /**
     * The copies no save under way is using, newest first. Copies that are damaged, and parts of
     * copies that were never finished, are deleted.
     */
    fun pending(): List<Backup> {
        val inUse = synchronized(active) { active.toSet() }
        val files = directory.listFiles().orEmpty().filter { it.name.substringBefore('.') !in inUse }
        val found = files.filter { it.name.endsWith(DESCRIPTION) }.mapNotNull { read(it.name.removeSuffix(DESCRIPTION)) }
        val kept = found.map { it.id }.toSet()
        // What's left is damaged, or was still being stored when the app stopped, before the save began.
        files.filter { it.name.substringBefore('.') !in kept }.forEach(File::delete)
        return found.sortedByDescending { it.time }
    }

    /** The bytes of the file as [backup] kept them. */
    fun bytes(backup: Backup): ByteArray = dataFile(backup.id).readBytes()

    /** What became of the save [backup] was kept for, given the SHA-256 of the file now, or null if it can't be read. */
    fun outcome(backup: Backup, current: ByteArray?): Outcome = when {
        current == null -> Outcome.UNREADABLE
        MessageDigest.isEqual(current, backup.replacement) -> Outcome.SAVED
        MessageDigest.isEqual(current, backup.original) -> Outcome.UNCHANGED
        else -> Outcome.CHANGED
    }

    /** The backup with [id], if its description reads and its copy is whole. */
    private fun read(id: String): Backup? {
        val description = Properties()
        try {
            descriptionFile(id).inputStream().use(description::load)
            val backup = Backup(
                id,
                description.getProperty(URI) ?: return null,
                description.getProperty(NAME).orEmpty(),
                description.getProperty(TIME)?.toLongOrNull() ?: return null,
                description.getProperty(ORIGINAL)?.decodeHex() ?: return null,
                description.getProperty(REPLACEMENT)?.decodeHex() ?: return null,
            )
            val data = dataFile(id)
            if (!data.isFile || !MessageDigest.isEqual(sha256(data.readBytes()), backup.original)) return null
            return backup
        } catch (_: IOException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
    }

    private fun dataFile(id: String) = File(directory, "$id$DATA")

    private fun descriptionFile(id: String) = File(directory, "$id$DESCRIPTION")

    private fun writeSynced(file: File, bytes: ByteArray) {
        FileOutputStream(file).use { output ->
            output.write(bytes)
            output.fd.sync()
        }
    }

    private companion object {
        /** Ids of the backups saves under way in this process are using. */
        val active = mutableSetOf<String>()

        const val DATA = ".kdbx"
        const val DESCRIPTION = ".properties"
        const val TEMPORARY = ".properties.tmp"
        const val URI = "uri"
        const val NAME = "name"
        const val TIME = "time"
        const val ORIGINAL = "original"
        const val REPLACEMENT = "replacement"
    }
}
