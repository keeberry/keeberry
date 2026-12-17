package app.keeberry

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.FileNotFoundException

/**
 * The KDBX fixtures as content:// documents, the only kind the app opens. Each is copied into the
 * app's cache and served by the FileProvider that debug builds declare.
 */
object Fixtures {
    private const val AUTHORITY = "app.keeberry.fixtures"

    fun bytes(name: String): ByteArray =
        (javaClass.getResourceAsStream("/kdbx/$name") ?: throw FileNotFoundException(name)).use { it.readBytes() }

    fun uri(name: String): Uri {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.cacheDir, "fixtures/$name")
        file.parentFile?.mkdirs()
        file.writeBytes(bytes(name))
        return FileProvider.getUriForFile(context, AUTHORITY, file)
    }
}
