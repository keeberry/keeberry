package app.keeberry.autofill

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoginFormTest {
    private val chrome = "com.android.chrome"

    private fun username(domain: String?, scheme: String? = "https") = FormField(hints = listOf("username"), webDomain = domain, webScheme = scheme)

    private fun password(domain: String?, scheme: String? = "https") = FormField(hints = listOf("password"), webDomain = domain, webScheme = scheme)

    private fun site(form: LoginForm?) = form!!.target as AutofillTarget.Web

    // Chrome is taken for the real app, as Browsers.trusts would find it, and any other app for no browser.
    private fun find(packageName: String, fields: List<FormField>) = LoginForm.find(packageName, fields) { it == chrome }

    @Test
    fun aBrowsersFormBelongsToItsWebsite() {
        val form = find(chrome, listOf(username("www.example.com"), password("www.example.com")))!!
        assertEquals("example.com", (form.target as AutofillTarget.Web).domain)
        assertEquals(0, form.username)
        assertEquals(1, form.password)
    }

    @Test
    fun anotherAppIsNeverTakenForAWebsite() {
        // An app can name any website for its fields, or show the real one in a web view it reads.
        val form = find("com.example.phishing", listOf(username("bank.com"), password("bank.com")))!!
        assertEquals("com.example.phishing", (form.target as AutofillTarget.App).packageName)
        assertEquals(0, form.username)
        assertEquals(1, form.password)
    }

    @Test
    fun aBrowsersNameAloneIsntABrowser() {
        // An app installed as com.android.chrome where Chrome isn't, signed with another key.
        val form = LoginForm.find(chrome, listOf(username("bank.com"), password("bank.com"))) { false }!!
        assertEquals(chrome, (form.target as AutofillTarget.App).packageName)
        assertEquals(0, form.username)
        assertEquals(1, form.password)
    }

    @Test
    fun theWebsiteIsThePasswordFieldsOwn() {
        // A frame from elsewhere on the page doesn't decide the website, and isn't filled.
        val form = find(chrome, listOf(username("ads.example.net"), password("bank.com")))!!
        assertEquals("bank.com", (form.target as AutofillTarget.Web).domain)
        assertNull(form.username)
        assertEquals(1, form.password)
    }

    @Test
    fun aUsernameAloneDecidesWithoutAPasswordField() {
        val form = find(chrome, listOf(username("example.com")))!!
        assertEquals("example.com", (form.target as AutofillTarget.Web).domain)
        assertEquals(0, form.username)
        assertNull(form.password)
    }

    @Test
    fun aPageOverHttpIsntSecure() {
        assertFalse(site(find(chrome, listOf(username("example.com", "http"), password("example.com", "http")))).secure)
        assertFalse(site(find(chrome, listOf(password("example.com", "HTTP")))).secure)
        assertTrue(site(find(chrome, listOf(username("example.com"), password("example.com")))).secure)
        // A browser that doesn't say how it got the page.
        assertTrue(site(find(chrome, listOf(username("example.com", null), password("example.com", null)))).secure)
    }

    @Test
    fun aFieldOnTheSameWebsiteOverHttpIsLeftEmpty() {
        // The username would go to a frame anyone on the network could have written.
        val form = find(chrome, listOf(username("bank.com", "http"), password("bank.com")))!!
        assertTrue(site(form).secure)
        assertNull(form.username)
        assertEquals(1, form.password)
    }

    @Test
    fun aBrowserThatNamesNoWebsiteGetsNothing() {
        // Filling it as the browser app would offer the same entry on every site.
        assertNull(find(chrome, listOf(username(null), password(null))))
        assertNull(find(chrome, listOf(username(" "), password("."))))
    }

    @Test
    fun aFormWithoutLoginFieldsGetsNothing() {
        assertNull(find(chrome, listOf(FormField(hints = listOf("search"), webDomain = "example.com"))))
        // How the app is signed isn't read for a screen with nothing to fill.
        assertNull(LoginForm.find(chrome, listOf(FormField(hints = listOf("search")))) { error("asked about $it") })
    }
}
