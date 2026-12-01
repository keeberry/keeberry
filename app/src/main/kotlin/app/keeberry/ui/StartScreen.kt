package app.keeberry.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.keeberry.R
import app.keeberry.RecentDatabases
import java.text.DateFormat
import java.util.Date

/** What the start screen shows, kept apart from where it comes from so tests and previews can supply it. */
internal class StartState(
    val recents: List<RecentDatabases.Recent>,
    val checking: Boolean,
    val message: Int?,
    /** The file name of a database just created, to confirm. */
    val created: String?,
    /** A recent database that couldn't be read, which may have been deleted. */
    val unavailable: RecentDatabases.Recent? = null,
    /** Names the one-time password from a link waiting for an entry, if there is one. */
    val pendingOtp: String? = null,
    /** A save that didn't finish, whose backup can be recovered. */
    val interrupted: InterruptedSaveState? = null,
    /** What recovering a backup did, to confirm. */
    val recovered: String? = null,
)

/**
 * A save to the file [name] that started at [time] and didn't finish. [canRestore] is false when the
 * file can't be read now, so putting the backup back can't be offered. [busy] while writing it.
 */
internal class InterruptedSaveState(
    val name: String,
    val time: Long,
    val canRestore: Boolean,
    val busy: Boolean = false,
    val error: Int? = null,
)

/** What the start screen can do with a backup from a save that didn't finish. */
internal class BackupActions(
    val onRestore: () -> Unit = {},
    val onSaveCopy: () -> Unit = {},
    val onDelete: () -> Unit = {},
    val onLater: () -> Unit = {},
    val onRecoveredShown: () -> Unit = {},
)

