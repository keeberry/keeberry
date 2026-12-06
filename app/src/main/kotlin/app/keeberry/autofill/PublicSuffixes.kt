package app.keeberry.autofill

import android.content.Context
import java.net.IDN

/**
 * The Public Suffix List: the names anyone can register a website under, such as com, co.uk or
 * github.io, so that a website's subdomains belong to its owner, but a suffix's don't belong to
 * whoever has a site at the suffix itself. It's read from the list as Mozilla publishes it, in
 * [lines], following the rules at https://publicsuffix.org/list/.
 */
internal class PublicSuffixes(lines: Sequence<String>) {
    private val rules = HashSet<String>()
    /** The names under a wildcard rule such as "*.ck", where every name one label longer is a suffix. */
    private val wildcards = HashSet<String>()
    /** The names an exception rule such as "!www.ck" takes out of a wildcard rule. */
    private val exceptions = HashSet<String>()

    init {
        for (line in lines) {
            // A line is read up to its first whitespace, so a rule can be followed by a remark.
            val rule = line.trim().takeWhile { !it.isWhitespace() }
            if (rule.isEmpty() || rule.startsWith("//")) continue
            when {
                rule.startsWith("!") -> add(exceptions, rule.substring(1))
                rule.startsWith("*.") -> add(wildcards, rule.substring(2))
                else -> add(rules, rule)
            }
        }
    }

    /** Adds [rule] to [set], and its ASCII form too if it has letters outside ASCII, as browsers name websites. */
    private fun add(set: MutableSet<String>, rule: String) {
        set.add(rule)
        if (rule.all { it.code < 0x80 }) return
        val ascii = try {
            IDN.toASCII(rule, IDN.ALLOW_UNASSIGNED).lowercase()
        } catch (_: IllegalArgumentException) {
            return
        }
        set.add(ascii)
    }

    /**
     * The name [domain]'s owner registered: its public suffix and the label before it, such as
     * example.co.uk for login.example.co.uk. Gives null for a public suffix itself, such as co.uk,
     * for an IP address, and for a name with an empty label.
     */
    fun registrableDomain(domain: String): String? {
        val name = domain.lowercase()
        if (name.startsWith('[') || name.substringAfterLast('.').all(Char::isDigit)) return null
        val labels = name.split('.')
        if (labels.any(String::isEmpty)) return null
        fun from(start: Int) = labels.subList(start, labels.size).joinToString(".")
        // An exception rule prevails, and leaves its first label out of the suffix. Otherwise the
        // longest rule that matches does, or the last label alone when none does.
        val exception = labels.indices.firstOrNull { from(it) in exceptions }
        val suffix = if (exception != null) labels.size - exception - 1 else {
            val longest = labels.indices.firstOrNull { start ->
                from(start) in rules || (start + 1 < labels.size && from(start + 1) in wildcards)
            }
            if (longest == null) 1 else labels.size - longest
        }
        return if (suffix >= labels.size) null else from(labels.size - suffix - 1)
    }

    companion object {
        @Volatile private var list: PublicSuffixes? = null

        /** The list in the app's assets, read once and kept, since it holds nothing secret. */
        fun load(context: Context): PublicSuffixes = list ?: synchronized(this) {
            list ?: context.assets.open("publicsuffix/public_suffix_list.dat").bufferedReader().useLines(::PublicSuffixes).also { list = it }
        }
    }
}
