package app.keeberry.autofill

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutofillTargetTest {
    private fun AutofillTarget.matches(fields: List<Pair<String, String>>) = matches(fields, lazyOf(bundledSuffixes))

    private fun web(domain: String, vararg fields: Pair<String, String>) = AutofillTarget.Web(domain, secure = true).matches(fields.toList())

    private fun http(domain: String, vararg fields: Pair<String, String>) = AutofillTarget.Web(domain, secure = false).matches(fields.toList())

    private fun app(packageName: String, vararg fields: Pair<String, String>) = AutofillTarget.App(packageName).matches(fields.toList())

    @Test
    fun readsTheHostOfAnAddress() {
        assertEquals("example.com", AutofillTarget.hostOf("https://www.Example.com/login?next=/"))
        assertEquals("example.com", AutofillTarget.hostOf("example.com/login"))
        assertEquals("example.com", AutofillTarget.hostOf("http://user:secret@example.com:8080/"))
        assertEquals("example.com", AutofillTarget.hostOf("  https://example.com.  "))
        assertNull(AutofillTarget.hostOf("androidapp://com.example.app"))
        assertNull(AutofillTarget.hostOf(""))
        assertNull(AutofillTarget.hostOf("not an address"))
        assertEquals("localhost", AutofillTarget.hostOf("http://localhost:8080"))
        assertEquals("nas", AutofillTarget.hostOf("nas"))
        assertEquals("example.com", AutofillTarget.hostOf("HTTPS://Example.com"))
        assertEquals("example.com", AutofillTarget.hostOf("//example.com/login"))
    }

    @Test
    fun readsAHostWithAPortButNoScheme() {
        assertEquals("example.com", AutofillTarget.hostOf("example.com:8443/login"))
        assertEquals("nas", AutofillTarget.hostOf("nas:5000"))
        assertEquals("localhost", AutofillTarget.hostOf("localhost:8080?next=/"))
    }

    @Test
    fun anAddressOfAnotherKindNamesNoWebsite() {
        // Each names a host, but not as a website: an email address, a command, another service.
        assertNull(AutofillTarget.hostOf("mailto:alice@example.com"))
        assertNull(AutofillTarget.hostOf("cmd://putty.exe -ssh admin@example.com"))
        assertNull(AutofillTarget.hostOf("ssh://admin@example.com"))
        assertNull(AutofillTarget.hostOf("ftp://example.com"))
        assertNull(AutofillTarget.hostOf("tel:+15551234567"))
        assertFalse(web("example.com", "URL" to "mailto:alice@example.com"))
        assertFalse(web("example.com", "URL" to "cmd://putty.exe -ssh admin@example.com"))
    }

    @Test
    fun matchesLocalNamesOnlyExactly() {
        assertTrue(web("localhost", "URL" to "http://localhost:8765/login.html"))
        assertTrue(web("localhost", AutofillTarget.Web("localhost", secure = true).link(emptyList())))
        // A name without a dot doesn't match the sites under it, as "com" would.
        assertFalse(web("example.com", "URL" to "com"))
    }

    @Test
    fun matchesTheDomainAndItsSubdomains() {
        assertTrue(web("example.com", "URL" to "https://example.com"))
        assertTrue(web("www.example.com", "URL" to "https://example.com/"))
        assertTrue(web("login.example.com", "URL" to "example.com"))
        assertFalse(web("example.com", "URL" to "https://login.example.com"))
        // Another site whose name ends the same way.
        assertFalse(web("notexample.com", "URL" to "https://example.com"))
        assertFalse(web("example.com.evil.net", "URL" to "https://example.com"))
    }

    @Test
    fun anAddressForASuffixAnyoneCanUseMatchesOnlyItself() {
        // Anyone can have a site under these, so an entry for the suffix isn't for theirs. The "www."
        // that addresses often start with is left out, so these are what a saved "www.github.io" holds.
        assertFalse(web("bank.co.uk", "URL" to "co.uk"))
        assertFalse(web("evil.github.io", "URL" to "https://www.github.io"))
        assertFalse(web("attacker.blogspot.com", "URL" to "https://www.blogspot.com/"))
        assertTrue(web("github.io", "URL" to "https://www.github.io"))
        assertTrue(web("login.example.co.uk", "URL" to "https://example.co.uk"))
        assertTrue(web("login.alice.github.io", "URL" to "https://alice.github.io"))
    }

    @Test
    fun anAddressMatchesNoSiteSomeoneElseRegisteredUnderIt() {
        // s3.amazonaws.com is a suffix, so a bucket there is whoever made it's, not Amazon's.
        assertFalse(web("bucket.s3.amazonaws.com", "URL" to "https://amazonaws.com"))
        assertTrue(web("bucket.s3.amazonaws.com", "URL" to "https://bucket.s3.amazonaws.com"))
    }

    @Test
    fun anIpAddressMatchesOnlyItself() {
        assertTrue(web("192.168.1.10", "URL" to "http://192.168.1.10/admin"))
        assertFalse(web("192.168.1.10", "URL" to "168.1.10"))
    }

    @Test
    fun aPageOverHttpMatchesOnlyAddressesForHttp() {
        // Anyone on the network could have written the page, so an entry for the real site isn't for it.
        assertFalse(http("example.com", "URL" to "https://example.com"))
        assertFalse(http("example.com", "URL" to "example.com"))
        assertFalse(http("nas", "URL" to "nas"))
        assertTrue(http("example.com", "URL" to "http://example.com/login"))
        assertTrue(http("example.com", "KP2A_URL" to " HTTP://example.com "))
        assertTrue(http("login.example.com", "URL" to "http://example.com"))
        assertTrue(http("example.com", "URL" to "https://example.com", "KP2A_URL_1" to "http://example.com"))
        assertFalse(http("example.com", "URL" to "http://other.org"))
    }

    @Test
    fun aSecurePageMatchesAddressesForHttpToo() {
        assertTrue(web("example.com", "URL" to "http://example.com"))
        assertTrue(web("192.168.1.1", "URL" to "http://192.168.1.1/admin"))
    }

    @Test
    fun aPageOverHttpIsLabelledSo() {
        assertEquals("example.com", AutofillTarget.Web("www.example.com", secure = true).label)
        assertEquals("http://example.com", AutofillTarget.Web("www.example.com", secure = false).label)
    }

    @Test
    fun anAppIsLabelledByItsPackage() {
        assertEquals("com.example.app", AutofillTarget.App("com.example.app").label)
    }

    @Test
    fun readsTheAddressesOtherKeePassAppsAdd() {
        assertTrue(web("example.com", "URL" to "https://other.org", "KP2A_URL" to "https://example.com"))
        assertTrue(web("example.com", "KP2A_URL_2" to "example.com"))
        assertTrue(web("example.com", "URL_1" to "https://example.com"))
        // Only address fields count, not notes or custom fields that mention the site.
        assertFalse(web("example.com", "Notes" to "https://example.com", "Website" to "https://example.com"))
    }

    @Test
    fun matchesAppsByTheirPackage() {
        assertTrue(app("com.example.app", "AndroidApp" to "com.example.app"))
        assertTrue(app("com.example.app", "AndroidApp_2" to " com.example.app "))
        assertTrue(app("com.example.app", "URL" to "androidapp://com.example.app"))
        assertTrue(app("com.example.app", "KP2A_URL_1" to "androidapp://com.example.app"))
        assertFalse(app("com.example.app", "AndroidApp" to "com.example.app.evil"))
        assertFalse(app("com.example.app", "URL" to "https://example.com"))
        assertFalse(app("com.example.app", "Notes" to "com.example.app"))
    }

    @Test
    fun linksASiteThroughTheUrlWhenItsBlank() {
        val target = AutofillTarget.Web("www.example.com", secure = true)
        assertEquals("URL" to "https://example.com", target.link(listOf("Title" to "Mail", "URL" to "")))
        assertEquals("URL" to "https://example.com", target.link(listOf("Title" to "Mail")))
    }

    @Test
    fun linksAPageOverHttpByItsOwnScheme() {
        val target = AutofillTarget.Web("example.com", secure = false)
        assertEquals("URL" to "http://example.com", target.link(listOf("URL" to "")))
        // The entry's https address doesn't match the page, but the one added for it does from then on.
        val fields = listOf("URL" to "https://example.com")
        assertEquals("KP2A_URL" to "http://example.com", target.link(fields))
        assertTrue(target.matches(fields + target.link(fields)))
    }

    @Test
    fun linksASiteThroughTheNextFreeAddressField() {
        val target = AutofillTarget.Web("example.com", secure = true)
        assertEquals("KP2A_URL" to "https://example.com", target.link(listOf("URL" to "https://other.org")))
        assertEquals(
            "KP2A_URL_2" to "https://example.com",
            target.link(listOf("URL" to "https://other.org", "KP2A_URL" to "a.org", "KP2A_URL_1" to "b.org")),
        )
    }

    @Test
    fun linksAnAppThroughTheNextFreeAppField() {
        val target = AutofillTarget.App("com.example.app")
        assertEquals("AndroidApp" to "com.example.app", target.link(listOf("URL" to "")))
        assertEquals("AndroidApp_1" to "com.example.app", target.link(listOf("AndroidApp" to "com.other")))
        // A linked entry matches from then on.
        val linked = listOf("AndroidApp" to "com.other", target.link(listOf("AndroidApp" to "com.other")))
        assertTrue(target.matches(linked))
    }
}
