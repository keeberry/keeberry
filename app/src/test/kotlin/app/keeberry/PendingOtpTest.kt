package app.keeberry

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingOtpTest {
    @After
    fun cancel() = PendingOtp.cancel()

    @Test
    fun aLinkGivenBackWaitsAgain() {
        val link = Otp.parseUri("otpauth://totp/Example:alice?secret=JBSWY3DPEHPK3PXP&issuer=Example")
        PendingOtp.offer(link)
        assertSame(link, PendingOtp.take())
        assertNull(PendingOtp.config)
        PendingOtp.giveBack(link)
        assertSame(link, PendingOtp.config)
        assertEquals("Example · alice", PendingOtp.label)
    }

    @Test
    fun aLinkOpenedMeanwhileStaysAndTheOneGivenBackIsWiped() {
        val first = Otp.parseUri("otpauth://totp/Example:alice?secret=JBSWY3DPEHPK3PXP&issuer=Example")
        val newer = Otp.parseUri("otpauth://totp/Other:bob?secret=GEZDGNBVGY3TQOJQ&issuer=Other")
        PendingOtp.offer(first)
        PendingOtp.take()
        PendingOtp.offer(newer)
        PendingOtp.giveBack(first)
        assertSame(newer, PendingOtp.config)
        assertTrue(first.secret.all { it == 0.toByte() })
    }
}
