package app.keeberry.ui

import android.icu.text.SimpleDateFormat
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.keeberry.R
import app.keeberry.kdbx.DatabaseEntry
import app.keeberry.kdbx.DatabaseField
import app.keeberry.kdbx.EntryHistory
import app.keeberry.kdbx.PastVersion
import app.keeberry.kdbx.VersionKey
import java.util.Date

/**
 * The past versions of [entry], once [history] holds them as read from the file, or why they
 * couldn't be read. [shown] is the version being looked at, and [editable] says whether versions can
 * be restored or deleted.
 */
internal class HistoryState(
    val entry: DatabaseEntry,
    val history: EntryHistory?,
    val error: Int?,
    val shown: PastVersion?,
    val editable: Boolean,
)

/** What the history can ask for. Restoring and deleting act on the version shown. */
internal class HistoryActions(
    /** Shows the past versions of an entry, by its key. */
    val onOpen: (entryKey: String) -> Unit = {},
    val onClose: () -> Unit = {},
    /** Shows a version, or goes back to the list for null. */
    val onShow: (PastVersion?) -> Unit = {},
    val onRestore: () -> Unit = {},
    val onDelete: () -> Unit = {},
    val onDeleteAll: () -> Unit = {},
)

/**
 * An entry's past versions, newest first, under the entry as it is now. A version opens as the
 * entry's details do, read-only, where it can be restored or deleted.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HistoryScreen(
    state: HistoryState,
    browser: BrowserState,
    actions: HistoryActions,
    attachmentActions: AttachmentActions,
    onLock: () -> Unit,
    onDismissChange: () -> Unit,
) {
    val shown = state.shown
    if (shown != null) {
        // Keyed so each version starts with its hidden fields hidden and no dialog open.
        key(shown.key.index, shown.key.stamp) { PastVersionDetails(state, shown, browser, actions, attachmentActions, onLock, onDismissChange) }
        return
    }
    // While a change runs, going back waits for it rather than leaving the app.
    BackHandler { if (!browser.changing) actions.onClose() }
    val history = state.history
    val title = titleOf(state.entry)
    var confirmingDeleteAll by rememberSaveable { mutableStateOf(false) }
    // Once they're gone, the dialog has done its job.
    LaunchedEffect(history?.versions?.isEmpty()) { if (history?.versions?.isEmpty() == true) confirmingDeleteAll = false }
    Scaffold(
        Modifier.testTag(TestTags.HISTORY),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.history)) },
                subtitle = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { BackButton { if (!browser.changing) actions.onClose() } },
                actions = {
                    if (state.editable && history != null && history.versions.isNotEmpty()) {
                        TextButton(
                            { confirmingDeleteAll = true },
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.testTag(TestTags.DELETE_HISTORY),
                        ) { Text(stringResource(R.string.history_delete_all_action)) }
                    }
                    LockButton(onLock)
                },
            )
        },
    ) { padding ->
        val error = state.error
        when {
            error != null -> Placeholder(error, Modifier.padding(padding))
            history == null -> Column(
                Modifier.fillMaxSize().padding(padding).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val status = stringResource(R.string.history_loading)
                LinearWavyProgressIndicator(Modifier.width(160.dp).semantics { contentDescription = status })
                Text(status)
            }
            else -> VersionList(history, padding, actions.onShow)
        }
    }
    if (confirmingDeleteAll && history != null && history.versions.isNotEmpty()) {
        val count = history.versions.size
        ChangeDialog(
            title = R.string.history_delete_all_title,
            message = pluralStringResource(R.plurals.history_delete_all_message, count, count, title),
            confirm = R.string.history_delete_all_confirm,
            progress = R.string.history_deleting,
            confirmTag = TestTags.CONFIRM_DELETE_HISTORY,
            busy = browser.changing,
            error = browser.changeError,
            onConfirm = actions.onDeleteAll,
            onDismiss = {
                confirmingDeleteAll = false
                onDismissChange()
            },
        )
    }
}

/** The entry as it is now, then its past versions, newest first. */
@Composable
private fun VersionList(history: EntryHistory, padding: PaddingValues, onShow: (PastVersion) -> Unit) {
    val versions = history.versions.asReversed()
    val count = versions.size + 1
    LazyColumn(
        Modifier.fillMaxSize().padding(padding.withoutBottom()).consumeWindowInsets(padding),
        contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = padding.calculateBottomPadding() + 16.dp),
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
    ) {
        item(key = "current") {
            SegmentedListItem(
                shapes = ListItemDefaults.segmentedShapes(0, count),
                colors = segmentedListColors(),
                supportingContent = { Text(timeText(history.modified)) },
            ) { Text(stringResource(R.string.history_current)) }
        }
        itemsIndexed(versions, key = { _, version -> version.key.index }) { index, version ->
            SegmentedListItem(
                onClick = { onShow(version) },
                shapes = ListItemDefaults.segmentedShapes(index + 1, count),
                colors = segmentedListColors(),
                modifier = Modifier.testTag(TestTags.pastVersion(version.key.index)),
                leadingContent = { Icon(painterResource(R.drawable.ic_history), contentDescription = null) },
                trailingContent = { Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null) },
                supportingContent = { Text(titleOf(version.entry), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            ) { Text(timeText(version.modified)) }
        }
        if (versions.isEmpty()) {
            item(key = "empty") {
                Text(
                    stringResource(R.string.history_empty),
                    Modifier.padding(start = 16.dp, top = 24.dp, end = 16.dp),
                )
            }
        }
    }
}

