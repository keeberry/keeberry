package app.keeberry

import org.junit.Assert.assertEquals
import org.junit.Test

class NumberedNameTest {
    @Test
    fun numbersANameThatIsTaken() {
        assertEquals("report.pdf", numberedName("report.pdf", listOf("other.pdf")))
        assertEquals("report (2).pdf", numberedName("report.pdf", listOf("report.pdf")))
        assertEquals("report (3).pdf", numberedName("report.pdf", listOf("report.pdf", "report (2).pdf")))
        // Without an extension, or with a name that starts with a dot.
        assertEquals("README (2)", numberedName("README", listOf("README")))
        assertEquals(".env (2)", numberedName(".env", listOf(".env")))
        assertEquals("archive.tar (2).gz", numberedName("archive.tar.gz", listOf("archive.tar.gz")))
    }
}
