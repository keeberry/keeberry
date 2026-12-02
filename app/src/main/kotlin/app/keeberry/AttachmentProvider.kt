package app.keeberry

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import android.webkit.MimeTypeMap
import java.io.FileNotFoundException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Hands an attachment the user opens to the app they open it in, straight from memory, so it's never
 * written to storage. Each attachment gets a URI of its own with a random name, which only the app it
 * was granted to can read, and its content is wiped when the database locks.
 */
class AttachmentProvider : ContentProvider() {
    private class Shared(val name: String, val type: String, val content: ByteArray) {
        @Volatile var gone = false
    }

    // Reads arrive here, off the main thread, as the other app asks for them.
    private val reads: Handler by lazy { Handler(HandlerThread("attachments").apply { start() }.looper) }

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String? = find(uri)?.type

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor? {
        val shared = find(uri) ?: return null
        val columns = (projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
            .filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }
        return MatrixCursor(columns.toTypedArray(), 1).apply {
            addRow(columns.map { if (it == OpenableColumns.DISPLAY_NAME) shared.name else shared.content.size.toLong() })
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Attachments are read-only")
        val shared = find(uri) ?: throw FileNotFoundException()
        val storage = checkNotNull(context).getSystemService(StorageManager::class.java)
        // A seekable descriptor, which viewers such as PDF readers need, served from memory.
        return storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, object : ProxyFileDescriptorCallback() {
            override fun onGetSize(): Long = shared.content.size.toLong()

            override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
                if (shared.gone) throw ErrnoException("onRead", OsConstants.EIO)
                val content = shared.content
                if (offset >= content.size) return 0
                val count = minOf(size.toLong(), content.size - offset).toInt()
                content.copyInto(data, 0, offset.toInt(), offset.toInt() + count)
                return count
            }

            override fun onRelease() = Unit
        }, reads)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int =
        throw UnsupportedOperationException()

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = throw UnsupportedOperationException()

    private fun find(uri: Uri): Shared? = uri.pathSegments.firstOrNull()?.let(shared::get)?.takeUnless { it.gone }

    companion object {
        private val shared = ConcurrentHashMap<String, Shared>()
        private val random = SecureRandom()

        /**
         * Shares [content], which the provider now owns and wipes, as the file [name]. The URI ends in
         * the name, which some apps go by to tell what a file is.
         */
        internal fun share(context: Context, name: String, content: ByteArray): Uri {
            val token = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }
            shared[token] = Shared(name, typeOf(name), content)
            return Uri.Builder().scheme("content").authority("${context.packageName}.attachments")
                .appendPath(token).appendPath(name).build()
        }

        /** Stops serving every shared attachment and wipes its content. */
        internal fun clear() {
            for (key in shared.keys.toList()) {
                shared.remove(key)?.let {
                    it.gone = true
                    it.content.fill(0)
                }
            }
        }

        /** The media type the file [name] goes by, as Android knows it from the extension. */
        internal fun typeOf(name: String): String =
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                ?: "application/octet-stream"
    }
}