@Composable
internal fun StartScreen(
    state: StartState,
    onOpenDatabase: () -> Unit,
    onCreateDatabase: () -> Unit,
    onRecent: (RecentDatabases.Recent) -> Unit,
    onRemoveRecent: (RecentDatabases.Recent) -> Unit,
    onDismissMessage: () -> Unit,
    onDismissUnavailable: () -> Unit,
    onDismissCreated: () -> Unit,
    onOpenSettings: () -> Unit,
    onCancelOtp: () -> Unit = {},
    backupActions: BackupActions = BackupActions(),
) {
    var removing by remember { mutableStateOf<RecentDatabases.Recent?>(null) }
    Surface(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .heightIn(min = maxHeight)
                    .padding(horizontal = 24.dp, vertical = 32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(Modifier.widthIn(max = 464.dp).fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        // The berry fills about 60% of the drawable, so 112dp shows a ~67dp logo.
                        Icon(
                            painterResource(R.drawable.ic_keeberry),
                            contentDescription = null,
                            Modifier.size(112.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            stringResource(R.string.app_name),
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    state.pendingOtp?.let {
                        PendingOtpBanner(it, R.string.otp_pending_open_database, onCancelOtp, Modifier.padding(top = 16.dp))
                    }
                    Spacer(Modifier.height(32.dp))
                    MediumButton(
                        onClick = onOpenDatabase,
                        text = stringResource(if (state.checking) R.string.checking_file else R.string.open_database),
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !state.checking,
                        icon = R.drawable.ic_folder_open,
                    )
                    MediumButton(
                        onClick = onCreateDatabase,
                        text = stringResource(R.string.create_database),
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        enabled = !state.checking,
                        icon = R.drawable.ic_add,
                        outlined = true,
                    )
                    if (state.recents.isNotEmpty()) {
                        RecentList(state.recents, enabled = !state.checking, onRecent, onLongPress = { removing = it })
                    }
                }
            }
            // Settings apply to every database, so they're here before one is opened.
            val settings = stringResource(R.string.settings)
            // Placed and sized like Pixel's Now Playing: a circle that keeps its shape when pressed, with no
            // tooltip, 20dp below the status bar and 24dp from the edge (16dp and 20dp to its touch area).
            // Its colour isn't a theme role, so the closest one stands in for it.
            FilledIconButton(
                onOpenSettings,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 16.dp, end = 20.dp)
                    .testTag(TestTags.OPEN_SETTINGS),
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            ) {
                Icon(painterResource(R.drawable.ic_settings), settings)
            }
        }
    }

    state.message?.let { message ->
        AlertDialog(
            onDismissRequest = onDismissMessage,
            title = { Text(stringResource(R.string.open_database)) },
            text = { Text(stringResource(message)) },
            confirmButton = {
                TextButton(onDismissMessage, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.close_dialog)) }
            },
        )
    }
    state.unavailable?.let { recent ->
        AlertDialog(
            onDismissRequest = onDismissUnavailable,
            title = { Text(stringResource(R.string.open_database)) },
            text = { Text(stringResource(R.string.recent_unavailable_message, recent.displayName())) },
            confirmButton = {
                TextButton({ onRemoveRecent(recent) }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.recent_unavailable_remove))
                }
            },
            dismissButton = {
                TextButton(onDismissUnavailable, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.close_dialog)) }
            },
        )
    }
    state.created?.let { name ->
        AlertDialog(
            onDismissRequest = onDismissCreated,
            title = { Text(stringResource(R.string.create_database_done_title)) },
            text = { Text(stringResource(R.string.create_database_done_message, name)) },
            confirmButton = {
                TextButton(onDismissCreated, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.close_dialog)) }
            },
        )
    }
    state.interrupted?.let { InterruptedSaveDialog(it, backupActions) }
    state.recovered?.let { text ->
        AlertDialog(
            onDismissRequest = backupActions.onRecoveredShown,
            title = { Text(stringResource(R.string.backup_title)) },
            text = { Text(text) },
            confirmButton = {
                TextButton(backupActions.onRecoveredShown, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.close_dialog)) }
            },
        )
    }
    removing?.let { recent ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.recent_remove_title)) },
            text = { Text(stringResource(R.string.recent_remove_message, recent.name)) },
            confirmButton = {
                TextButton(
                    {
                        removing = null
                        onRemoveRecent(recent)
                    },
                    shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(R.string.recent_remove)) }
            },
            dismissButton = {
                TextButton({ removing = null }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

/**
 * Offers what to do with the backup of a save that didn't finish: put it back over the file, save
 * it elsewhere, delete it after a second confirmation, or decide later. Stays open while writing.
 */
@Composable
private fun InterruptedSaveDialog(save: InterruptedSaveState, actions: BackupActions) {
    var deleting by remember(save.name, save.time) { mutableStateOf(false) }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.backup_delete_title)) },
            text = { Text(stringResource(R.string.backup_delete_message, save.name)) },
            confirmButton = {
                TextButton(
                    {
                        deleting = false
                        actions.onDelete()
                    },
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.testTag(TestTags.BACKUP_CONFIRM_DELETE),
                ) { Text(stringResource(R.string.backup_delete_confirm)) }
            },
            dismissButton = {
                TextButton({ deleting = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.cancel)) }
            },
        )
        return
    }
    val time = remember(save.time) {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(save.time))
    }
    AlertDialog(
        // Only an explicit choice closes it, so a stray tap doesn't put off recovering the file.
        onDismissRequest = {},
        title = { Text(stringResource(R.string.backup_title)) },
        text = {
            Column {
                val message = if (save.canRestore) R.string.backup_changed_message else R.string.backup_unreadable_message
                Text(stringResource(message, save.name, time))
                save.error?.let {
                    Text(stringResource(it), Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            // Stacked, since four choices don't fit side by side.
            Column(horizontalAlignment = Alignment.End) {
                if (save.canRestore) {
                    TextButton(
                        actions.onRestore,
                        enabled = !save.busy,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.testTag(TestTags.BACKUP_RESTORE),
                    ) { Text(stringResource(if (save.busy) R.string.backup_working else R.string.backup_restore)) }
                }
                TextButton(
                    actions.onSaveCopy,
                    enabled = !save.busy,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.testTag(TestTags.BACKUP_SAVE_COPY),
                ) { Text(stringResource(R.string.backup_save_copy)) }
                TextButton(
                    { deleting = true },
                    enabled = !save.busy,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.testTag(TestTags.BACKUP_DELETE),
                ) { Text(stringResource(R.string.backup_delete)) }
                TextButton(
                    actions.onLater,
                    enabled = !save.busy,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.testTag(TestTags.BACKUP_LATER),
                ) { Text(stringResource(R.string.backup_later)) }
            }
        },
    )
}

@Composable
private fun RecentList(
    recents: List<RecentDatabases.Recent>,
    enabled: Boolean,
    onRecent: (RecentDatabases.Recent) -> Unit,
    onLongPress: (RecentDatabases.Recent) -> Unit,
) {
    Text(
        stringResource(R.string.recent_databases),
        Modifier.padding(top = 32.dp, bottom = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    val removeLabel = stringResource(R.string.recent_remove)
    Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
        recents.forEachIndexed { index, recent ->
            SegmentedListItem(
                onClick = { onRecent(recent) },
                shapes = ListItemDefaults.segmentedShapes(index, recents.size),
                colors = segmentedListColors(),
                enabled = enabled,
                onLongClick = { onLongPress(recent) },
                onLongClickLabel = removeLabel,
                leadingContent = { Icon(painterResource(R.drawable.ic_folder_open), contentDescription = null) },
            ) {
                Text(
                    recent.displayName(),
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                )
            }
        }
    }
}

private fun RecentDatabases.Recent.displayName() = name.ifBlank { uri.lastPathSegment.orEmpty() }

private val previewRecents = listOf(
    RecentDatabases.Recent("content://preview/personal.kdbx".toUri(), "Personal.kdbx"),
    RecentDatabases.Recent("content://preview/work.kdbx".toUri(), "Work passwords.kdbx"),
    RecentDatabases.Recent("content://preview/family.kdbx".toUri(), "Family.kdbx"),
)

@Composable
private fun StartPreview(
    recents: List<RecentDatabases.Recent> = emptyList(),
    checking: Boolean = false,
    message: Int? = null,
    created: String? = null,
    unavailable: RecentDatabases.Recent? = null,
    interrupted: InterruptedSaveState? = null,
) {
    KeeBerryTheme {
        StartScreen(
            StartState(recents, checking, message, created, unavailable, interrupted = interrupted),
            onOpenDatabase = {},
            onCreateDatabase = {},
            onRecent = {},
            onRemoveRecent = {},
            onDismissMessage = {},
            onDismissUnavailable = {},
            onDismissCreated = {},
            onOpenSettings = {},
        )
    }
}

@ScreenPreviews
@Composable
private fun StartScreenPreview() = StartPreview()

@Preview(name = "Recent databases", showSystemUi = true)
@Composable
private fun StartRecentsPreview() = StartPreview(recents = previewRecents)

@Preview(name = "Checking a file", showSystemUi = true)
@Composable
private fun StartCheckingPreview() = StartPreview(recents = previewRecents, checking = true)

@Preview(name = "Not a database", showSystemUi = true)
@Composable
private fun StartMessagePreview() = StartPreview(recents = previewRecents, message = R.string.file_not_kdbx)

@Preview(name = "Recent database unavailable", showSystemUi = true)
@Composable
private fun StartUnavailablePreview() = StartPreview(recents = previewRecents, unavailable = previewRecents[1])

@Preview(name = "Database created", showSystemUi = true)
@Composable
private fun StartCreatedPreview() = StartPreview(recents = previewRecents, created = "Personal.kdbx")

@Preview(name = "Save didn't finish", showSystemUi = true)
@Composable
private fun StartInterruptedPreview() =
    StartPreview(recents = previewRecents, interrupted = InterruptedSaveState("Personal.kdbx", 1_764_590_400_000L, canRestore = true))
