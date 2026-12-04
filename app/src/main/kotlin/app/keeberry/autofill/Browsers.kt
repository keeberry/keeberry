package app.keeberry.autofill

/**
 * The browsers whose forms KeeBerry fills by the website they show. Any other app can name a website
 * for its forms too, or show a real site in a web view whose fields it reads, so a website is believed
 * only from these; every other app is matched by its own package.
 *
 * It holds every browser in `res/xml/autofill_service.xml`, which fill in compatibility mode, and the
 * browsers that pass their pages' forms to autofill services themselves.
 */
internal object Browsers {
    fun contains(packageName: String): Boolean = packageName in PACKAGES

    internal val PACKAGES = setOf(
        // Chromium browsers, which compatibility mode covers.
        "com.android.chrome",
        "com.chrome.beta",
        "com.chrome.dev",
        "com.chrome.canary",
        "org.chromium.chrome",
        "com.google.android.apps.chrome",
        "com.sec.android.app.sbrowser",
        "com.sec.android.app.sbrowser.beta",
        "com.microsoft.emmx",
        "com.microsoft.emmx.beta",
        "com.opera.browser",
        "com.opera.browser.beta",
        "com.opera.mini.native",
        "com.opera.gx",
        "com.brave.browser",
        "com.brave.browser_beta",
        "com.brave.browser_nightly",
        "com.vivaldi.browser",
        "com.kiwibrowser.browser",
        "com.yandex.browser",
        "com.ecosia.android",
        "com.naver.whale",
        "org.bromite.bromite",
        "org.cromite.cromite",
        "app.vanadium.browser",
        "com.android.browser",
        "com.google.android.captiveportallogin",
        // Firefox and the browsers built on it, and others that support autofill services natively.
        "org.mozilla.firefox",
        "org.mozilla.firefox_beta",
        "org.mozilla.fenix",
        "org.mozilla.focus",
        "org.mozilla.klar",
        "org.mozilla.fennec_fdroid",
        "io.github.forkmaintainers.iceraven",
        "us.spotco.fennec_dos",
        "org.torproject.torbrowser",
        "org.torproject.torbrowser_alpha",
        "com.duckduckgo.mobile.android",
    )
}
