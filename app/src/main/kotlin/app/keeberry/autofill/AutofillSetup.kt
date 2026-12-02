package app.keeberry.autofill

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.autofill.AutofillManager
import androidx.core.net.toUri

/** Turning KeeBerry on and off as Android's autofill service, which Settings offers. */
internal object AutofillSetup {
    /** Whether KeeBerry is the autofill service, or null on a device without autofill. */
    fun enabled(context: Context): Boolean? {
        val manager = context.getSystemService(AutofillManager::class.java) ?: return null
        if (!manager.isAutofillSupported) return null
        return manager.hasEnabledAutofillServices()
    }

    /** Android's screen that asks the user to make KeeBerry the autofill service. */
    fun request(context: Context): Intent =
        Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE).setData("package:${context.packageName}".toUri())

    /** Stops KeeBerry being the autofill service, which only the service's own app may do. */
    fun disable(context: Context) {
        val manager = context.getSystemService(AutofillManager::class.java) ?: return
        if (manager.hasEnabledAutofillServices()) manager.disableAutofillServices()
    }
}
