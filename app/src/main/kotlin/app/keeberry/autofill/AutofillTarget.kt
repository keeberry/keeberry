package app.keeberry.autofill

/**
 * What a form belongs to: a website, named by its domain, or an app, named by its package. Entries
 * are suggested for it by the addresses they hold, in the fields KeePass apps use:
 *
 * - URL, and KeePassXC's and Keepass2Android's KP2A_URL, KP2A_URL_1 and so on, for websites. An
 *   entry for example.com is suggested on example.com and on its subdomains, such as login.example.com,
 *   but one for a name anyone can have a site under, such as co.uk or github.io, only on itself.
 *   A page sent unencrypted, over http, gets only the entries whose address says http.
 * - KeePassDX's AndroidApp, AndroidApp_1 and so on, and Keepass2Android's androidapp:// links in
 *   those URL fields, for apps.
 */
internal sealed interface AutofillTarget {
    /**
     * How the target is named to the user, who decides by it whether to fill the form. It's never
     * something the form's app chooses, such as an app's own name: any app can call itself "PayPal".
     */
    val label: String

    /**
     * A website's page. It's [secure] unless it came over plain http, where anyone on the network,
     * such as on public Wi-Fi, could have written it, so its label says http.
     */
    class Web(domain: String, val secure: Boolean) : AutofillTarget {
        val domain: String = normalHost(domain)
        override val label: String get() = if (secure) domain else "$HTTP$domain"
    }

    /** An app, by its package, which Android gives and no other app on the device can have. */
    class App(val packageName: String) : AutofillTarget {
        override val label: String get() = packageName
    }

    /**
     * Whether the entry with [fields], as name and value, holds an address for this target. An
     * address matches a website's subdomains only up to the name its owner registered, as [suffixes]
     * tell, so one for co.uk or github.io, where anyone can have a site, matches only itself. Only a
     * website reads [suffixes].
     */
    fun matches(fields: List<Pair<String, String>>, suffixes: Lazy<PublicSuffixes>): Boolean = when (this) {
        is Web -> domain.isNotEmpty() && run {
            val site = suffixes.value.registrableDomain(domain)
            fun covers(host: String) = host == domain ||
                (site != null && domain.endsWith(".$host") && (host == site || host.endsWith(".$site")))
            fields.any { (name, value) -> isUrlField(name) && (secure || isHttp(value)) && hostOf(value)?.let(::covers) == true }
        }
        is App -> fields.any { (name, value) ->
            val address = value.trim()
            (isAppField(name) && address == packageName) ||
                (isUrlField(name) && address.equals("$ANDROID_APP_SCHEME$packageName", ignoreCase = true))
        }
    }

    /**
     * The field that makes the entry with [fields] match this target from now on: the URL itself if
     * it's blank, or the next free name after the ones other KeePass apps use, so they read it too.
     * A website's address has the page's own scheme, so a page over http matches it.
     */
    fun link(fields: List<Pair<String, String>>): Pair<String, String> {
        val names = fields.map { it.first }.toSet()
        fun free(base: String) = generateSequence(0) { it + 1 }.map { if (it == 0) base else "${base}_$it" }.first { it !in names }
        return when (this) {
            is Web -> {
                val url = (if (secure) HTTPS else HTTP) + domain
                if (fields.none { (name, value) -> name == URL && value.isNotBlank() }) URL to url else free(KP2A_URL) to url
            }
            is App -> free(ANDROID_APP) to packageName
        }
    }

    companion object {
        const val URL = "URL"
        const val KP2A_URL = "KP2A_URL"
        const val ANDROID_APP = "AndroidApp"
        private const val ANDROID_APP_SCHEME = "androidapp://"
        private const val HTTP = "http://"
        private const val HTTPS = "https://"
        private val WEB_SCHEMES = setOf("http", "https")
        /** An address's scheme, such as "https:" or "mailto:", but not a host's port, as in "nas:5000/". */
        private val SCHEME = Regex("""^([a-zA-Z][a-zA-Z0-9+.-]*):(?!\d+(?:[/?#]|$))""")
        private val NUMBERED_URL = Regex("""(URL|KP2A_URL)(_\d+)?""")
        private val NUMBERED_APP = Regex("""AndroidApp(_\d+)?""")

        private fun isUrlField(name: String) = NUMBERED_URL.matches(name)

        private fun isAppField(name: String) = NUMBERED_APP.matches(name)

        /** Whether [address] says it's sent over http, as only an address for a page in the clear should. */
        private fun isHttp(address: String) = address.trim().startsWith(HTTP, ignoreCase = true)

        /**
         * The host a website's address names, as [normalHost] gives it, or null for text that isn't
         * one: an address of another kind, such as an app link, an email address or KeePass's cmd://
         * commands, which name a host that isn't a website's. An address without a scheme counts as a
         * website's, such as "example.com/login", "nas:5000" or a local name like "localhost".
         */
        fun hostOf(address: String): String? {
            val trimmed = address.trim()
            val scheme = SCHEME.find(trimmed)
            if (scheme != null && scheme.groupValues[1].lowercase() !in WEB_SCHEMES) return null
            val rest = (if (scheme == null) trimmed else trimmed.substring(scheme.range.last + 1)).removePrefix("//")
            val authority = rest.takeWhile { it != '/' && it != '?' && it != '#' }.substringAfterLast('@')
            val host = if (authority.startsWith('[')) authority.substringBefore(']') + "]" else authority.substringBefore(':')
            return normalHost(host).takeIf { it.startsWith('[') || (it.isNotEmpty() && it.all { c -> c.isLetterOrDigit() || c == '.' || c == '-' }) }
        }

        /** A host in lowercase, without a trailing dot or a leading "www.", which addresses often add or leave out. */
        fun normalHost(host: String): String = host.trim().lowercase().trimEnd('.').removePrefix("www.")
    }
}
