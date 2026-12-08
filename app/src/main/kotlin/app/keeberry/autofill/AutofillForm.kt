package app.keeberry.autofill

/**
 * A text field on a form another app shows, as the autofill framework describes it. It holds plain
 * values rather than the framework's types, so tests can describe a form without a device.
 */
internal class FormField(
    /** The field's autofill hints, such as "username" or "password", or a web page's autocomplete values. */
    val hints: List<String> = emptyList(),
    /** The HTML tag of a web form's field, such as "input". */
    val htmlTag: String? = null,
    /** A web form field's attributes, such as type, name, id and autocomplete, by lowercase name. */
    val htmlAttributes: Map<String, String> = emptyMap(),
    /** An app field's [android.text.InputType] flags, or 0 if it gave none. */
    val inputType: Int = 0,
    /** The resource name of an app field's id, such as "login_email". */
    val idEntry: String? = null,
    /** The hint text an empty field shows, such as "Email or phone". */
    val hint: String? = null,
    /**
     * The website the field is on, as the field or the nearest view around it names it, such as a
     * browser's page or one of its frames, or null if none does.
     */
    val webDomain: String? = null,
    /** The scheme of that website's page, such as "https", or null if the view naming it didn't say. */
    val webScheme: String? = null,
)

/**
 * A login form another app shows: the website or app it belongs to, and which of its fields take the
 * username and the password, by their place in the form's list.
 */
internal class LoginForm(val target: AutofillTarget, val username: Int?, val password: Int?) {
    companion object {
        /**
         * Finds the login form among [fields], or gives null if there is none, or if it's in a browser
         * that doesn't say which website it's on.
         *
         * A form in a browser, as [isBrowser] tells by its package, belongs to the website its
         * password field is on, or its username field if it has no password field; a username field
         * on another website, as in a frame from elsewhere, or on the same one sent another way, is
         * left empty. A form in any other app belongs to that app, whatever website it names, so an
         * app can't pass itself off as a site to be given its password. [isBrowser] is asked only
         * when there's a login form, as [Browsers.trusts] reads how the app is signed.
         */
        fun find(packageName: String, fields: List<FormField>, isBrowser: (String) -> Boolean): LoginForm? {
            val login = LoginFields.find(fields) ?: return null
            if (!isBrowser(packageName)) return LoginForm(AutofillTarget.App(packageName), login.username, login.password)
            fun pageOf(index: Int?): AutofillTarget.Web? {
                val field = index?.let(fields::get) ?: return null
                // A browser that doesn't say how it got the page is believed secure, as KeeBerry
                // can't tell, and a page can't change what its browser says.
                val secure = !field.webScheme.equals("http", ignoreCase = true)
                return field.webDomain?.let { AutofillTarget.Web(it, secure) }?.takeIf { it.domain.isNotEmpty() }
            }
            val target = pageOf(login.password) ?: pageOf(login.username) ?: return null
            fun onTarget(index: Int) = pageOf(index)?.let { it.domain == target.domain && it.secure == target.secure } == true
            val username = login.username?.takeIf(::onTarget)
            val password = login.password?.takeIf(::onTarget)
            if (username == null && password == null) return null
            return LoginForm(target, username, password)
        }
    }
}

