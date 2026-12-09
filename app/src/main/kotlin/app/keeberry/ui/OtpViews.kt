package app.keeberry.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import app.keeberry.DatabaseClipboard
import app.keeberry.EntryEditor
import app.keeberry.KeepAutofillOut
import app.keeberry.Otp
import app.keeberry.OtpAlgorithm
import app.keeberry.OtpConfig
import app.keeberry.OtpType
import app.keeberry.QrImage
import app.keeberry.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * An entry's one-time password, as its details show it: the current code, which a time-based one
 * replaces as its period runs out, with the time left. [onNext] moves a counter-based one on to its
 * next code, which saves the entry; [busy] while that's under way and [error] if it failed.
 */
@Composable
internal fun OtpItem(config: OtpConfig, shapes: ListItemShapes, onNext: (() -> Unit)?, busy: Boolean, error: Int?) {
    val context = LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val timed = config.type == OtpType.TOTP
    if (timed) {
        // Waits off the frame clock, so the screen is idle between ticks rather than always busy.
        LaunchedEffect(config) {
            withContext(Dispatchers.Default) {
                while (true) {
                    val time = System.currentTimeMillis()
                    withContext(Dispatchers.Main) { now = time }
                    delay(1000 - time % 1000)
                }
            }
        }
    }
    val step = if (timed) now / 1000 / config.period else config.counter
    val code = remember(config, step) { config.code(now) }
    val label = stringResource(R.string.otp_label)
    SegmentedListItem(
        shapes = shapes,
        colors = segmentedListColors(),
        overlineContent = { Text(label) },
        supportingContent = {
            when {
                error != null -> Text(stringResource(error), color = MaterialTheme.colorScheme.error)
                timed -> Text(stringResource(R.string.otp_changes_in, config.secondsLeft(now)))
                else -> null
            }
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (timed) {
                    val left = config.secondsLeft(now)
                    // The text beside it says the same to TalkBack.
                    CircularProgressIndicator(
                        progress = { left.toFloat() / config.period },
                        modifier = Modifier.size(24.dp).clearAndSetSemantics { },
                        color = if (left <= 5) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    )
                } else if (onNext != null) {
                    val next = stringResource(R.string.otp_next_code)
                    WithTooltip(next) {
                        IconButton(onNext, enabled = !busy, shapes = IconButtonDefaults.shapes(), modifier = Modifier.testTag(TestTags.NEXT_OTP)) {
                            Icon(painterResource(R.drawable.ic_refresh), next)
                        }
                    }
                }
                val copy = stringResource(R.string.database_copy_field, label)
                WithTooltip(copy) {
                    IconButton(
                        { DatabaseClipboard.copy(context, label, config.code(System.currentTimeMillis()), sensitive = true) },
                        shapes = IconButtonDefaults.shapes(),
                        modifier = Modifier.testTag(TestTags.COPY_OTP),
                    ) { Icon(painterResource(R.drawable.ic_copy), copy) }
                }
            }
        },
    ) {
        Text(
            spaced(code),
            Modifier.testTag(TestTags.OTP_CODE).semantics { contentDescription = code },
            style = MaterialTheme.typography.headlineSmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

/** A code split in two, as authenticator apps show it, so it's easier to read off and type. */
private fun spaced(code: String): String =
    if (code.length < 6) code else code.substring(0, (code.length + 1) / 2) + " " + code.substring((code.length + 1) / 2)

/**
 * The entry form's one-time password: a button that sets one up, or what it holds, with ways to
 * replace or remove it.
 */
@Composable
internal fun OtpEditorSection(form: EntryEditor, enabled: Boolean) {
    var settingUp by rememberSaveable { mutableStateOf(false) }
    val otp = form.otp
    if (otp == null) {
        OutlinedButton(
            onClick = { settingUp = true },
            enabled = enabled,
            shapes = ButtonDefaults.shapes(),
            modifier = Modifier.padding(top = 12.dp).testTag(TestTags.SET_UP_OTP),
        ) { Text(stringResource(R.string.otp_set_up)) }
    } else {
        Column(Modifier.fillMaxWidth().padding(top = 16.dp)) {
            Text(stringResource(R.string.otp_label), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            val label = listOf(otp.issuer, otp.account).filter(String::isNotBlank).joinToString(" · ")
            Text(
                stringResource(
                    when {
                        otp.steam -> R.string.otp_kind_steam
                        otp.type == OtpType.TOTP -> R.string.otp_kind_time
                        else -> R.string.otp_kind_counter
                    },
                ) + if (label.isEmpty()) "" else " · $label",
                Modifier.padding(top = 4.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(Modifier.padding(top = 4.dp)) {
                TextButton({ settingUp = true }, enabled = enabled, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.otp_change))
                }
                TextButton({ form.setOtp(null) }, enabled = enabled, shapes = ButtonDefaults.shapes(), modifier = Modifier.testTag(TestTags.REMOVE_OTP)) {
                    Text(stringResource(R.string.otp_remove))
                }
            }
        }
    }
    if (settingUp && enabled) {
        OtpSetupSheet(
            onAdd = {
                form.setOtp(it)
                it.clear()
                settingUp = false
            },
            onDismiss = { settingUp = false },
        )
    }
}

/**
 * Sets up a one-time password from an otpauth:// link, a QR code in an image, or a secret key with
 * the settings the site gives. A link or QR code carries its own settings.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun OtpSetupSheet(onAdd: (OtpConfig) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val input = remember { TextFieldState() }
    var type by remember { mutableStateOf(OtpType.TOTP) }
    var digits by remember { mutableStateOf(6) }
    val period = remember { TextFieldState("30") }
    val counter = remember { TextFieldState("0") }
    var algorithm by remember { mutableStateOf(OtpAlgorithm.SHA1) }
    var error by remember { mutableStateOf<Int?>(null) }
    var reading by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        reading = true
        error = null
        scope.launch {
            val text = withContext(Dispatchers.Default) { QrImage.read(context, uri) }
            reading = false
            when {
                text == null -> error = R.string.otp_no_qr
                !text.trim().startsWith("otpauth:", ignoreCase = true) -> error = R.string.otp_qr_not_otp
                else -> input.setTextAndPlaceCursorAtEnd(text.trim())
            }
        }
    }
    val link = input.text.trim().startsWith("otpauth:", ignoreCase = true)
    val add = {
        val text = input.text.toString().trim()
        val config = try {
            if (link) Otp.parseUri(text)
            else OtpConfig(
                type,
                Otp.decodeBase32(text),
                digits = digits,
                period = period.text.toString().trim().toInt(),
                counter = counter.text.toString().trim().toLong(),
                algorithm = algorithm,
            )
        } catch (_: IllegalArgumentException) {
            // NumberFormatException is one too.
            null
        }
        if (config == null) error = if (text.isEmpty()) R.string.otp_secret_required else R.string.otp_invalid
        else onAdd(config)
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        // The sheet has a window of its own, which needs the screen's screenshot protection.
        properties = ModalBottomSheetProperties(securePolicy = SecureFlagPolicy.SecureOn),
        modifier = Modifier.testTag(TestTags.OTP_SETUP),
    ) {
        KeepAutofillOut()
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
        ) {
            Text(stringResource(R.string.otp_set_up), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            Text(
                stringResource(R.string.otp_set_up_description),
                Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                state = input,
                label = { Text(stringResource(R.string.otp_secret)) },
                lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 4),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp).testTag(TestTags.OTP_SECRET),
            )
            OutlinedButton(
                onClick = { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                enabled = !reading,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.padding(top = 12.dp),
            ) { Text(stringResource(if (reading) R.string.otp_reading_qr else R.string.otp_read_qr)) }
            if (!link) {
                Text(
                    stringResource(R.string.otp_settings),
                    Modifier.padding(top = 20.dp),
                    style = MaterialTheme.typography.titleSmall,
                )
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    OtpType.entries.forEachIndexed { index, option ->
                        SegmentedButton(
                            selected = option == type,
                            onClick = { type = option },
                            shape = SegmentedButtonDefaults.itemShape(index, OtpType.entries.size),
                        ) { Text(stringResource(if (option == OtpType.TOTP) R.string.otp_kind_time else R.string.otp_kind_counter)) }
                    }
                }
                Text(stringResource(R.string.otp_digits), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(6, 7, 8).forEach { option ->
                        FilterChip(selected = option == digits, onClick = { digits = option }, label = { Text(option.toString()) })
                    }
                }
                Text(stringResource(R.string.otp_algorithm), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OtpAlgorithm.entries.forEach { option ->
                        FilterChip(
                            selected = option == algorithm,
                            onClick = { algorithm = option },
                            label = { Text(option.keePassName.removePrefix("HMAC-")) },
                        )
                    }
                }
                OutlinedTextField(
                    state = if (type == OtpType.TOTP) period else counter,
                    label = { Text(stringResource(if (type == OtpType.TOTP) R.string.otp_period else R.string.otp_counter)) },
                    lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
            error?.let {
                Text(
                    stringResource(it),
                    Modifier.padding(top = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.cancel)) }
                MediumButton(onClick = add, text = stringResource(R.string.otp_add), modifier = Modifier.testTag(TestTags.ADD_OTP))
            }
        }
    }
}

/**
 * A one-time password from a link waiting for an entry, named by [label], with [message] saying what
 * to do next and a way to drop it.
 */
@Composable
internal fun PendingOtpBanner(label: String, message: Int, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    Card(
        modifier.fillMaxWidth().testTag(TestTags.PENDING_OTP),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Row(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (label.isEmpty()) stringResource(R.string.otp_pending_title) else stringResource(R.string.otp_pending_named, label),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(stringResource(message), style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.width(8.dp))
            TextButton(onCancel, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.cancel)) }
        }
    }
}
