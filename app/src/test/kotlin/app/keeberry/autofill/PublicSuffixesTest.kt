package app.keeberry.autofill

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The list in the app's assets, as the autofill screen reads it. */
internal val bundledSuffixes by lazy { File("src/main/assets/publicsuffix/public_suffix_list.dat").useLines(block = ::PublicSuffixes) }

class PublicSuffixesTest {
    @Test
    fun passesTheListsOwnTests() {
        // The checks the list's maintainers publish, with what each name's registrable part should be.
        val check = Regex("""^checkPublicSuffix\((null|'([^']*)'), (null|'([^']*)')\);""")
        val cases = File("src/test/resources/publicsuffix/test_psl.txt").readLines().mapNotNull(check::find)
        assertTrue(cases.size > 50)
        for (case in cases) {
            val (_, input, inputText, expected, expectedText) = case.groupValues
            if (input == "null") continue
            assertEquals("for $inputText", expectedText.takeIf { expected != "null" }, bundledSuffixes.registrableDomain(inputText))
        }
    }

    @Test
    fun aSiteUnderASuffixAnyoneCanUseIsItsOwn() {
        assertEquals("example.co.uk", bundledSuffixes.registrableDomain("login.example.co.uk"))
        assertEquals("alice.github.io", bundledSuffixes.registrableDomain("www.alice.github.io"))
        assertEquals("bucket.s3.amazonaws.com", bundledSuffixes.registrableDomain("bucket.s3.amazonaws.com"))
        assertNull(bundledSuffixes.registrableDomain("github.io"))
        assertNull(bundledSuffixes.registrableDomain("blogspot.com"))
    }

    @Test
    fun anIpAddressHasNoRegistrableName() {
        assertNull(bundledSuffixes.registrableDomain("192.168.1.10"))
        assertNull(bundledSuffixes.registrableDomain("[::1]"))
    }

    @Test
    fun aLocalNameIsItsOwn() {
        // A name the list doesn't know ends in a suffix of one label.
        assertNull(bundledSuffixes.registrableDomain("nas"))
        assertEquals("printer.nas", bundledSuffixes.registrableDomain("printer.nas"))
    }
}