/** A past version, shown as the entry's details are, with restoring and deleting it as its actions. */
@Composable
private fun PastVersionDetails(
    state: HistoryState,
    version: PastVersion,
    browser: BrowserState,
    actions: HistoryActions,
    attachmentActions: AttachmentActions,
    onLock: () -> Unit,
    onDismissChange: () -> Unit,
) {
    var confirmingRestore by rememberSaveable { mutableStateOf(false) }
    var confirmingDelete by rememberSaveable { mutableStateOf(false) }
    val back = { if (!browser.changing) actions.onShow(null) }
    BackHandler(onBack = back)
    val entryKey = state.entry.key
    EntryDetails(
        version.entry,
        onBack = back,
        onLock = onLock,
        onEdit = null,
        onRestore = if (state.editable) { { confirmingRestore = true } } else null,
        onDelete = if (state.editable) { { confirmingDelete = true } } else null,
        deleteLabel = R.string.history_delete_action,
        // A dialog shows why a restore or delete failed.
        changing = browser.changing,
        attachments = AttachmentsState(
            list = version.entry.attachments,
            loading = browser.loadingAttachment,
            onOpen = entryKey?.let { key -> { name: String -> attachmentActions.onOpen(key, name, version.key) } },
            onSave = entryKey?.let { key -> { name: String -> attachmentActions.onSave(key, name, version.key) } },
        ),
        subtitle = stringResource(R.string.history_version_subtitle, timeText(version.modified)),
        restoreLabel = R.string.history_restore_action,
    )
    val dismiss = {
        confirmingRestore = false
        confirmingDelete = false
        onDismissChange()
    }
    if (confirmingRestore) {
        ChangeDialog(
            title = R.string.history_restore_title,
            message = stringResource(R.string.history_restore_message, titleOf(state.entry)),
            confirm = R.string.history_restore_confirm,
            progress = R.string.history_restoring,
            confirmTag = TestTags.CONFIRM_RESTORE_VERSION,
            busy = browser.changing,
            error = browser.changeError,
            onConfirm = actions.onRestore,
            onDismiss = dismiss,
        )
    }
    if (confirmingDelete) {
        ChangeDialog(
            title = R.string.history_delete_title,
            message = stringResource(R.string.history_delete_message, timeText(version.modified)),
            confirm = R.string.history_delete_confirm,
            progress = R.string.history_deleting,
            confirmTag = TestTags.CONFIRM_DELETE_VERSION,
            busy = browser.changing,
            error = browser.changeError,
            onConfirm = actions.onDelete,
            onDismiss = dismiss,
        )
    }
}

/**
 * When a version was stored, in the device's language and 12- or 24-hour clock, or that the file
 * doesn't say. Seconds tell apart versions saved moments apart, as KeePassXC's history shows them.
 */
@Composable
private fun timeText(millis: Long?): String {
    if (millis == null) return stringResource(R.string.history_unknown_time)
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val skeleton = if (DateFormat.is24HourFormat(context)) "yMMMdHms" else "yMMMdhmsa"
    return SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, skeleton), locale).format(Date(millis))
}

/** The preview database's bank entry, with three made-up past versions a day apart, or none yet read. */
private fun previewHistory(loaded: Boolean = true, shown: Int? = null): Pair<HistoryState, BrowserState> {
    val database = previewDatabase()
    val entry = database.entries.first { it.key == PREVIEW_BANK_ENTRY }
    val day = 24 * 60 * 60 * 1000L
    val versions = List(3) { index ->
        val fields = entry.fields.map { field ->
            when (field.name) {
                "Title" -> DatabaseField("Title", (if (index == 0) "Bank account" else "Bank").toByteArray(), false)
                "Password" -> DatabaseField("Password", "old-password-$index".toByteArray(), true)
                else -> field
            }
        }
        PastVersion(DatabaseEntry(entry.group, fields, entry.uuid, entry.groupUuid), 1_790_000_000_000L + index * day, VersionKey(index, "$index"))
    }
    val history = EntryHistory(1_790_000_000_000L + 3 * day, versions).takeIf { loaded }
    val browser = BrowserState(database, canEdit = true, query = TextFieldState(), savedEntry = null, changing = false, changeError = null)
    return HistoryState(entry, history, null, shown?.let(versions::get), editable = true) to browser
}

@Composable
private fun HistoryPreview(loaded: Boolean = true, shown: Int? = null) {
    val (state, browser) = previewHistory(loaded, shown)
    KeeBerryTheme { HistoryScreen(state, browser, HistoryActions(), AttachmentActions(), onLock = {}, onDismissChange = {}) }
}

@ScreenPreviews
@Composable
private fun HistoryListPreview() = HistoryPreview()

@Preview(name = "Reading past versions", showSystemUi = true)
@Composable
private fun HistoryLoadingPreview() = HistoryPreview(loaded = false)

@Preview(name = "Past version", showSystemUi = true)
@Composable
private fun PastVersionPreview() = HistoryPreview(shown = 1)
