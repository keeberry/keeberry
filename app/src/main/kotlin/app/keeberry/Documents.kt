package app.keeberry

import android.content.Context
import android.net.Uri
import app.keeberry.kdbx.KdbxException
import app.keeberry.kdbx.KdbxFailure
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest

/** The reader's limit, so a save can read back any file that unlocked. */
internal const val MAX_FILE_BYTES = 256L * 1024 * 1024

/** The whole document at [uri], up to [MAX_FILE_BYTES]. */
internal fun Context.readDocument(uri: Uri): ByteArray {
    val input = contentResolver.openInputStream(uri) ?: throw FileNotFoundException()
    return input.use { source ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = source.read(buffer)
            if (count < 0) break
            output.write(buffer, 0, count)
            if (output.size() > MAX_FILE_BYTES) throw KdbxException(KdbxFailure.LIMIT)
        }
        output.toByteArray()
    }
}

/** The SHA-256 of the document at [uri], or null if it can't be read now. */
internal fun Context.documentHash(uri: Uri): ByteArray? = try {
    val digest = MessageDigest.getInstance("SHA-256")
    (contentResolver.openInputStream(uri) ?: throw FileNotFoundException()).use { source ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = source.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    digest.digest()
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
} catch (_: IllegalArgumentException) {
    null
}

/** Writes [bytes] over the document at [uri], calling [onOpened] once its old content may be gone. */
internal fun Context.writeDocument(uri: Uri, bytes: ByteArray, onOpened: () -> Unit = {}) {
    // Not every provider supports truncating. Reading the file back catches one that leaves old bytes.
    val output: OutputStream = try {
        contentResolver.openOutputStream(uri, "wt")
    } catch (_: IllegalArgumentException) {
        contentResolver.openOutputStream(uri, "w")
    } catch (_: UnsupportedOperationException) {
        contentResolver.openOutputStream(uri, "w")
    } ?: throw FileNotFoundException()
    onOpened()
    output.use { it.write(bytes) }
}

/** Writes [bytes] over the document at [uri] and reads them back, throwing [IOException] if they differ. */
internal fun Context.writeDocumentChecked(uri: Uri, bytes: ByteArray, onOpened: () -> Unit = {}) {
    writeDocument(uri, bytes, onOpened)
    if (!readDocument(uri).contentEquals(bytes)) throw IOException("The file doesn't read back as written")
}

/** Where [SaveBackups] keeps its copies: app-private storage that Android never backs up. */
internal fun Context.saveBackups(): SaveBackups = SaveBackups(java.io.File(noBackupFilesDir, "save-backups"))