/** Which fields of a form take the username and the password, by their place in the form's list. */
internal class LoginFields(val username: Int?, val password: Int?) {
    companion object {
        /**
         * Finds the username and password fields among [fields], listed in the order the form shows
         * them. A password field is taken as it is; a username field needs something saying it is one,
         * unless it's the text field just before the password. A form with neither, such as a search
         * box, gives null, so KeeBerry offers nothing there.
         */
        fun find(fields: List<FormField>): LoginFields? {
            val kinds = fields.map(::kindOf)
            val password = kinds.indexOfFirst { it == Kind.PASSWORD }.takeIf { it >= 0 }
            val before = if (password == null) kinds.size else password
            // The username nearest the password, which a form puts just above it.
            val username = (before - 1 downTo 0).firstOrNull { kinds[it] == Kind.USERNAME }
                ?: kinds.indexOfFirst { it == Kind.USERNAME }.takeIf { it >= 0 }
                ?: if (password == null) null else (before - 1 downTo 0).firstOrNull { kinds[it] == Kind.TEXT }
            if (username == null && password == null) return null
            return LoginFields(username, password)
        }

        private enum class Kind { USERNAME, PASSWORD, TEXT, OTHER }

        private fun kindOf(field: FormField): Kind {
            fromHints(field.hints)?.let { return it }
            if (field.htmlTag != null) return fromHtml(field)
            return fromInputType(field)
        }

        /** What autofill hints say, or null when they say nothing about logins, as web pages' "on" and "off" don't. */
        private fun fromHints(hints: List<String>): Kind? {
            var kind: Kind? = null
            for (raw in hints) {
                val hint = raw.lowercase()
                when {
                    // One-time codes come first: their hints often say "password" too.
                    ONE_TIME.any { hint.contains(it) } -> return Kind.OTHER
                    hint.contains("password") -> return Kind.PASSWORD
                    USERNAME_HINTS.any { hint.contains(it) } -> kind = Kind.USERNAME
                    hint.contains("phone") || hint == "tel" -> if (kind == null) kind = Kind.TEXT
                    hint == "on" || hint == "off" -> {}
                    else -> if (kind == null) kind = Kind.OTHER
                }
            }
            return kind
        }

        private fun fromHtml(field: FormField): Kind {
            if (field.htmlTag?.lowercase() != "input") return Kind.OTHER
            val attributes = field.htmlAttributes
            fromHints(attributes["autocomplete"]?.split(' ').orEmpty())?.let { return it }
            val names = listOfNotNull(attributes["name"], attributes["id"]).map(String::lowercase)
            if (names.any { it in ONE_TIME_NAMES }) return Kind.OTHER
            return when (attributes["type"]?.lowercase() ?: "text") {
                "password" -> Kind.PASSWORD
                "email" -> Kind.USERNAME
                "text", "tel" -> if (names.any(::soundsLikeUsername)) Kind.USERNAME else Kind.TEXT
                else -> Kind.OTHER
            }
        }

        private fun fromInputType(field: FormField): Kind {
            val type = field.inputType
            val words = listOfNotNull(field.idEntry, field.hint).map(String::lowercase)
            if (words.any { word -> ONE_TIME_NAMES.any { word.contains(it) } }) return Kind.OTHER
            val variation = type and TYPE_MASK_VARIATION
            return when (type and TYPE_MASK_CLASS) {
                TYPE_CLASS_TEXT -> when (variation) {
                    TYPE_TEXT_VARIATION_PASSWORD, TYPE_TEXT_VARIATION_WEB_PASSWORD -> Kind.PASSWORD
                    // A password field shows its text this way while "show password" is on, but some
                    // forms use it for a username, so the field's own name decides.
                    TYPE_TEXT_VARIATION_VISIBLE_PASSWORD -> if (words.any(::soundsLikeUsername)) Kind.USERNAME else Kind.PASSWORD
                    TYPE_TEXT_VARIATION_EMAIL_ADDRESS, TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> Kind.USERNAME
                    TYPE_TEXT_VARIATION_NORMAL, TYPE_TEXT_VARIATION_PERSON_NAME, TYPE_TEXT_VARIATION_WEB_EDIT_TEXT ->
                        if (words.any(::soundsLikeUsername)) Kind.USERNAME else Kind.TEXT
                    else -> Kind.OTHER
                }
                TYPE_CLASS_NUMBER -> when {
                    variation == TYPE_NUMBER_VARIATION_PASSWORD -> Kind.PASSWORD
                    words.any(::soundsLikeUsername) -> Kind.USERNAME
                    else -> Kind.OTHER
                }
                TYPE_CLASS_PHONE -> Kind.TEXT
                // Views that give no input type, as some custom fields don't, go by their name alone.
                0 -> when {
                    words.any { it.contains("pass") } -> Kind.PASSWORD
                    words.any(::soundsLikeUsername) -> Kind.USERNAME
                    else -> Kind.OTHER
                }
                else -> Kind.OTHER
            }
        }

        private fun soundsLikeUsername(name: String): Boolean = USERNAME_WORDS.any { name.contains(it) }

        private val ONE_TIME = listOf("otp", "one-time", "onetime", "2fa")
        private val USERNAME_HINTS = listOf("username", "email", "login")
        private val USERNAME_WORDS = listOf("user", "login", "email", "e-mail", "account")
        /** The names web and app fields give one-time codes, which a password never goes in. */
        private val ONE_TIME_NAMES = setOf(
            "2fa", "otp", "otpcode", "totp", "mfa", "mfacode", "twofa", "twofactor", "two-factor",
            "verification_code", "verificationcode", "one-time-code",
        )

        // android.text.InputType, copied so the rules run in plain JVM tests.
        private const val TYPE_MASK_CLASS = 0x0000000f
        private const val TYPE_MASK_VARIATION = 0x00000ff0
        private const val TYPE_CLASS_TEXT = 0x00000001
        private const val TYPE_CLASS_NUMBER = 0x00000002
        private const val TYPE_CLASS_PHONE = 0x00000003
        private const val TYPE_TEXT_VARIATION_NORMAL = 0x00000000
        private const val TYPE_TEXT_VARIATION_EMAIL_ADDRESS = 0x00000020
        private const val TYPE_TEXT_VARIATION_PERSON_NAME = 0x00000060
        private const val TYPE_TEXT_VARIATION_PASSWORD = 0x00000080
        private const val TYPE_TEXT_VARIATION_VISIBLE_PASSWORD = 0x00000090
        private const val TYPE_TEXT_VARIATION_WEB_EDIT_TEXT = 0x000000a0
        private const val TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS = 0x000000d0
        private const val TYPE_TEXT_VARIATION_WEB_PASSWORD = 0x000000e0
        private const val TYPE_NUMBER_VARIATION_PASSWORD = 0x00000010
    }
}
