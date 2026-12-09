package app.keeberry.autofill

import android.app.assist.AssistStructure
import android.content.Intent
import android.view.View
import android.view.autofill.AutofillId
import androidx.core.content.IntentCompat

/**
 * A login form KeeBerry can fill: where its username and password go, and the website or app it
 * belongs to. It travels to [app.keeberry.AutofillActivity] in an intent.
 */
internal class AutofillRequest(val target: AutofillTarget, val username: AutofillId?, val password: AutofillId?) {
    val ids: List<AutofillId> get() = listOfNotNull(username, password)

    fun putInto(intent: Intent): Intent {
        when (target) {
            is AutofillTarget.Web -> intent.putExtra(EXTRA_WEB_DOMAIN, target.domain).putExtra(EXTRA_SECURE, target.secure)
            is AutofillTarget.App -> intent.putExtra(EXTRA_PACKAGE, target.packageName)
        }
        return intent.putExtra(EXTRA_USERNAME, username).putExtra(EXTRA_PASSWORD, password)
    }

    companion object {
        private const val EXTRA_WEB_DOMAIN = "app.keeberry.autofill.web_domain"
        private const val EXTRA_SECURE = "app.keeberry.autofill.secure"
        private const val EXTRA_PACKAGE = "app.keeberry.autofill.package"
        private const val EXTRA_USERNAME = "app.keeberry.autofill.username"
        private const val EXTRA_PASSWORD = "app.keeberry.autofill.password"

        fun from(intent: Intent): AutofillRequest? {
            val domain = intent.getStringExtra(EXTRA_WEB_DOMAIN)
            val packageName = intent.getStringExtra(EXTRA_PACKAGE)
            val target = when {
                // A page not said to be secure is taken as sent over http.
                domain != null -> AutofillTarget.Web(domain, intent.getBooleanExtra(EXTRA_SECURE, false))
                packageName != null -> AutofillTarget.App(packageName)
                else -> return null
            }
            val username = IntentCompat.getParcelableExtra(intent, EXTRA_USERNAME, AutofillId::class.java)
            val password = IntentCompat.getParcelableExtra(intent, EXTRA_PASSWORD, AutofillId::class.java)
            if (username == null && password == null) return null
            return AutofillRequest(target, username, password)
        }

        /**
         * Reads the login form in [structure], the screen another app asks to fill. A web page in a
         * browser, as [isBrowser] tells by package, belongs to the website its login fields are on;
         * anything else to the app showing it, as [LoginForm.find] decides. Gives null when the
         * screen has no login fields to fill.
         *
         * In [compatibilityMode] the page comes from the browser's accessibility tree, whose views
         * name no website. The framework reads the website from the browser's address bar instead,
         * and names it on that view alone, beside the page rather than around it, so there it is
         * the page every field is on. A field with a view around it naming its own website, as
         * every field on a page a browser passes on itself has, keeps that one.
         */
        fun from(structure: AssistStructure, compatibilityMode: Boolean, isBrowser: (String) -> Boolean): AutofillRequest? {
            val ids = mutableListOf<AutofillId>()
            val fields = mutableListOf<FormField>()
            // Each field is on the website the nearest view around it names, so a frame keeps its own.
            fun visit(node: AssistStructure.ViewNode, around: AssistStructure.ViewNode?) {
                // Hidden views, and everything in them, can't be what the user is filling in.
                if (node.visibility != View.VISIBLE) return
                val site = if (node.webDomain.isNullOrBlank()) around else node
                val id = node.autofillId
                if (id != null && node.autofillType == View.AUTOFILL_TYPE_TEXT) {
                    ids.add(id)
                    fields.add(fieldOf(node, site))
                }
                for (index in 0 until node.childCount) visit(node.getChildAt(index), site)
            }
            // The address bar is read even while it's hidden, as a browser hides it when the page scrolls.
            val addressBar = if (compatibilityMode) structure.roots().firstNotNullOfOrNull(::namingAWebsite) else null
            for (root in structure.roots()) visit(root, addressBar)
            val form = LoginForm.find(structure.activityComponent.packageName, fields, isBrowser) ?: return null
            return AutofillRequest(form.target, form.username?.let(ids::get), form.password?.let(ids::get))
        }

        private fun AssistStructure.roots() = (0 until windowNodeCount).map { getWindowNodeAt(it).rootViewNode }

        /** The first view in [node], itself included, that names a website, visible or not. */
        private fun namingAWebsite(node: AssistStructure.ViewNode): AssistStructure.ViewNode? {
            if (!node.webDomain.isNullOrBlank()) return node
            return (0 until node.childCount).firstNotNullOfOrNull { namingAWebsite(node.getChildAt(it)) }
        }

        /** The field [node] describes, on the page [site] names, with the scheme it came by. */
        private fun fieldOf(node: AssistStructure.ViewNode, site: AssistStructure.ViewNode?): FormField {
            val html = node.htmlInfo
            return FormField(
                hints = node.autofillHints?.toList().orEmpty(),
                htmlTag = html?.tag,
                htmlAttributes = html?.attributes.orEmpty()
                    .mapNotNull { attribute -> attribute.first?.let { it.lowercase() to attribute.second.orEmpty() } }
                    .toMap(),
                inputType = node.inputType,
                idEntry = node.idEntry,
                hint = node.hint,
                webDomain = site?.webDomain,
                webScheme = site?.webScheme,
            )
        }
    }
}
