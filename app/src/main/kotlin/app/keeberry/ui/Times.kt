package app.keeberry.ui

import android.icu.text.SimpleDateFormat
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.util.Date
import kotlinx.coroutines.delay

/**
 * [millis] as a date and time in the device's language and 12- or 24-hour clock, to the second when
 * [seconds] says so.
 */
@Composable
internal fun dateTimeText(millis: Long, seconds: Boolean = false): String = formatted(millis, "yMMMd" + clockSkeleton(seconds))

/** The date of [millis] in the device's language. */
@Composable
internal fun dateText(millis: Long): String = formatted(millis, "yMMMd")

/** The time of day of [millis], on the device's 12- or 24-hour clock. */
@Composable
internal fun clockText(millis: Long): String = formatted(millis, clockSkeleton(seconds = false))

@Composable
private fun clockSkeleton(seconds: Boolean): String {
    val hours = if (DateFormat.is24HourFormat(LocalContext.current)) "Hm" else "hma"
    return if (seconds) hours.replace("m", "ms") else hours
}

@Composable
private fun formatted(millis: Long, skeleton: String): String {
    val locale = LocalConfiguration.current.locales[0]
    return SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, skeleton), locale).format(Date(millis))
}

/**
 * The time now, in milliseconds, which moves on as each of [times] passes, so whatever it decides,
 * such as whether an entry has expired, changes when it should. Between them it stays as it is.
 */
@Composable
internal fun rememberNow(times: Collection<Long>): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(times) {
        while (true) {
            val time = System.currentTimeMillis()
            now = time
            val next = times.filter { it > time }.minOrNull() ?: break
            delay(next - time)
        }
    }
    return now
}
