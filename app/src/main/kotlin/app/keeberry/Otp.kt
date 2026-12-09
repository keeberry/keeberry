package app.keeberry

import app.keeberry.kdbx.DatabaseField
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal enum class OtpType { TOTP, HOTP }

/** The HMAC behind the codes, with its names in otpauth:// links and in KeePass's fields. */
internal enum class OtpAlgorithm(val mac: String, val uriName: String, val keePassName: String) {
    SHA1("HmacSHA1", "SHA1", "HMAC-SHA-1"),
    SHA256("HmacSHA256", "SHA256", "HMAC-SHA-256"),
    SHA512("HmacSHA512", "SHA512", "HMAC-SHA-512"),
}

/**
 * A one-time password: time-based (TOTP, RFC 6238) or counter-based (HOTP, RFC 4226), and with
 * [steam] the five-character codes Steam Guard uses. [issuer] and [account] only label it.
 */
internal class OtpConfig(
    val type: OtpType,
    val secret: ByteArray,
    val digits: Int = 6,
    val period: Int = 30,
    val counter: Long = 0,
    val algorithm: OtpAlgorithm = OtpAlgorithm.SHA1,
    val steam: Boolean = false,
    val issuer: String = "",
    val account: String = "",
) {
    init {
        require(secret.isNotEmpty())
        require(steam || digits in Otp.DIGITS)
        require(period in Otp.PERIODS)
        require(counter >= 0)
    }

    /** The code at [timeMillis], or at [counter] for HOTP. */
    fun code(timeMillis: Long = System.currentTimeMillis()): String {
        val moving = if (type == OtpType.TOTP) Math.floorDiv(timeMillis / 1000, period.toLong()) else counter
        val mac = Mac.getInstance(algorithm.mac).apply { init(SecretKeySpec(secret, "RAW")) }
        val hash = mac.doFinal(ByteBuffer.allocate(8).putLong(moving).array())
        val offset = hash.last().toInt() and 0x0f
        var binary = ((hash[offset].toInt() and 0x7f) shl 24) or ((hash[offset + 1].toInt() and 0xff) shl 16) or
            ((hash[offset + 2].toInt() and 0xff) shl 8) or (hash[offset + 3].toInt() and 0xff)
        hash.fill(0)
        if (steam) {
            return buildString {
                repeat(Otp.STEAM_DIGITS) {
                    append(Otp.STEAM_ALPHABET[binary % Otp.STEAM_ALPHABET.length])
                    binary /= Otp.STEAM_ALPHABET.length
                }
            }
        }
        // Ten digits hold any 31-bit value, so only fewer need the modulo.
        val value = if (digits >= 10) binary.toLong() else binary % pow10(digits)
        return value.toString().padStart(digits, '0')
    }

    /** Seconds until the TOTP code at [timeMillis] changes. */
    fun secondsLeft(timeMillis: Long = System.currentTimeMillis()): Int = period - Math.floorMod(timeMillis / 1000, period.toLong()).toInt()

    /** The otpauth:// link KeePassXC and KeePassDX store in an entry's `otp` field. */
    fun uri(): String = buildString {
        append("otpauth://").append(if (type == OtpType.TOTP) "totp" else "hotp").append('/')
        val label = if (issuer.isNotEmpty() && account.isNotEmpty()) "${encode(issuer)}:${encode(account)}" else encode(issuer + account)
        append(label)
        append("?secret=").append(Otp.base32(secret))
        if (type == OtpType.TOTP) append("&period=").append(period) else append("&counter=").append(counter)
        append("&digits=").append(if (steam) Otp.STEAM_DIGITS else digits)
        if (issuer.isNotEmpty()) append("&issuer=").append(encode(issuer))
        if (steam) append("&encoder=steam") else append("&algorithm=").append(algorithm.uriName)
    }

    /** What it names, such as "Example · alice@example.com", or an empty string if it names nothing. */
    val label: String get() = listOf(issuer, account).filter(String::isNotBlank).joinToString(" · ")

    fun withCounter(counter: Long) = OtpConfig(type, secret, digits, period, counter, algorithm, steam, issuer, account)

    fun withLabel(issuer: String, account: String) = OtpConfig(type, secret, digits, period, counter, algorithm, steam, issuer, account)

    fun clear() = secret.fill(0)

    private fun pow10(digits: Int): Int {
        var result = 1
        repeat(digits) { result *= 10 }
        return result
    }

    /** Percent-encodes everything but unreserved characters, as RFC 3986 asks of a path or query part. */
    private fun encode(text: String): String = buildString {
        for (byte in text.toByteArray(Charsets.UTF_8)) {
            val char = byte.toInt().toChar()
            if (char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' || char in "-._~") append(char)
            else append('%').append("%02X".format(byte.toInt() and 0xff))
        }
    }
}

/**
 * Reads and writes one-time passwords as KeePass apps store them in an entry's fields. KeePassXC and
 * KeePassDX use an `otp` field holding an otpauth:// link, which KeeBerry writes too. KeePass 2.47
 * and later use `TimeOtp-*` and `HmacOtp-*` fields, and older KeePassXC versions and plugins use
 * `TOTP Seed` and `TOTP Settings`, or KeeOtp's `key=…&step=…&size=…` in the `otp` field.
 */
internal object Otp {
    const val FIELD = "otp"
    val DIGITS = 6..10
    val PERIODS = 1..3600
    const val STEAM_DIGITS = 5
    const val STEAM_ALPHABET = "23456789BCDFGHJKMNPQRTVWXY"

    private const val TIME_PREFIX = "TimeOtp-"
    private const val HMAC_PREFIX = "HmacOtp-"
    private const val SEED = "TOTP Seed"
    private const val SETTINGS = "TOTP Settings"
    private const val COUNTER = "HmacOtp-Counter"

    /** Whether [name] is a field that holds a one-time password or its settings. */
    fun isOtpField(name: String): Boolean =
        name == FIELD || name == SEED || name == SETTINGS || name.startsWith(TIME_PREFIX) || name.startsWith(HMAC_PREFIX)

    /**
     * The one-time password an entry's [fields] hold, read from the first field of each name, or null.
     * The entry's details and its form both start from this, so they agree on what [showsAsCode].
     */
    fun fromEntry(fields: List<DatabaseField>): OtpConfig? = fromFields { name -> fields.firstOrNull { it.name == name }?.text() }

    /**
     * Whether the field [name] shows as [otp], the code [fromEntry] read, rather than as a field of its
     * own: only a field named for a one-time password, and only when there's a code to show in its
     * place. Without one, such as an `otp` field holding backup codes, it's an ordinary field.
     */
    fun showsAsCode(otp: OtpConfig?, name: String): Boolean = otp != null && isOtpField(name)

    /** The one-time password the fields [field] returns describe, or null if there is none or it's malformed. */
    fun fromFields(field: (String) -> String?): OtpConfig? = runCatching {
        field(FIELD)?.trim()?.takeIf(String::isNotEmpty)?.let { text ->
            return@runCatching if (text.startsWith("otpauth:", ignoreCase = true)) parseUri(text) else parseKeeOtp(text)
        }
        secretFrom(TIME_PREFIX, field)?.let { secret ->
            return@runCatching OtpConfig(
                OtpType.TOTP,
                secret,
                digits = field("TimeOtp-Length")?.trim()?.toIntOrNull() ?: 6,
                period = field("TimeOtp-Period")?.trim()?.toIntOrNull() ?: 30,
                algorithm = OtpAlgorithm.entries.firstOrNull { it.keePassName.equals(field("TimeOtp-Algorithm")?.trim(), ignoreCase = true) }
                    ?: OtpAlgorithm.SHA1,
            )
        }
        field(SEED)?.let { seed ->
            val settings = field(SETTINGS)?.trim()?.split(';')
            val size = settings?.getOrNull(1)
            return@runCatching OtpConfig(
                OtpType.TOTP,
                decodeBase32(seed),
                digits = size?.toIntOrNull() ?: 6,
                period = settings?.getOrNull(0)?.toIntOrNull() ?: 30,
                steam = size == "S",
            )
        }
        secretFrom(HMAC_PREFIX, field)?.let { secret ->
            return@runCatching OtpConfig(OtpType.HOTP, secret, counter = field(COUNTER)?.trim()?.toLongOrNull() ?: 0)
        }
        null
    }.getOrNull()

    /**
     * A one-time password from an otpauth:// link, as a QR code or a website gives it. Throws
     * [IllegalArgumentException] for one that isn't valid.
     */
    fun parseUri(text: String): OtpConfig {
        val trimmed = text.trim()
        require(trimmed.startsWith("otpauth://", ignoreCase = true))
        val rest = trimmed.substring("otpauth://".length)
        val queryAt = rest.indexOf('?')
        require(queryAt > 0)
        val pathAndType = rest.substring(0, queryAt)
        val kind = pathAndType.substringBefore('/').lowercase()
        val label = decode(pathAndType.substringAfter('/', ""))
        val query = rest.substring(queryAt + 1).substringBefore('#').split('&').filter(String::isNotEmpty).associate { pair ->
            decode(pair.substringBefore('=')).lowercase() to decode(pair.substringAfter('=', ""))
        }
        val type = when (kind) {
            "totp", "steam" -> OtpType.TOTP
            "hotp" -> OtpType.HOTP
            else -> throw IllegalArgumentException("Not a one-time password")
        }
        val labelIssuer = label.substringBefore(':', "").trim()
        val account = label.substringAfter(':').trim()
        val steam = kind == "steam" || query["encoder"].equals("steam", ignoreCase = true)
        return OtpConfig(
            type,
            decodeBase32(query["secret"] ?: throw IllegalArgumentException("No secret")),
            digits = query["digits"]?.toIntOrNull() ?: 6,
            period = query["period"]?.toIntOrNull() ?: 30,
            counter = query["counter"]?.toLongOrNull() ?: 0,
            algorithm = query["algorithm"]?.let { name -> OtpAlgorithm.entries.firstOrNull { it.uriName.equals(name, ignoreCase = true) } }
                ?: OtpAlgorithm.SHA1,
            steam = steam,
            issuer = query["issuer"]?.trim()?.takeIf(String::isNotEmpty) ?: labelIssuer,
            account = account,
        )
    }

    /** KeeOtp's `key=…&step=…&size=…`, which older KeePassXC versions also wrote. */
    private fun parseKeeOtp(text: String): OtpConfig {
        val values = text.split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
        return OtpConfig(
            OtpType.TOTP,
            decodeBase32(values["key"] ?: throw IllegalArgumentException("No key")),
            digits = values["size"]?.toIntOrNull() ?: 6,
            period = values["step"]?.toIntOrNull() ?: 30,
        )
    }

    /** The secret KeePass stores under [prefix], in whichever of its encodings the entry uses. */
    private fun secretFrom(prefix: String, field: (String) -> String?): ByteArray? {
        field("${prefix}Secret")?.let { return it.toByteArray(Charsets.UTF_8) }
        field("${prefix}Secret-Hex")?.let { hex ->
            val digits = hex.filterNot(Char::isWhitespace)
            require(digits.length % 2 == 0)
            return ByteArray(digits.length / 2) { digits.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }
        field("${prefix}Secret-Base32")?.let { return decodeBase32(it) }
        field("${prefix}Secret-Base64")?.let { return Base64.getMimeDecoder().decode(it.trim()) }
        return null
    }

    /**
     * The field to change, with its new value, so the HOTP code after [config]'s counter shows next:
     * the `otp` link or KeePass's `HmacOtp-Counter`, whichever the fields [field] returns hold it in.
     */
    fun advanced(config: OtpConfig, field: (String) -> String?): Pair<String, String> {
        val next = config.counter + 1
        val link = field(FIELD)?.trim()
        return if (link != null && link.startsWith("otpauth:", ignoreCase = true)) {
            FIELD to withCounter(link, next)
        } else {
            COUNTER to next.toString()
        }
    }

    /** [link] with its counter set to [counter], everything else as it was. */
    private fun withCounter(link: String, counter: Long): String {
        val queryAt = link.indexOf('?')
        if (queryAt < 0) return "$link?counter=$counter"
        val fragmentAt = link.indexOf('#', queryAt).takeIf { it >= 0 } ?: link.length
        val pairs = link.substring(queryAt + 1, fragmentAt).split('&').filter(String::isNotEmpty)
        val replaced = pairs.map { if (it.substringBefore('=').equals("counter", ignoreCase = true)) "counter=$counter" else it }
        val query = if (replaced == pairs && pairs.none { it.substringBefore('=').equals("counter", ignoreCase = true) }) {
            pairs + "counter=$counter"
        } else replaced
        return link.substring(0, queryAt + 1) + query.joinToString("&") + link.substring(fragmentAt)
    }

    /** RFC 4648 base32, without padding. */
    fun base32(bytes: ByteArray): String = buildString {
        var buffer = 0
        var bits = 0
        for (byte in bytes) {
            buffer = (buffer shl 8) or (byte.toInt() and 0xff)
            bits += 8
            while (bits >= 5) {
                append(BASE32[(buffer shr (bits - 5)) and 31])
                bits -= 5
            }
        }
        if (bits > 0) append(BASE32[(buffer shl (5 - bits)) and 31])
    }

    /**
     * Base32 as sites hand it out: any case, with spaces, hyphens or padding. Throws
     * [IllegalArgumentException] for anything else, or for a secret that holds nothing.
     */
    fun decodeBase32(text: String): ByteArray {
        val output = ByteArrayOutputStream()
        var buffer = 0
        var bits = 0
        for (char in text) {
            if (char.isWhitespace() || char == '-' || char == '=') continue
            val value = BASE32.indexOf(char.uppercaseChar())
            require(value >= 0) { "Not base32" }
            buffer = (buffer shl 5) or value
            bits += 5
            if (bits >= 8) {
                output.write((buffer shr (bits - 8)) and 0xff)
                bits -= 8
            }
        }
        require(output.size() > 0) { "No secret" }
        return output.toByteArray()
    }

    private const val BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    /** Percent-decoding that leaves a plus sign alone, as otpauth:// links mean it. */
    private fun decode(text: String): String {
        if ('%' !in text) return text
        val bytes = ByteArrayOutputStream()
        var index = 0
        while (index < text.length) {
            val char = text[index]
            if (char == '%' && index + 2 < text.length) {
                val value = text.substring(index + 1, index + 3).toIntOrNull(16)
                if (value != null) {
                    bytes.write(value)
                    index += 3
                    continue
                }
            }
            bytes.write(char.toString().toByteArray(Charsets.UTF_8))
            index++
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }
}
