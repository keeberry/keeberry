package app.keeberry.autofill

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutofillTargetTest {
    private fun web(domain: String, vararg fields: Pair<String, String>) = AutofillTarget.Web(domain).matches(fields.toList())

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
    }

    @Test
    fun matchesLocalNamesOnlyExactly() {
        assertTrue(web("localhost", "URL" to "http://localhost:8765/login.html"))
        assertTrue(web("localhost", AutofillTarget.Web("localhost").link(emptyList())))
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
        val target = AutofillTarget.Web("www.example.com")
        assertEquals("URL" to "https://example.com", target.link(listOf("Title" to "Mail", "URL" to "")))
        assertEquals("URL" to "https://example.com", target.link(listOf("Title" to "Mail")))
    }

    @Test
    fun linksASiteThroughTheNextFreeAddressField() {
        val target = AutofillTarget.Web("example.com")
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
