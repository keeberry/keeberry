package app.keeberry.autofill

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowsersTest {
    private val chrome = "com.android.chrome"
    private val chromeKey = Browsers.SIGNING_KEYS.getValue(chrome).single()
    private val otherKey = Browsers.fingerprint("another key".toByteArray())

    private fun app(vararg certificates: String, multipleSigners: Boolean = false, system: Boolean = false) =
        InstalledApp(system, multipleSigners, certificates.toList())

    @Test
    fun aBrowserSignedWithItsOwnKeyIsTrusted() {
        assertTrue(Browsers.trusts(chrome, app(chromeKey)))
    }

    @Test
    fun anAppUnderABrowsersNameWithAnotherKeyIsnt() {
        // Any app can be installed as com.android.chrome where Chrome isn't.
        assertFalse(Browsers.trusts(chrome, app(otherKey)))
        assertFalse(Browsers.trusts(chrome, app()))
        // Nor does another browser's key do, though it's real.
        assertFalse(Browsers.trusts(chrome, app(Browsers.SIGNING_KEYS.getValue("org.mozilla.firefox").single())))
    }

    @Test
    fun everyOneOfSeveralSignersMustBePinned() {
        assertFalse(Browsers.trusts(chrome, app(chromeKey, otherKey, multipleSigners = true)))
        assertFalse(Browsers.trusts(chrome, app(otherKey, chromeKey, multipleSigners = true)))
        val beta = "com.chrome.beta"
        val betaKeys = Browsers.SIGNING_KEYS.getValue(beta).toTypedArray()
        assertEquals(2, betaKeys.size)
        assertTrue(Browsers.trusts(beta, app(*betaKeys, multipleSigners = true)))
        assertFalse(Browsers.trusts(beta, app(*betaKeys, otherKey, multipleSigners = true)))
    }

    @Test
    fun aBrowserThatMovedToANewKeyMatchesByItsHistory() {
        // The history lists the keys it was signed with, oldest first, each move proven by the key before.
        assertTrue(Browsers.trusts(chrome, app(chromeKey, otherKey)))
        assertTrue(Browsers.trusts(chrome, app(otherKey, chromeKey)))
        assertFalse(Browsers.trusts(chrome, app(otherKey, Browsers.fingerprint("a third key".toByteArray()))))
    }

    @Test
    fun aSystemAppIsTrustedWhateverItsKey() {
        // No other app can take the name of one that came with the system.
        assertTrue(Browsers.trusts(chrome, app(otherKey, system = true)))
        // A browser no list pins, such as the captive portal login, is trusted only this way.
        val portal = "com.google.android.captiveportallogin"
        assertTrue(Browsers.trusts(portal, app(otherKey, system = true)))
        assertFalse(Browsers.trusts(portal, app(otherKey)))
    }

    @Test
    fun anUnlistedAppIsNeverTrusted() {
        assertFalse(Browsers.trusts("com.example.phishing", app(chromeKey)))
        assertFalse(Browsers.trusts("com.example.phishing", app(otherKey, system = true)))
    }

    @Test
    fun anAppKeeBerryCantSeeIsntTrusted() {
        assertFalse(Browsers.trusts(chrome, null))
    }

    @Test
    fun aFingerprintIsWrittenAsAndroidsToolsWriteIt() {
        assertEquals(
            "E3:B0:C4:42:98:FC:1C:14:9A:FB:F4:C8:99:6F:B9:24:27:AE:41:E4:64:9B:93:4C:A4:95:99:1B:78:52:B8:55",
            Browsers.fingerprint(ByteArray(0)),
        )
        assertEquals(
            "BA:78:16:BF:8F:01:CF:EA:41:41:40:DE:5D:AE:22:23:B0:03:61:A3:96:17:7A:9C:B4:10:FF:61:F2:00:15:AD",
            Browsers.fingerprint("abc".toByteArray()),
        )
    }

    @Test
    fun everyKeyIsAFingerprintOfAListedBrowser() {
        val fingerprint = Regex("([0-9A-F]{2}:){31}[0-9A-F]{2}")
        for ((name, keys) in Browsers.SIGNING_KEYS) {
            assertTrue("$name isn't one of the browsers", Browsers.contains(name))
            assertTrue("$name has no keys", keys.isNotEmpty())
            for (key in keys) assertTrue("$name has a malformed key $key", fingerprint.matches(key))
        }
    }

    @Test
    fun noKeyIsOneAnyoneCanSignWith() {
        // Test keys whose private halves are published: AOSP's testkey, platform, shared, media and
        // networkstack in build/target/product/security, and Chromium's build/android/chromium-debug.keystore.
        val published = setOf(
            "A4:0D:A8:0A:59:D1:70:CA:A9:50:CF:15:C1:8C:45:4D:47:A3:9B:26:98:9D:8B:64:0E:CD:74:5B:A7:1B:F5:DC",
            "C8:A2:E9:BC:CF:59:7C:2F:B6:DC:66:BE:E2:93:FC:13:F2:FC:47:EC:77:BC:6B:2B:0D:52:C1:1F:51:19:2A:B8",
            "28:BB:FE:4A:7B:97:E7:46:81:DC:55:C2:FB:B6:CC:B8:D6:C7:49:63:73:3F:6A:F6:AE:74:D8:C3:A6:E8:79:FD",
            "46:59:83:F7:79:1F:2A:BE:B4:3E:A2:CB:DC:7F:21:A8:26:0B:72:BC:08:A5:5C:83:9F:C1:A4:3B:C7:41:A8:1E",
            "E1:DB:AD:CE:60:DC:08:0D:15:B5:8A:01:4B:0D:CF:94:00:E2:4D:E2:3F:A0:0B:28:7A:5A:98:2B:FE:BD:A2:EE",
            "32:A2:FC:74:D7:31:10:58:59:E5:A8:5D:F1:6D:95:F1:02:D8:5B:22:09:9B:80:64:C5:D8:91:5C:61:DA:D1:E0",
        )
        for ((name, keys) in Browsers.SIGNING_KEYS) assertTrue("$name is pinned to a published test key", keys.none { it in published })
    }

    @Test
    fun everyCompatibilityModeBrowserIsListed() {
        val xml = File("src/main/res/xml/autofill_service.xml").readText()
        val packages = Regex("""<compatibility-package\s+android:name="([^"]+)"""").findAll(xml).map { it.groupValues[1] }.toList()
        assertTrue(packages.isNotEmpty())
        for (name in packages) assertTrue("$name is missing from Browsers", Browsers.contains(name))
    }

    @Test
    fun keeBerryCanSeeEveryBrowser() {
        // Since Android 11 an app sees only the apps its manifest asks for, and can't read how others are signed.
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val queried = Regex("""<package\s+android:name="([^"]+)"""").findAll(manifest).map { it.groupValues[1] }.toSet()
        for (name in Browsers.PACKAGES) assertTrue("The manifest doesn't query $name", name in queried)
    }
}
