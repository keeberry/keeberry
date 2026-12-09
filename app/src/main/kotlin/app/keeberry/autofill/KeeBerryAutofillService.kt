package app.keeberry.autofill

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.os.Build
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.Dataset
import android.service.autofill.Field
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.Presentations
import android.service.autofill.SaveCallback
import android.service.autofill.SaveRequest
import android.view.autofill.AutofillId
import android.view.autofill.AutofillValue
import android.widget.RemoteViews
import app.keeberry.AutofillActivity
import app.keeberry.R
import app.keeberry.RecentDatabases

/**
 * Offers KeeBerry on login forms in other apps and websites. Every database is locked while another
 * app is in front, so the offer is always "Fill with KeeBerry": choosing it opens [AutofillActivity],
 * which unlocks a database, picks the entry and hands its username and password back to fill.
 * Nothing is read from a database here, and nothing the form holds is kept.
 */
class KeeBerryAutofillService : AutofillService() {
    override fun onFillRequest(request: FillRequest, cancellationSignal: CancellationSignal, callback: FillCallback) {
        val structure = request.fillContexts.lastOrNull()?.structure
        // Android 9 reads browsers in compatibility mode too, but doesn't say so, so any request there may be.
        val compatibilityMode = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            (request.flags and FillRequest.FLAG_COMPATIBILITY_MODE_REQUEST) != 0
        // A website is believed only from a browser that's the real app, by its signing key.
        val form = structure?.let { AutofillRequest.from(it, compatibilityMode) { name -> Browsers.trusts(this, name) } }
        // KeeBerry's own forms, such as the unlock form, aren't filled from a database.
        if (form == null || (form.target as? AutofillTarget.App)?.packageName == packageName) return callback.onSuccess(null)
        // With no database to unlock, there's nothing to offer.
        if (RecentDatabases(this).list().isEmpty()) return callback.onSuccess(null)
        val intent = form.putInto(Intent(this, AutofillActivity::class.java))
        // Each request has its own intent, so an older offer can't fill a newer form.
        val sender = PendingIntent.getActivity(
            this,
            request.id,
            intent,
            PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        ).intentSender
        val offer = dataset(presentation(this, getString(R.string.autofill_offer)), form.ids.map { it to null }, sender)
        callback.onSuccess(FillResponse.Builder().addDataset(offer).build())
    }

    // KeeBerry doesn't ask to save what's typed into forms, so no save request comes.
    override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) = callback.onSuccess()

    internal companion object {
        /** The row the autofill menu shows: KeeBerry's icon and [text]. */
        fun presentation(context: Context, text: String) = RemoteViews(context.packageName, R.layout.autofill_item).apply {
            setTextViewText(R.id.autofill_text, text)
        }

        /**
         * A dataset that fills each id with its value. With [authentication], the values may be null:
         * choosing the dataset opens that screen, which returns the dataset that really fills.
         */
        fun dataset(presentation: RemoteViews, values: List<Pair<AutofillId, AutofillValue?>>, authentication: IntentSender? = null): Dataset {
            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Dataset.Builder(Presentations.Builder().setMenuPresentation(presentation).build()).also { builder ->
                    values.forEach { (id, value) ->
                        builder.setField(id, value?.let { Field.Builder().setValue(it).build() })
                    }
                }
            } else {
                @Suppress("DEPRECATION")
                Dataset.Builder(presentation).also { builder -> values.forEach { (id, value) -> builder.setValue(id, value) } }
            }
            if (authentication != null) builder.setAuthentication(authentication)
            return builder.build()
        }
    }
}
