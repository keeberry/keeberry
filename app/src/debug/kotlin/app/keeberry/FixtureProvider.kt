package app.keeberry

import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileNotFoundException

/**
 * Debug builds only: the FileProvider that serves test files as content:// documents, which writes
 * and deletes them the way Android's document providers do, and can act up like some of them.
 */
internal class FixtureProvider : FileProvider() {
    // DocumentsContract.deleteDocument asks for this, which a plain FileProvider ignores.
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method == "android:deleteDocument") {
            @Suppress("DEPRECATION")
            extras?.getParcelable<Uri>("uri")?.let { delete(it, null, null) }
            return null
        }
        return super.call(method, arg, extras)
    }

    override fun openFile(uri: Uri, mode: String, signal: CancellationSignal?): ParcelFileDescriptor? = openFile(uri, mode)

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (!mode.contains('w')) return super.openFile(uri, mode)
        val file = File(checkNotNull(context).cacheDir, "fixtures/${uri.lastPathSegment}")
        if (failingWrites > 0) {
            failingWrites--
            // The old content is gone, and every write to what's returned then fails.
            file.writeBytes(ByteArray(0))
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        // Plain "w" leaves the rest of a longer file, as Android's own providers do since Android 10.
        if (mode == "w") return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_WRITE_ONLY)
        if (!truncates) throw FileNotFoundException("Unsupported mode: $mode")
        return super.openFile(uri, mode)
    }

    companion object {
        /** How many of the next documents opened for writing fail once their old content is gone. */
        @Volatile var failingWrites = 0

        /** Whether the provider can clear a document as it opens it. If not, it only knows plain "w". */
        @Volatile var truncates = true
    }
}
