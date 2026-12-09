package app.keeberry

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView

/**
 * A screen in the theme chosen in Settings. From Android 12 the system applies the choice, splash
 * screen included, through [AppSettings.applyTheme]. Before that, a light or dark choice overrides
 * the night mode of the screen's configuration, so resources, the window and Compose all follow it
 * as they would the system's, and a screen recreates itself when the choice changed since it was
 * made. Either way a recreated screen keeps what its view model holds, an open database included.
 *
 * Autofill services are kept out of the screen, as [keepAutofillOut] tells.
 */
abstract class ThemedActivity : ComponentActivity() {
    private var appliedTheme: AppSettings.Theme? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        keepAutofillOut(window.decorView)
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        val settings = AppSettings(newBase)
        if (SYSTEM_APPLIES_THEME) {
            settings.applyTheme()
            return
        }
        val theme = settings.theme
        appliedTheme = theme
        val night = when (theme) {
            AppSettings.Theme.SYSTEM -> return
            AppSettings.Theme.LIGHT -> Configuration.UI_MODE_NIGHT_NO
            AppSettings.Theme.DARK -> Configuration.UI_MODE_NIGHT_YES
        }
        val type = newBase.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()
        // A new configuration overrides only the fields it defines, but it defines a font scale of 1.
        applyOverrideConfiguration(Configuration().apply {
            fontScale = 0f
            uiMode = type or night
        })
    }

    override fun onResume() {
        super.onResume()
        applyTheme()
    }

    /** Before Android 12, recreates this screen if the theme it was made in is no longer the chosen one. */
    fun applyTheme() {
        if (!SYSTEM_APPLIES_THEME && AppSettings(this).theme != appliedTheme) recreate()
    }

    private companion object {
        val SYSTEM_APPLIES_THEME = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    }
}

/**
 * Keeps autofill services out of the window [root] is the root of, so what's typed in it, a master
 * password or an entry's fields, is never offered to fill or save. Whichever service the user chose
 * is asked, another app's such as Google's included, and Compose offers it every text field, a
 * password field named as one. A screen's dialogs and sheets have windows of their own, so each
 * with a text field keeps it out too, with [KeepAutofillOut].
 */
internal fun keepAutofillOut(root: View) {
    root.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
}

/** Keeps autofill services out of the dialog or sheet window this is in, as [keepAutofillOut] tells. */
@Composable
internal fun KeepAutofillOut() {
    val view = LocalView.current
    DisposableEffect(view) {
        keepAutofillOut(view.rootView)
        onDispose {}
    }
}
