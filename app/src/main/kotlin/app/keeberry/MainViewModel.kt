package app.keeberry

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.core.net.toUri
import app.keeberry.kdbx.KdbxHeader
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The start screen: checks that a picked file is a database before opening it, and keeps the recent
 * databases. A check in progress outlives a configuration change.
 */
internal class MainViewModel(application: Application) : AndroidViewModel(application) {
    /** A checked database, ready for [DatabaseActivity]. */
    class OpenRequest(val uri: Uri, val name: String?)

    private val recents = RecentDatabases(application)

    var recentDatabases by mutableStateOf(recents.list())
        private set
    var checking by mutableStateOf(false)
        private set
    var message by mutableStateOf<Int?>(null)
    /** A recent database that couldn't be read, for example because it was deleted, until dismissed. */
    var unavailable by mutableStateOf<RecentDatabases.Recent?>(null)
    var openRequest by mutableStateOf<OpenRequest?>(null)
        private set
    /** The file name of a database just created, until its confirmation is dismissed. */
    var created by mutableStateOf<String?>(null)

    /** A save that was cut short, whose backup the start screen offers to recover the file from. */
    class InterruptedSave(val backup: SaveBackups.Backup, val canRestore: Boolean) {
        /** Whether the backup is being restored or copied. */
        var busy by mutableStateOf(false)
        var error by mutableStateOf<Int?>(null)
    }

    /** The interrupted save to ask about, one at a time, newest first. */
    var interrupted by mutableStateOf<InterruptedSave?>(null)
        private set
    /** What recovering from an interrupted save did, until dismissed. */
    var recovered by mutableStateOf<String?>(null)
    private var checkingBackups = false
    /** Backups the user chose to deal with later, which aren't asked about again while this screen lasts. */
    private val postponed = mutableSetOf<String>()

    /**
     * Looks for backups of saves that never finished. A save that did finish, or never touched the
     * file, leaves nothing to recover, so its backup is deleted without asking.
     */
    fun checkBackups() {
        if (checkingBackups || interrupted != null) return
        checkingBackups = true
        val skip = postponed.toSet()
        viewModelScope.launch {
            val found = withContext(Dispatchers.IO) { findInterrupted(skip) }
            checkingBackups = false
            if (interrupted == null) interrupted = found
        }
    }

    private fun findInterrupted(skip: Set<String>): InterruptedSave? {
        val app = getApplication<Application>()
        val backups = app.saveBackups()
        for (backup in backups.pending()) {
            if (backup.id in skip) continue
            when (val outcome = backups.outcome(backup, app.documentHash(backup.uri.toUri()))) {
                SaveBackups.Outcome.SAVED, SaveBackups.Outcome.UNCHANGED -> backups.discard(backup)
                else -> return InterruptedSave(backup, canRestore = outcome == SaveBackups.Outcome.CHANGED)
            }
        }
        return null
    }

    /** Writes the backup over the database's file, as it was before the save, and then deletes the backup. */
    fun restoreBackup() {
        val save = interrupted?.takeIf { it.canRestore } ?: return
        recover(save, R.string.backup_restore_error, R.string.backup_restored) { backups, bytes ->
            getApplication<Application>().writeDocumentChecked(save.backup.uri.toUri(), bytes)
            backups.discard(save.backup)
        }
    }

    /** Writes the backup to [target], a new document the user picked, and then deletes the backup. */
    fun copyBackup(target: Uri) {
        val save = interrupted ?: return
        recover(save, R.string.backup_copy_error, R.string.backup_copied) { backups, bytes ->
            val app = getApplication<Application>()
            try {
                app.writeDocumentChecked(target, bytes)
            } catch (error: Exception) {
                // The picker made the document, so a failed copy doesn't leave an empty file behind.
                app.deleteDocument(target)
                throw error
            }
            backups.discard(save.backup)
        }
    }

