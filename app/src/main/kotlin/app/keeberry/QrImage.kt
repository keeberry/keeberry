package app.keeberry

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.ReaderException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.io.IOException

/**
 * Reads the QR code in an image, such as a screenshot of a site's two-factor setup page. Nothing
 * leaves the device and no camera is used: the image comes from the photo picker.
 */
internal object QrImage {
    /** The longest side an image is decoded at, which keeps memory in check and is plenty for a QR code. */
    private const val MAX_SIDE = 2048

    /** The QR code's text, or null if the image can't be read or holds none. Runs off the main thread. */
    fun read(context: Context, uri: Uri): String? {
        val resolver = context.contentResolver
        return try {
            // Measuring only fills in the size: decodeStream itself returns null.
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            (resolver.openInputStream(uri) ?: return null).use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_SIDE) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            val bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val source = RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
            bitmap.recycle()
            val hints = mapOf(
                DecodeHintType.TRY_HARDER to true,
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
            )
            // A dark-mode page shows the code light on dark, which only the inverted image reads.
            listOf(source, source.invert()).firstNotNullOfOrNull { candidate ->
                try {
                    QRCodeReader().decode(BinaryBitmap(HybridBinarizer(candidate)), hints).text
                } catch (_: ReaderException) {
                    null
                }
            }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }
}
