package app.keeberry

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QrImageTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val link = "otpauth://totp/Example:alice?secret=JBSWY3DPEHPK3PXP&issuer=Example"

    @Test
    fun readsAQrCodeFromAScreenshot() {
        assertEquals(link, QrImage.read(context, image("qr.png", dark = false)))
    }

    @Test
    fun readsALightOnDarkQrCode() {
        assertEquals(link, QrImage.read(context, image("qr-dark.png", dark = true)))
    }

    @Test
    fun findsNothingInAnImageWithoutOne() {
        val blank = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        assertNull(QrImage.read(context, save("blank.png", blank)))
    }

    /** A screenshot-sized image with the QR code in the middle of it, as a site shows one. */
    private fun image(name: String, dark: Boolean): android.net.Uri {
        val matrix = QRCodeWriter().encode(link, BarcodeFormat.QR_CODE, 600, 600)
        val (ink, paper) = if (dark) Color.WHITE to Color.BLACK else Color.BLACK to Color.WHITE
        val bitmap = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888).apply { eraseColor(paper) }
        for (x in 0 until matrix.width) for (y in 0 until matrix.height) {
            bitmap.setPixel(240 + x, 900 + y, if (matrix[x, y]) ink else paper)
        }
        return save(name, bitmap)
    }

    private fun save(name: String, bitmap: Bitmap): android.net.Uri {
        val file = File(context.cacheDir, "fixtures/$name")
        file.parentFile?.mkdirs()
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return FileProvider.getUriForFile(context, "app.keeberry.fixtures", file)
    }
}
