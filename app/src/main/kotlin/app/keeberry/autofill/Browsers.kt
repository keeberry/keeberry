package app.keeberry.autofill

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import app.keeberry.kdbx.hexString
import java.security.MessageDigest

/**
 * The browsers whose forms KeeBerry fills by the website they show. Any other app can name a website
 * for its forms too, or show a real site in a web view whose fields it reads, so a website is believed
 * only from these; every other app is matched by its own package.
 *
 * A browser's package name alone proves nothing: any app can be installed under a name that isn't
 * taken on the device, as most of these aren't. So a browser is believed only when the app under its
 * name is signed with one of the browser's own keys, as [SIGNING_KEYS] pins them, or came with the
 * system, whose apps' names no other app can take. Anything else, such as a browser KeeBerry can't
 * see or one signed with another key, is matched as an app, by its package.
 *
 * It holds every browser in `res/xml/autofill_service.xml`, which fill in compatibility mode, and the
 * browsers that pass their pages' forms to autofill services themselves. The manifest's queries name
 * each of them, so KeeBerry can see how they're signed.
 */
internal object Browsers {
    /** Whether [packageName] is one of the browsers' names, whichever app has it. */
    fun contains(packageName: String): Boolean = packageName in PACKAGES

    /**
     * Whether the app installed as [packageName] is really one of the browsers, as Android tells.
     * An app that isn't installed, that KeeBerry can't see, or that Android can't tell about isn't.
     */
    fun trusts(context: Context, packageName: String): Boolean =
        contains(packageName) && trusts(packageName, installed(context, packageName))

    /**
     * Whether [app], installed as [packageName], is really that browser: it came with the system, or
     * it's signed with the browser's own keys. An app with several signers needs every one of them
     * pinned. An app with one signer may match by any key in its history, so a browser that moved to
     * a new key, proving the move with its old one, still matches. A null [app] isn't trusted.
     */
    fun trusts(packageName: String, app: InstalledApp?): Boolean {
        if (!contains(packageName) || app == null) return false
        if (app.system) return true
        val keys = SIGNING_KEYS[packageName] ?: return false
        if (app.certificates.isEmpty()) return false
        return if (app.multipleSigners) app.certificates.all { it in keys } else app.certificates.any { it in keys }
    }

