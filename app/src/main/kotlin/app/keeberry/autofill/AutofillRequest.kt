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
            is AutofillTarget.Web -> intent.putExtra(EXTRA_WEB_DOMAIN, target.domain)
            is AutofillTarget.App -> intent.putExtra(EXTRA_PACKAGE, target.packageName)
        }
        return intent.putExtra(EXTRA_USERNAME, username).putExtra(EXTRA_PASSWORD, password)
    }

    companion object {
        private const val EXTRA_WEB_DOMAIN = "app.keeberry.autofill.web_domain"
        private const val EXTRA_PACKAGE = "app.keeberry.autofill.package"
        private const val EXTRA_USERNAME = "app.keeberry.autofill.username"
        private const val EXTRA_PASSWORD = "app.keeberry.autofill.password"

        fun from(intent: Intent): AutofillRequest? {
            val domain = intent.getStringExtra(EXTRA_WEB_DOMAIN)
            val packageName = intent.getStringExtra(EXTRA_PACKAGE)
            val target = when {
                domain != null -> AutofillTarget.Web(domain)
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
         * browser belongs to the website its login fields are on; anything else to the app showing it,
         * as [LoginForm.find] decides. Gives null when the screen has no login fields to fill.
         */
        fun from(structure: AssistStructure): AutofillRequest? {
            val ids = mutableListOf<AutofillId>()
            val fields = mutableListOf<FormField>()
            // Each field is on the website the nearest view around it names, so a frame keeps its own.
            fun visit(node: AssistStructure.ViewNode, around: String?) {
                // Hidden views, and everything in them, can't be what the user is filling in.
                if (node.visibility != View.VISIBLE) return
                val domain = node.webDomain?.takeIf(String::isNotBlank) ?: around
                val id = node.autofillId
                if (id != null && node.autofillType == View.AUTOFILL_TYPE_TEXT) {
                    ids.add(id)
                    fields.add(fieldOf(node, domain))
                }
                for (index in 0 until node.childCount) visit(node.getChildAt(index), domain)
            }
            for (index in 0 until structure.windowNodeCount) visit(structure.getWindowNodeAt(index).rootViewNode, null)
            val form = LoginForm.find(structure.activityComponent.packageName, fields) ?: return null
            return AutofillRequest(form.target, form.username?.let(ids::get), form.password?.let(ids::get))
        }

        private fun fieldOf(node: AssistStructure.ViewNode, webDomain: String?): FormField {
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
                webDomain = webDomain,
            )
        }
    }
}
