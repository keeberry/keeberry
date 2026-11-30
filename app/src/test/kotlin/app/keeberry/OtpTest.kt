package app.keeberry

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OtpTest {
    // The RFC test secrets: ASCII "1234567890" repeated to the hash's length.
    private val sha1Secret = "12345678901234567890".toByteArray()
    private val sha256Secret = "12345678901234567890123456789012".toByteArray()
    private val sha512Secret = "1234567890123456789012345678901234567890123456789012345678901234".toByteArray()

    @Test
    fun matchesTheRfc6238TestVectors() {
        fun totp(secret: ByteArray, algorithm: OtpAlgorithm) = OtpConfig(OtpType.TOTP, secret, digits = 8, algorithm = algorithm)
        val vectors = mapOf(
            59L to listOf("94287082", "46119246", "90693936"),
            1_111_111_109L to listOf("07081804", "68084774", "25091201"),
            2_000_000_000L to listOf("69279037", "90698825", "38618901"),
        )
        for ((seconds, codes) in vectors) {
            assertEquals(codes[0], totp(sha1Secret, OtpAlgorithm.SHA1).code(seconds * 1000))
            assertEquals(codes[1], totp(sha256Secret, OtpAlgorithm.SHA256).code(seconds * 1000))
            assertEquals(codes[2], totp(sha512Secret, OtpAlgorithm.SHA512).code(seconds * 1000))
        }
    }

    @Test
    fun matchesTheRfc4226TestVectors() {
        val codes = listOf("755224", "287082", "359152", "969429", "338314")
        codes.forEachIndexed { counter, code ->
            assertEquals(code, OtpConfig(OtpType.HOTP, sha1Secret, counter = counter.toLong()).code())
        }
    }

    @Test
    fun steamCodesUseItsOwnAlphabet() {
        val steam = OtpConfig(OtpType.TOTP, sha1Secret, steam = true)
        val code = steam.code(59_000)
        assertEquals(5, code.length)
        assertTrue(code, code.all { it in Otp.STEAM_ALPHABET })
    }

    @Test
    fun countsDownToTheNextCode() {
        val totp = OtpConfig(OtpType.TOTP, sha1Secret)
        assertEquals(30, totp.secondsLeft(60_000))
        assertEquals(1, totp.secondsLeft(89_999))
    }

    @Test
    fun readsAnOtpauthLink() {
        val config = Otp.parseUri("otpauth://totp/Example%20Co:alice%40example.com?secret=JBSWY3DPEHPK3PXP&issuer=Example%20Co&digits=8&period=60&algorithm=SHA256")
        assertEquals(OtpType.TOTP, config.type)
        assertArrayEquals("Hello!Þ­¾ï".toByteArray(Charsets.ISO_8859_1), config.secret)
        assertEquals(8, config.digits)
        assertEquals(60, config.period)
        assertEquals(OtpAlgorithm.SHA256, config.algorithm)
        assertEquals("Example Co", config.issuer)
        assertEquals("alice@example.com", config.account)
        // And writes one that reads back the same.
        val again = Otp.parseUri(config.uri())
        assertArrayEquals(config.secret, again.secret)
        assertEquals(listOf(8, 60), listOf(again.digits, again.period))
        assertEquals(listOf("Example Co", "alice@example.com"), listOf(again.issuer, again.account))
        assertEquals(OtpAlgorithm.SHA256, again.algorithm)
    }

    @Test
    fun readsHotpAndSteamLinks() {
        val hotp = Otp.parseUri("otpauth://hotp/Bank?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&counter=3")
        assertEquals(OtpType.HOTP, hotp.type)
        assertEquals("969429", hotp.code())
        val steam = Otp.parseUri("otpauth://totp/Steam:me?secret=GEZDGNBVGY3TQOJQ&issuer=Steam&encoder=steam")
        assertTrue(steam.steam)
        assertTrue(steam.uri().contains("encoder=steam"))
    }

    @Test
    fun refusesLinksThatAreNotOneTimePasswords() {
        assertThrows(IllegalArgumentException::class.java) { Otp.parseUri("https://example.com/?secret=ABC") }
        assertThrows(IllegalArgumentException::class.java) { Otp.parseUri("otpauth://totp/x?issuer=nothing") }
        assertThrows(IllegalArgumentException::class.java) { Otp.parseUri("otpauth://totp/x?secret=not-base-32!") }
        assertThrows(IllegalArgumentException::class.java) { Otp.parseUri("otpauth://totp/x?secret=ABCD&digits=4") }
    }

    @Test
    fun readsEveryFieldFormat() {
        fun read(vararg fields: Pair<String, String>) = Otp.fromFields(fields.toMap()::get)
        // KeePassXC and KeePassDX.
        assertEquals("94287082", read("otp" to "otpauth://totp/x?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&digits=8")!!.code(59_000))
        // KeePass 2.47, in each of its encodings.
        val keePass = listOf(
            "TimeOtp-Secret" to "12345678901234567890",
            "TimeOtp-Secret-Hex" to "3132333435363738393031323334353637383930",
            "TimeOtp-Secret-Base32" to "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ",
            "TimeOtp-Secret-Base64" to "MTIzNDU2Nzg5MDEyMzQ1Njc4OTA=",
        )
        for (secret in keePass) assertEquals(secret.first, "94287082", read(secret, "TimeOtp-Length" to "8")!!.code(59_000))
        val sha256 = read(
            "TimeOtp-Secret" to "12345678901234567890123456789012",
            "TimeOtp-Length" to "8",
            "TimeOtp-Algorithm" to "HMAC-SHA-256",
        )
        assertEquals("46119246", sha256!!.code(59_000))
        // Older KeePassXC and plugins.
        val seed = read("TOTP Seed" to "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", "TOTP Settings" to "30;8")!!
        assertEquals("94287082", seed.code(59_000))
        assertTrue(read("TOTP Seed" to "GEZDGNBVGY3TQOJQ", "TOTP Settings" to "30;S")!!.steam)
        assertEquals("94287082", read("otp" to "key=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&step=30&size=8")!!.code(59_000))
        // KeePass's HOTP.
        val hotp = read("HmacOtp-Secret" to "12345678901234567890", "HmacOtp-Counter" to "1")!!
        assertEquals("287082", hotp.code())
        // Nothing, or something malformed, is no one-time password.
        assertNull(read("Title" to "x"))
        assertNull(read("otp" to "otpauth://totp/x?secret=!!"))
    }

    @Test
    fun advancingAHotpCounterChangesTheFieldItIsIn() {
        val link = mapOf("otp" to "otpauth://hotp/Bank?secret=GEZDGNBVGY3TQOJQ&counter=3&digits=6")
        val config = Otp.fromFields(link::get)!!
        assertEquals("otp" to "otpauth://hotp/Bank?secret=GEZDGNBVGY3TQOJQ&counter=4&digits=6", Otp.advanced(config, link::get))
        val keePass = mapOf("HmacOtp-Secret" to "12345678901234567890", "HmacOtp-Counter" to "7")
        assertEquals("HmacOtp-Counter" to "8", Otp.advanced(Otp.fromFields(keePass::get)!!, keePass::get))
    }

    @Test
    fun base32RoundTripsAndToleratesHowSitesWriteIt() {
        val bytes = ByteArray(37) { (it * 7).toByte() }
        assertArrayEquals(bytes, Otp.decodeBase32(Otp.base32(bytes)))
        assertArrayEquals(Otp.decodeBase32("JBSWY3DPEHPK3PXP"), Otp.decodeBase32("jbsw y3dp-ehpk 3pxp===="))
        assertTrue(Otp.isOtpField("TimeOtp-Period") && Otp.isOtpField("otp") && Otp.isOtpField("TOTP Seed"))
    }
}
