package app.keeberry

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast

/**
 * Opens otpauth:// links, as a QR scanner or a site hands them over. The one-time password waits
 * in memory while the user opens a database and picks the entry for it, as [PendingOtp] describes.
 * This screen shows nothing: it brings KeeBerry's own screens forward, an open database included.
 */
class OtpLinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val link = intent?.dataString
        val config = link?.let { runCatching { Otp.parseUri(it) }.getOrNull() }
        if (config == null) {
            Toast.makeText(this, R.string.otp_link_invalid, Toast.LENGTH_LONG).show()
        } else {
            PendingOtp.offer(config)
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        finish()
    }
}
