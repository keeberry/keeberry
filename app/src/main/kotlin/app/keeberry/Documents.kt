package app.keeberry

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import app.keeberry.kdbx.KdbxException
import app.keeberry.kdbx.KdbxFailure
import app.keeberry.kdbx.KeePassFile
import app.keeberry.kdbx.MAX_KEY_FILE_FORMAT_BYTES
import app.keeberry.kdbx.keePassFile
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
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
    } catch (_: FileNotFoundException) {
        // How some providers answer a mode they don't know. A document that's really gone throws again.
        contentResolver.openOutputStream(uri, "w")
    } ?: throw FileNotFoundException()
    onOpened()
    output.use { it.write(bytes) }
}

/** Writes [bytes] over the document at [uri] and reads them back, throwing [IOException] if they differ. */
internal fun Context.writeDocumentChecked(uri: Uri, bytes: ByteArray, onOpened: () -> Unit = {}) {
    writeDocument(uri, bytes, onOpened)
    if (!documentHolds(uri, bytes)) throw IOException("The file doesn't read back as written")
}

/** Whether the document at [uri] holds [bytes] and nothing more. What it reads is wiped, as it can be a new key file. */
private fun Context.documentHolds(uri: Uri, bytes: ByteArray): Boolean {
    val input = contentResolver.openInputStream(uri) ?: throw FileNotFoundException()
    val buffer = ByteArray(64 * 1024)
    try {
        return input.use { source ->
            var size = 0
            var same = true
            while (same) {
                val count = source.read(buffer)
                if (count < 0) break
                same = count <= bytes.size - size && ByteBuffer.wrap(buffer, 0, count) == ByteBuffer.wrap(bytes, size, count)
                size += count
            }
            same && size == bytes.size
        }
    } finally {
        buffer.fill(0)
    }
}

/** Thrown instead of writing over a file that a database can't be opened without. [messageId] says what it is. */
internal class OverwriteException(val messageId: Int) : Exception()

/**
 * Throws [OverwriteException] if the document at [uri] that the picker returned for a new file is one
 * the user chose to overwrite, and losing it would lose a database: a file whose content shows it to be
 * one of [kinds], or the one at [keyFile] or [database], whatever link it was chosen by. Call it before
 * writing, which the picker's own question about overwriting isn't enough of a warning for. Blocks, so
 * it runs on a worker.
 */
internal fun Context.checkOverwrite(
    uri: Uri,
    kinds: Set<KeePassFile> = emptySet(),
    keyFile: Uri? = null,
    database: Uri? = null,
) {
    val head = documentHead(uri)
    // A new document, which is what the picker usually returns.
    if (head != null && head.isEmpty()) return
    val kind = head?.let(::keePassFile)?.takeIf { it in kinds }
    head?.fill(0)
    val hash by lazy { documentHash(uri) }
    // Two providers can list one file, each under a link of its own, so the content is compared too.
    fun isSame(other: Uri?) = other != null && (other == uri || hash?.let { it.contentEquals(documentHash(other)) } == true)
    if (kind == KeePassFile.KEY_FILE || isSame(keyFile)) throw OverwriteException(R.string.overwrite_key_file_error)
    if (kind == KeePassFile.DATABASE || isSame(database)) throw OverwriteException(R.string.overwrite_database_error)
}

/** The first [MAX_KEY_FILE_FORMAT_BYTES] of the document at [uri], or all of a shorter one, or null if it can't be read now. */
private fun Context.documentHead(uri: Uri): ByteArray? {
    val buffer = ByteArray(MAX_KEY_FILE_FORMAT_BYTES)
    return try {
        (contentResolver.openInputStream(uri) ?: throw FileNotFoundException()).use { source ->
            var size = 0
            while (size < buffer.size) {
                val count = source.read(buffer, size, buffer.size - size)
                if (count < 0) break
                size += count
            }
            buffer.copyOf(size)
        }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } finally {
        buffer.fill(0)
    }
}

/**
 * Writes [bytes] to the document at [uri] that the picker returned for a new file, and reads them
 * back. It's usually new and empty, but it can also be a file the user chose to overwrite. If this
 * fails, a new document is deleted and an overwritten file gets its old content back, where the
 * provider allows it. Blocks, so it runs on a worker.
 */
internal fun Context.writePickedDocument(uri: Uri, bytes: ByteArray) {
    // Null when it can't be read or is too large to hold, so it can't be put back, but isn't deleted either.
    val original = try {
        readDocument(uri)
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }
    var touched = false
    try {
        writeDocumentChecked(uri, bytes) { touched = true }
    } catch (error: Throwable) {
        if (original != null && original.isEmpty()) {
            deleteDocument(uri)
        } else if (original != null && touched) {
            try {
                writeDocumentChecked(uri, original)
            } catch (restoring: Exception) {
                error.addSuppressed(restoring)
            }
        }
        throw error
    }
}

/**
 * Deletes the document at [uri] that the picker returned for a new file, once it turns out not to be
 * needed, if it's empty as a new one is. A file the user chose to overwrite stays as it is. Blocks,
 * so it runs on a worker.
 */
internal fun Context.discardPickedDocument(uri: Uri) {
    val empty = try {
        contentResolver.openInputStream(uri)?.use { it.read() == -1 } ?: false
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }
    if (empty) deleteDocument(uri)
}

/** Deletes [uri], if its provider lets it. */
private fun Context.deleteDocument(uri: Uri) {
    // Each failure means the document is already gone or the provider can't delete it, and
    // either way nothing more can be done.
    try {
        DocumentsContract.deleteDocument(contentResolver, uri)
    } catch (_: IOException) {
    } catch (_: SecurityException) {
    } catch (_: IllegalArgumentException) {
    } catch (_: UnsupportedOperationException) {
    }
}

/** Where [SaveBackups] keeps its copies: app-private storage that Android never backs up. */
internal fun Context.saveBackups(): SaveBackups = SaveBackups(java.io.File(noBackupFilesDir, "save-backups"))
