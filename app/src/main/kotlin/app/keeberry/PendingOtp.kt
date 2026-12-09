package app.keeberry

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * A one-time password from an otpauth:// link another app opened, such as a QR scanner, waiting to
 * be added to an entry. It lives in memory only, so it's gone if the process ends, and the screens
 * show it until it's used or cancelled. Read and written on the main thread.
 */
internal object PendingOtp {
    var config by mutableStateOf<OtpConfig?>(null)
        private set

    /** What the link names, such as "Example · alice@example.com", for the screens to show. */
    val label: String?
        get() = config?.label

    fun offer(config: OtpConfig) {
        this.config?.clear()
        this.config = config
    }

    /** Hands the waiting one-time password over, to an entry form that now holds it. */
    fun take(): OtpConfig? = config.also { config = null }

    /**
     * Puts back [config], handed over with [take] but not used, to wait for another entry. A link
     * opened since is newer and stays, and [config] is wiped instead.
     */
    fun giveBack(config: OtpConfig) {
        if (this.config == null) this.config = config else config.clear()
    }

    fun cancel() {
        config?.clear()
        config = null
    }
}