    private fun recover(save: InterruptedSave, failed: Int, done: Int, write: (SaveBackups, ByteArray) -> Unit) {
        if (save.busy) return
        save.busy = true
        save.error = null
        viewModelScope.launch {
            // Runs to the end, so leaving the screen can't leave a file half written.
            val succeeded = withContext(NonCancellable + Dispatchers.IO) {
                val backups = getApplication<Application>().saveBackups()
                try {
                    write(backups, backups.bytes(save.backup))
                    true
                } catch (_: Exception) {
                    false
                } catch (_: OutOfMemoryError) {
                    false
                }
            }
            save.busy = false
            if (!succeeded) {
                save.error = failed
                return@launch
            }
            recovered = getApplication<Application>().getString(done, save.backup.name)
            next(save)
        }
    }

    /** Deletes the backup for good, leaving the file as it is. */
    fun deleteBackup() {
        val save = interrupted ?: return
        if (save.busy) return
        getApplication<Application>().saveBackups().discard(save.backup)
        next(save)
    }

    /** Leaves the backup for later: it's asked about again next time KeeBerry starts. */
    fun postponeBackup() {
        val save = interrupted ?: return
        if (save.busy) return
        postponed.add(save.backup.id)
        next(save)
    }

    private fun next(save: InterruptedSave) {
        if (interrupted === save) interrupted = null
        checkBackups()
    }

    fun refreshRecents() {
        recentDatabases = recents.list()
    }

    /** A document from the picker, whose access is kept for the recent list when the provider allows. */
    fun onPicked(uri: Uri, pickFlags: Int) = check(uri, recents.keepAccess(uri, pickFlags))

    fun onRecentChosen(recent: RecentDatabases.Recent) = check(recent.uri, kept = true, recent)

    fun removeRecent(recent: RecentDatabases.Recent) {
        if (unavailable?.uri == recent.uri) unavailable = null
        recents.remove(recent.uri)
        refreshRecents()
    }

    /** A database [CreateDatabaseActivity] wrote, which it already added to the recent list. */
    fun onCreated(name: String) {
        refreshRecents()
        created = name
    }

    fun onOpened() {
        openRequest = null
    }

    private fun check(uri: Uri, kept: Boolean, recent: RecentDatabases.Recent? = null) {
        if (checking) return
        checking = true
        viewModelScope.launch {
            val (error, displayName) = withContext(Dispatchers.IO) {
                val error = inspect(uri)
                error to if (error == null) getApplication<Application>().documentName(uri) else null
            }
            checking = false
            if (error != null) {
                // A picked file that isn't a database doesn't need access kept. A recent database that
                // can't be read right now stays, since its provider may be offline.
                if (kept && !recents.contains(uri)) recents.release(uri)
                // A recent that can't be read at all may be gone for good, so it's named and can be
                // removed. Android doesn't reliably tell a deleted file from one that's offline.
                if (recent != null && error == R.string.file_unreadable) unavailable = recent
                else message = error
                return@launch
            }
            val name = displayName ?: recentDatabases.firstOrNull { it.uri == uri }?.name
            if (kept) {
                recents.add(uri, name ?: uri.lastPathSegment.orEmpty())
                refreshRecents()
            }
            openRequest = OpenRequest(uri, name)
        }
    }

    private fun inspect(uri: Uri): Int? = try {
        val stream = getApplication<Application>().contentResolver.openInputStream(uri)
        when {
            stream == null -> R.string.file_unreadable
            stream.use(KdbxHeader::isRecognized) -> null
            else -> R.string.file_not_kdbx
        }
    } catch (_: IOException) {
        R.string.file_unreadable
    } catch (_: SecurityException) {
        R.string.file_unreadable
    } catch (_: IllegalArgumentException) {
        R.string.file_unreadable
    }
}

/** The name a document provider shows for [uri], if it gives one. */
internal fun Context.documentName(uri: Uri): String? = try {
    contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (!cursor.moveToFirst()) return@use null
        val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (nameIndex < 0) return@use null
        cursor.getString(nameIndex)?.take(1024)
    }
} catch (_: SecurityException) {
    null
} catch (_: IllegalArgumentException) {
    null
}
