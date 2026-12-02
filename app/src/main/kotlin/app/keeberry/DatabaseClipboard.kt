package app.keeberry

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock
import android.widget.Toast
import kotlin.random.Random

/**
 * Copies database fields. Sensitive ones are flagged so the system hides them in its clipboard preview
 * and keyboard suggestions, and are cleared after [CLEAR_AFTER_MS] unless something else was copied
 * since. The clear outlives the database screen, which locks as soon as the user switches apps to paste.
 */
internal object DatabaseClipboard {
    const val CLEAR_AFTER_MS = 30_000L

    // ClipDescription.EXTRA_IS_SENSITIVE from API 33. Older versions read the same key.
    private const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"
    private const val EXTRA_COPY_ID = "app.keeberry.clipboard.copy_id"

    private val main = Handler(Looper.getMainLooper())

    fun copy(context: Context, label: String, text: String, sensitive: Boolean) {
        val app = context.applicationContext
        val clipboard = app.getSystemService(ClipboardManager::class.java) ?: return
        // Random rather than counted, so a copy made after the process restarted can't take the id
        // of one whose alarm is still due.
        val copyId = Random.nextLong(1, Long.MAX_VALUE)
        val clip = ClipData.newPlainText(label, text)
        clip.description.extras = PersistableBundle().apply {
            putBoolean(EXTRA_IS_SENSITIVE, sensitive)
            putLong(EXTRA_COPY_ID, copyId)
        }
        clipboard.setPrimaryClip(clip)
        main.removeCallbacksAndMessages(this)
        if (sensitive) {
            // Once the user is in another app to paste, Android may end KeeBerry's process at any time,
            // taking the timer with it. The alarm clears the clipboard then, though Android can deliver
            // it late. While the process lives, the timer clears on time and cancels the alarm.
            scheduleAlarm(app, copyId)
            main.postAtTime({
                clear(app, copyId)
                cancelAlarm(app)
            }, this, SystemClock.uptimeMillis() + CLEAR_AFTER_MS)
        } else {
            cancelAlarm(app)
        }
        // From API 33 the system confirms copies itself, and a second message would repeat it.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            val message = if (sensitive) R.string.database_copied_clears else R.string.database_copied
            Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
        }
    }

    /** Clears the clipboard if it still holds the copy [copyId], or if this app can't see what it holds. */
    internal fun clear(context: Context, copyId: Long) {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        // In the background Android hides the clipboard from this app, so the description is null
        // and the clip is cleared. In the foreground, a newer copy from elsewhere is left alone.
        val description: ClipDescription? = clipboard.primaryClipDescription
        if (description != null && description.extras?.getLong(EXTRA_COPY_ID) != copyId) return
        clipboard.clearPrimaryClip()
    }

    /** The alarm that clears the last sensitive copy, or null if none is due. */
    internal fun pendingAlarm(context: Context): PendingIntent? =
        PendingIntent.getBroadcast(context, 0, alarmIntent(context), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE)

    private fun alarmIntent(context: Context) = Intent(context, ClipboardClearReceiver::class.java)

    private fun scheduleAlarm(context: Context, copyId: Long) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val intent = alarmIntent(context).putExtra(ClipboardClearReceiver.EXTRA_COPY_ID, copyId)
        val operation = PendingIntent.getBroadcast(
            context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // Inexact, since exact alarms need a permission Android grants only to alarm clocks and calendars.
        // Not a wakeup alarm: while the device sleeps nobody can paste, and Android delivers it on waking.
        alarms.set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + CLEAR_AFTER_MS, operation)
    }

    /** Forgets a pending clear, leaving the clipboard as it is. Must be called on the main thread. */
    internal fun cancelClear(context: Context) {
        main.removeCallbacksAndMessages(this)
        cancelAlarm(context.applicationContext)
    }

    private fun cancelAlarm(context: Context) {
        val operation = pendingAlarm(context) ?: return
        context.getSystemService(AlarmManager::class.java)?.cancel(operation)
        operation.cancel()
    }
}

/** Clears a sensitive copy when [DatabaseClipboard]'s alarm goes off, starting the process if it was ended. */
internal class ClipboardClearReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val copyId = intent.getLongExtra(EXTRA_COPY_ID, 0)
        if (copyId != 0L) DatabaseClipboard.clear(context, copyId)
    }

    companion object {
        const val EXTRA_COPY_ID = "app.keeberry.clipboard.clear_copy_id"
    }
}