    /** The SHA-256 fingerprint of a [certificate], as [SIGNING_KEYS] and Android's tools write it, such as "F0:FD:…:83". */
    fun fingerprint(certificate: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(certificate).hexString().uppercase().chunked(2).joinToString(":")

    /** How the app installed as [packageName] is signed, or null if KeeBerry can't tell. */
    private fun installed(context: Context, packageName: String): InstalledApp? = try {
        val manager = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            manager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
        } else {
            @Suppress("DEPRECATION")
            manager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        }
        info.signingInfo?.let { signing ->
            val multipleSigners = signing.hasMultipleSigners()
            val certificates = if (multipleSigners) signing.apkContentsSigners else signing.signingCertificateHistory
            InstalledApp(
                // An update to a system app, as from the Play Store, keeps the flag.
                system = ((info.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM) != 0,
                multipleSigners = multipleSigners,
                certificates = certificates.orEmpty().map { fingerprint(it.toByteArray()) },
            )
        }
    } catch (_: Exception) {
        null
    }

    internal val PACKAGES = setOf(
        // Chromium browsers, which compatibility mode covers.
        "com.android.chrome",
        "com.chrome.beta",
        "com.chrome.dev",
        "com.chrome.canary",
        "org.chromium.chrome",
        "com.google.android.apps.chrome",
        "com.sec.android.app.sbrowser",
        "com.sec.android.app.sbrowser.beta",
        "com.microsoft.emmx",
        "com.microsoft.emmx.beta",
        "com.opera.browser",
        "com.opera.browser.beta",
        "com.opera.mini.native",
        "com.opera.gx",
        "com.brave.browser",
        "com.brave.browser_beta",
        "com.brave.browser_nightly",
        "com.vivaldi.browser",
        "com.kiwibrowser.browser",
        "com.yandex.browser",
        "com.ecosia.android",
        "com.naver.whale",
        "org.bromite.bromite",
        "org.cromite.cromite",
        "app.vanadium.browser",
        "com.android.browser",
        "com.google.android.captiveportallogin",
        // Firefox and the browsers built on it, and others that support autofill services natively.
        "org.mozilla.firefox",
        "org.mozilla.firefox_beta",
        "org.mozilla.fenix",
        "org.mozilla.focus",
        "org.mozilla.klar",
        "org.mozilla.fennec_fdroid",
        "io.github.forkmaintainers.iceraven",
        "us.spotco.fennec_dos",
        "org.torproject.torbrowser",
        "org.torproject.torbrowser_alpha",
        "com.duckduckgo.mobile.android",
    )

    /**
     * Each browser's signing keys, by the SHA-256 fingerprints of their certificates, from Google's
     * list of the browsers Android's Credential Manager lets name a website,
     * https://www.gstatic.com/gpm-passkeys-privileged-apps/apps.json. Cromite, Fennec F-Droid and
     * Iceraven, which it leaves out, come from the community list that Bitwarden, KeePassDX and
     * Keepass2Android each ship, alike, such as
     * https://github.com/bitwarden/android/blob/main/app/src/main/assets/fido2_privileged_community.json.
     *
     * Only release keys are taken. The debug keys Google lists include AOSP's platform test key,
     * whose private key anyone can download from Android's source. A browser neither list has, such
     * as Tor Browser or Opera GX, is believed only when it came with the system.
     */
    internal val SIGNING_KEYS: Map<String, Set<String>> = mapOf(
        "com.android.chrome" to setOf("F0:FD:6C:5B:41:0F:25:CB:25:C3:B5:33:46:C8:97:2F:AE:30:F8:EE:74:11:DF:91:04:80:AD:6B:2D:60:DB:83"),
        "com.chrome.beta" to setOf(
            "DA:63:3D:34:B6:9E:63:AE:21:03:B4:9D:53:CE:05:2F:C5:F7:F3:C5:3A:AB:94:FD:C2:A2:08:BD:FD:14:24:9C",
            "3D:7A:12:23:01:9A:A3:9D:9E:A0:E3:43:6A:B7:C0:89:6B:FB:4F:B6:79:F4:DE:5F:E7:C2:3F:32:6C:8F:99:4A",
        ),
        "com.chrome.dev" to setOf(
            "90:44:EE:5F:EE:4B:BC:5E:21:DD:44:66:54:31:C4:EB:1F:1F:71:A3:27:16:A0:BC:92:7B:CB:B3:92:33:CA:BF",
            "3D:7A:12:23:01:9A:A3:9D:9E:A0:E3:43:6A:B7:C0:89:6B:FB:4F:B6:79:F4:DE:5F:E7:C2:3F:32:6C:8F:99:4A",
        ),
        "com.chrome.canary" to setOf("20:19:DF:A1:FB:23:EF:BF:70:C5:BC:D1:44:3C:5B:EA:B0:4F:3F:2F:F4:36:6E:9A:C1:E3:45:76:39:A2:4C:FC"),
        "org.chromium.chrome" to setOf("C6:AD:B8:B8:3C:6D:4C:17:D2:92:AF:DE:56:FD:48:8A:51:D3:16:FF:8F:2C:11:C5:41:02:23:BF:F8:A7:DB:B3"),
        "com.sec.android.app.sbrowser" to setOf("34:DF:0E:7A:9F:1C:F1:89:2E:45:C0:56:B4:97:3C:D8:1C:CF:14:8A:40:50:D1:1A:EA:4A:C5:A6:5F:90:0A:42"),
        "com.sec.android.app.sbrowser.beta" to setOf("34:DF:0E:7A:9F:1C:F1:89:2E:45:C0:56:B4:97:3C:D8:1C:CF:14:8A:40:50:D1:1A:EA:4A:C5:A6:5F:90:0A:42"),
        "com.microsoft.emmx" to setOf("01:E1:99:97:10:A8:2C:27:49:B4:D5:0C:44:5D:C8:5D:67:0B:61:36:08:9D:0A:76:6A:73:82:7C:82:A1:EA:C9"),
        "com.microsoft.emmx.beta" to setOf("01:E1:99:97:10:A8:2C:27:49:B4:D5:0C:44:5D:C8:5D:67:0B:61:36:08:9D:0A:76:6A:73:82:7C:82:A1:EA:C9"),
        "com.opera.browser" to setOf("5D:6A:FB:F8:7F:65:2A:F0:46:47:AD:A0:DF:63:4C:F2:23:70:90:0B:16:4B:09:D5:0B:D2:3A:A2:CB:52:85:B8"),
        "com.opera.browser.beta" to setOf("5D:6A:FB:F8:7F:65:2A:F0:46:47:AD:A0:DF:63:4C:F2:23:70:90:0B:16:4B:09:D5:0B:D2:3A:A2:CB:52:85:B8"),
        "com.opera.mini.native" to setOf("57:AC:BC:52:5F:1B:2E:BD:19:19:6C:D6:F0:14:39:7C:C9:10:FD:18:84:1E:0A:E8:50:FE:BC:3E:1E:59:3F:F2"),
        "com.brave.browser" to setOf("9C:2D:B7:05:13:51:5F:DB:FB:BC:58:5B:3E:DF:3D:71:23:D4:DC:67:C9:4F:FD:30:63:61:C1:D7:9B:BF:18:AC"),
        "com.brave.browser_beta" to setOf("9C:2D:B7:05:13:51:5F:DB:FB:BC:58:5B:3E:DF:3D:71:23:D4:DC:67:C9:4F:FD:30:63:61:C1:D7:9B:BF:18:AC"),
        "com.brave.browser_nightly" to setOf("9C:2D:B7:05:13:51:5F:DB:FB:BC:58:5B:3E:DF:3D:71:23:D4:DC:67:C9:4F:FD:30:63:61:C1:D7:9B:BF:18:AC"),
        "com.vivaldi.browser" to setOf("E8:A7:85:44:65:5B:A8:C0:98:17:F7:32:76:8F:56:89:B1:66:2E:C4:B2:BC:5A:0B:C0:EC:13:8D:33:CA:3D:1E"),
        "com.yandex.browser" to setOf("AC:A4:05:DE:D8:B2:5C:B2:E8:C6:DA:69:42:5D:2B:43:07:D0:87:C1:27:6F:C0:6A:D5:94:27:31:CC:C5:1D:BA"),
        "com.naver.whale" to setOf("0B:8B:85:23:BB:4A:EF:FA:34:6E:4B:DD:4F:BF:7D:19:34:50:56:9A:A1:4A:AA:D4:AD:FD:94:A3:F7:B2:27:BB"),
        "org.cromite.cromite" to setOf("63:3F:A4:1D:82:11:D6:D0:91:6A:81:9B:89:66:8C:6D:E9:2E:64:23:2D:A6:7F:9D:16:FD:81:C3:B7:E9:23:FF"),
        "app.vanadium.browser" to setOf("C6:AD:B8:B8:3C:6D:4C:17:D2:92:AF:DE:56:FD:48:8A:51:D3:16:FF:8F:2C:11:C5:41:02:23:BF:F8:A7:DB:B3"),
        "com.android.browser" to setOf("C9:00:9D:01:EB:F9:F5:D0:30:2B:C7:1B:2F:E9:AA:9A:47:A4:32:BB:A1:73:08:A3:11:1B:75:D7:B2:14:90:25"),
        "org.mozilla.firefox" to setOf("A7:8B:62:A5:16:5B:44:94:B2:FE:AD:9E:76:A2:80:D2:2D:93:7F:EE:62:51:AE:CE:59:94:46:B2:EA:31:9B:04"),
        "org.mozilla.firefox_beta" to setOf("A7:8B:62:A5:16:5B:44:94:B2:FE:AD:9E:76:A2:80:D2:2D:93:7F:EE:62:51:AE:CE:59:94:46:B2:EA:31:9B:04"),
        "org.mozilla.fenix" to setOf("50:04:77:90:88:E7:F9:88:D5:BC:5C:C5:F8:79:8F:EB:F4:F8:CD:08:4A:1B:2A:46:EF:D4:C8:EE:4A:EA:F2:11"),
        "org.mozilla.focus" to setOf("62:03:A4:73:BE:36:D6:4E:E3:7F:87:FA:50:0E:DB:C7:9E:AB:93:06:10:AB:9B:9F:A4:CA:7D:5C:1F:1B:4F:FC"),
        "org.mozilla.klar" to setOf("62:03:A4:73:BE:36:D6:4E:E3:7F:87:FA:50:0E:DB:C7:9E:AB:93:06:10:AB:9B:9F:A4:CA:7D:5C:1F:1B:4F:FC"),
        "org.mozilla.fennec_fdroid" to setOf("06:66:53:58:EF:D8:BA:05:BE:23:6A:47:A1:2C:B0:95:8D:7D:75:DD:93:9D:77:C2:B3:1F:53:98:53:7E:BD:C5"),
        "io.github.forkmaintainers.iceraven" to setOf("9C:0D:22:37:9F:48:7B:70:A4:F9:F8:BE:C0:17:3C:F9:1A:16:44:F0:8F:93:38:5B:5B:78:2C:E3:76:60:BA:81"),
        "com.duckduckgo.mobile.android" to setOf("BB:7B:B3:1C:57:3C:46:A1:DA:7F:C5:C5:28:A6:AC:F4:32:10:84:56:FE:EC:50:81:0C:7F:33:69:4E:B3:D2:D4"),
    )
}

/**
 * How an installed app is signed, as Android tells. It holds plain values rather than the framework's
 * types, so tests can describe an app without a device.
 */
internal class InstalledApp(
    /** Whether the app came with the system, or is an update to one that did. */
    val system: Boolean,
    /** Whether the app is signed by several signers at once. */
    val multipleSigners: Boolean,
    /**
     * The SHA-256 fingerprints of the app's certificates: with [multipleSigners], each signer's;
     * otherwise its signer's, after the ones of the keys it moved from, oldest first.
     */
    val certificates: List<String>,
)
