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
 * was granted to can read, and its content is wiped when the database it came from locks.
 */
class AttachmentProvider : ContentProvider() {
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

            override fun onRead(offset: Long, size: Int, data: ByteArray): Int =
                shared.read(offset, size, data) ?: throw ErrnoException("onRead", OsConstants.EIO)

            override fun onRelease() = Unit
        }, reads)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int =
        throw UnsupportedOperationException()

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = throw UnsupportedOperationException()

    private fun find(uri: Uri): SharedAttachments.Shared? = uri.pathSegments.firstOrNull()?.let(shared::find)

    companion object {
        private val shared = SharedAttachments()

        /**
         * Shares [content], which the provider now owns and wipes once [owner] clears it, as the file
         * [name]. The URI ends in the name, which some apps go by to tell what a file is.
         */
        internal fun share(context: Context, owner: SharedAttachments.Owner, name: String, content: ByteArray): Uri {
            val token = shared.add(owner, name, typeOf(name), content)
            return Uri.Builder().scheme("content").authority("${context.packageName}.attachments")
                .appendPath(token).appendPath(name).build()
        }

        /** Stops serving the attachments [owner] shared and wipes their content. Others' stay. */
        internal fun clear(owner: SharedAttachments.Owner) = shared.clear(owner)

        /** The media type the file [name] goes by, as Android knows it from the extension. */
        internal fun typeOf(name: String): String =
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                ?: "application/octet-stream"
    }
}

/**
 * The attachments being served, each under the random token in its URI and with the owner that shared
 * it. Owners share and clear on the main thread while reads look attachments up on other threads.
 */
internal class SharedAttachments {
    /**
     * Whoever shares attachments, such as a database's view model, which clears its own when it locks.
     * It's an empty token, so holding it keeps nothing else in memory.
     */
    class Owner

    class Shared(val owner: Owner, val name: String, val type: String, val content: ByteArray) {
        // Set as the content is wiped, so a viewer still reading gets an error, not zeroed bytes.
        @Volatile var gone = false
            private set

        /** Copies up to [size] bytes from [offset] into [data], and says how many, or null once wiped. */
        fun read(offset: Long, size: Int, data: ByteArray): Int? = synchronized(this) {
            if (gone) return null
            if (offset >= content.size) return 0
            val count = minOf(size.toLong(), content.size - offset).toInt()
            content.copyInto(data, 0, offset.toInt(), offset.toInt() + count)
            count
        }

        // Under the same lock as a read, so none sees the content half wiped.
        fun wipe() = synchronized(this) {
            gone = true
            content.fill(0)
        }
    }

    private val shared = ConcurrentHashMap<String, Shared>()
    private val random = SecureRandom()

    /** Shares [content] for [owner], and returns the random token it's found by. */
    fun add(owner: Owner, name: String, type: String, content: ByteArray): String {
        val token = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        shared[token] = Shared(owner, name, type, content)
        return token
    }

    /** The attachment shared under [token], unless it's been wiped. */
    fun find(token: String): Shared? = shared[token]?.takeUnless { it.gone }

    /** Stops serving the attachments [owner] shared and wipes their content. */
    fun clear(owner: Owner) {
        for ((token, attachment) in shared) {
            if (attachment.owner === owner && shared.remove(token, attachment)) attachment.wipe()
        }
    }
}
