package app.keeberry.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.verticalScroll
import androidx.activity.compose.BackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Devices
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.layout.AnimatedPane
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffoldRole
import androidx.compose.material3.adaptive.layout.PaneAdaptedValue
import androidx.compose.material3.adaptive.navigation.NavigableListDetailPaneScaffold
import androidx.compose.material3.adaptive.navigation.rememberListDetailPaneScaffoldNavigator
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.input.nestedscroll.nestedScroll
import kotlinx.coroutines.launch
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.ExpandedDockedSearchBar
import androidx.compose.material3.ExpandedFullScreenSearchBar
import androidx.compose.material3.SearchBar
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SearchBarState
import androidx.compose.material3.SearchBarValue
import androidx.compose.material3.rememberSearchBarState
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.layout.PaneScaffoldDirective
import androidx.compose.material3.adaptive.layout.calculatePaneScaffoldDirective
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.ui.platform.LocalLayoutDirection
import app.keeberry.AppSettings
import app.keeberry.R
import app.keeberry.DatabaseClipboard
import app.keeberry.DatabaseViewModel
import app.keeberry.EntryEditor
import app.keeberry.MasterKeyChange
import app.keeberry.Otp
import android.text.format.Formatter
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import app.keeberry.kdbx.Database
import app.keeberry.kdbx.DatabaseAttachment
import app.keeberry.kdbx.DatabaseEntry
import app.keeberry.kdbx.DatabaseField
import app.keeberry.kdbx.VersionKey

/** What the unlock form shows and holds, kept apart from where it comes from so previews can supply it. */
internal class UnlockState(
    val password: TextFieldState,
    /** Whether the form offers "Use master password", which only matters next to another credential. */
    val offersPassword: Boolean,
    val usePassword: Boolean,
    val showsPassword: Boolean,
    val hasKeyFile: Boolean,
    val keyName: String?,
    val useYubiKey: Boolean,
    val error: Int?,
    val progress: DatabaseViewModel.Progress?,
    val device: DeviceUnlockState = DeviceUnlockState(),
)

/** Biometric unlock on the unlock form. */
internal class DeviceUnlockState(
    /** Whether the form offers it at all: the device has a strong biometric and the database is a recent one. */
    val offered: Boolean = false,
    /** Whether it's on, so the form offers to unlock with it. */
    val saved: Boolean = false,
    /** Whether the box is ticked: on, or to be turned on by the next unlock. */
    val remember: Boolean = false,
)

/** What an unlocked database shows. */
internal class BrowserState(
    val database: Database,
    val canEdit: Boolean,
    val query: TextFieldState,
    /** The entry a save just stored, which the screen opens once. */
    val savedEntry: String?,
    /** Whether an entry is being deleted or restored, and why the last attempt failed. */
    val changing: Boolean,
    val changeError: Int?,
    /** Whether the recycle bin is shown in place of the entries. */
    val showingBin: Boolean = false,
    /** The group the list shows, by key, or null for the root group. */
    val browsing: String? = null,
    val groupDialog: DatabaseViewModel.GroupDialog? = null,
    /** Names the one-time password from a link waiting for an entry, if there is one. */
    val pendingOtp: String? = null,
    /** Whether an attachment is being read to be opened or saved. */
    val loadingAttachment: Boolean = false,
    /** Why an attachment couldn't be opened, saved or added, shown until dismissed. */
    val attachmentMessage: Int? = null,
)

/**
 * What an entry's attachments can ask for, each naming the entry by its key. Opening and saving also
 * name the past version the attachment belongs to, or null for the entry as it is.
 */
internal class AttachmentActions(
    /** Opens the attachment in another app. */
    val onOpen: (entryKey: String, name: String, version: VersionKey?) -> Unit = { _, _, _ -> },
    /** Saves the attachment to a file the user chooses. */
    val onSave: (entryKey: String, name: String, version: VersionKey?) -> Unit = { _, _, _ -> },
    /** Attaches a file the user chooses. */
    val onAdd: (entryKey: String) -> Unit = {},
    val onRemove: (entryKey: String, name: String) -> Unit = { _, _ -> },
    val onMessageShown: () -> Unit = {},
)

/**
 * The unlock form until [browser] holds the unlocked database, then its entries, and [editor] over
 * them while an entry is being changed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DatabaseScreen(
    fileName: String?,
    unlock: UnlockState,
    browser: BrowserState?,
    editor: EntryEditor?,
    onBack: () -> Unit,
    onLock: () -> Unit,
    onUnlock: () -> Unit,
    onCancelUnlock: () -> Unit,
    onPickKeyFile: () -> Unit,
    onRemoveKeyFile: () -> Unit,
    onUsePasswordChange: (Boolean) -> Unit,
    onUseYubiKeyChange: (Boolean) -> Unit,
    onSavedEntryShown: () -> Unit,
    onNewEntry: () -> Unit,
    onEditEntry: (Int) -> Unit,
    onDeleteEntry: (position: Int, fromBin: Boolean) -> Unit,
    onRestoreEntry: (Int) -> Unit,
    onEmptyBin: () -> Unit,
    onDismissChange: () -> Unit,
    onShowBin: (Boolean) -> Unit,
    onSaveEntry: () -> Unit,
    onDiscardEntry: () -> Unit,
    keyChange: MasterKeyChange? = null,
    keyChanged: Boolean = false,
    /** Whether the key change turned biometric unlock off, which its confirmation says. */
    keyChangeEndedDeviceUnlock: Boolean = false,
    keyActions: MasterKeyActions = MasterKeyActions(),
    onRememberDeviceChange: (Boolean) -> Unit = {},
    onDeviceUnlock: () -> Unit = {},
    /** Why biometric unlock couldn't be turned on after the unlock, shown over the entries. */
    deviceUnlockError: Int? = null,
    onDeviceUnlockErrorShown: () -> Unit = {},
    /** The app's settings, while they cover the open database. */
    settings: SettingsState? = null,
    settingsActions: SettingsActions = SettingsActions(),
    groupActions: GroupActions = GroupActions(),
    onNextOtp: (Int) -> Unit = {},
    onCancelOtp: () -> Unit = {},
    /** Closes the form of an entry whose one-time password the waiting link would have replaced. */
    onDeclineOtpLink: () -> Unit = {},
    attachmentActions: AttachmentActions = AttachmentActions(),
    /** The past versions of an entry, shown over the entries while they're open. */
    history: HistoryState? = null,
    historyActions: HistoryActions = HistoryActions(),
) {
    // The list and the open entry keep their place while the entry form or the recycle bin covers them.
    val browserState = rememberSaveableStateHolder()
    if (browser != null) {
        val actions = BrowserActions(
            onBack, onLock, onSavedEntryShown, onNewEntry, onEditEntry, onDeleteEntry, onRestoreEntry, onEmptyBin, onDismissChange,
            onShowBin, keyActions.onStart, settingsActions.onOpen, groupActions, onNextOtp,
            browser.pendingOtp.takeIf { browser.canEdit }, onCancelOtp, attachmentActions, historyActions.onOpen,
        )
        // The bin starts at its list each time it opens.
        LaunchedEffect(browser.showingBin) { if (!browser.showingBin) browserState.removeState("bin") }
        when {
            settings != null -> SettingsScreen(
                settings, settingsActions.onClose, settingsActions.onThemeChange, settingsActions.onFontChange,
                settingsActions.onRecentLimitChange, settingsActions.onLockTimeoutChange, settingsActions.onForgetDeviceUnlock,
                settingsActions.onAutofillChange,
            )
            keyChange != null -> ChangeMasterKeyScreen(keyChange, keyActions)
            editor != null -> EntryEditorScreen(editor, onSave = onSaveEntry, onDiscard = onDiscardEntry, onDeclineLink = onDeclineOtpLink)
            history != null -> HistoryScreen(history, browser, historyActions, attachmentActions, onLock, onDismissChange)
            browser.showingBin -> browserState.SaveableStateProvider("bin") {
                // Registered before the panes' own, so going back from an open entry still closes it first.
                BackHandler { onShowBin(false) }
                DatabaseBrowser(browser, fileName, actions, bin = true)
            }
            else -> browserState.SaveableStateProvider("browser") { DatabaseBrowser(browser, fileName, actions, bin = false) }
        }
        if (keyChanged) {
            AlertDialog(
                onDismissRequest = keyActions.onChangedShown,
                title = { Text(stringResource(R.string.master_key_changed_title)) },
                text = {
                    val message = stringResource(R.string.master_key_changed_message)
                    Text(if (keyChangeEndedDeviceUnlock) message + "\n\n" + stringResource(R.string.master_key_changed_device_unlock) else message)
                },
                confirmButton = {
                    TextButton(keyActions.onChangedShown, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.close_dialog)) }
                },
                properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            )
        }
        if (browser.attachmentMessage != null) {
            AlertDialog(
                onDismissRequest = attachmentActions.onMessageShown,
                title = { Text(stringResource(R.string.attachment_error_title)) },
                text = { Text(stringResource(browser.attachmentMessage)) },
                confirmButton = {
                    TextButton(attachmentActions.onMessageShown, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.close_dialog)) }
                },
                properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            )
        }
        if (deviceUnlockError != null) {
            AlertDialog(
                onDismissRequest = onDeviceUnlockErrorShown,
                title = { Text(stringResource(R.string.device_unlock)) },
                text = { Text(stringResource(deviceUnlockError)) },
                confirmButton = {
                    TextButton(onDeviceUnlockErrorShown, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.close_dialog)) }
                },
                properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            )
        }
        return
    }
    UnlockScreen(
        fileName, unlock, onBack, onUnlock, onCancelUnlock, onPickKeyFile, onRemoveKeyFile, onUsePasswordChange, onUseYubiKeyChange,
        onRememberDeviceChange, onDeviceUnlock,
    )
}

/**
 * The unlock form under its app bar, with [subtitle] under the title when given. A long subtitle loses
 * its middle, as the website or app it names is told apart by its end.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UnlockScreen(
    fileName: String?,
    unlock: UnlockState,
    onBack: () -> Unit,
    onUnlock: () -> Unit,
    onCancelUnlock: () -> Unit,
    onPickKeyFile: () -> Unit,
    onRemoveKeyFile: () -> Unit,
    onUsePasswordChange: (Boolean) -> Unit,
    onUseYubiKeyChange: (Boolean) -> Unit,
    onRememberDeviceChange: (Boolean) -> Unit,
    onDeviceUnlock: () -> Unit,
    subtitle: String? = null,
) {
    Scaffold(
        topBar = {
            val title = @Composable { Text(stringResource(R.string.unlock_database)) }
            val back = @Composable { BackButton(onBack) }
            if (subtitle == null) TopAppBar(title = title, navigationIcon = back)
            else {
                TopAppBar(
                    title = title,
                    subtitle = { Text(subtitle, maxLines = 1, overflow = TextOverflow.MiddleEllipsis) },
                    navigationIcon = back,
                )
            }
        },
    ) { padding ->
        UnlockForm(
            unlock,
            fileName,
            onUnlock = onUnlock,
            onCancel = onCancelUnlock,
            onPickKeyFile = onPickKeyFile,
            onRemoveKeyFile = onRemoveKeyFile,
            onUsePasswordChange = onUsePasswordChange,
            onUseYubiKeyChange = onUseYubiKeyChange,
            onRememberDeviceChange = onRememberDeviceChange,
            onDeviceUnlock = onDeviceUnlock,
            modifier = Modifier.padding(padding).consumeWindowInsets(padding).imePadding(),
        )
    }
}

@Composable
internal fun BackButton(onClick: () -> Unit) {
    IconButton(onClick, shapes = IconButtonDefaults.shapes()) {
        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.database_back))
    }
}

@Composable
internal fun LockButton(onClick: () -> Unit) {
    TextButton(onClick, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.database_lock)) }
}

@Composable
private fun RecycleBinButton(onClick: () -> Unit) {
    val label = stringResource(R.string.recycle_bin)
    WithTooltip(label) {
        IconButton(onClick, shapes = IconButtonDefaults.shapes(), modifier = Modifier.testTag(TestTags.RECYCLE_BIN)) {
            Icon(painterResource(R.drawable.ic_delete), label)
        }
    }
}

/** What the entry list and the recycle bin can ask for. */
private class BrowserActions(
    val onBack: () -> Unit,
    val onLock: () -> Unit,
    val onSavedEntryShown: () -> Unit,
    val onNewEntry: () -> Unit,
    val onEditEntry: (Int) -> Unit,
    val onDeleteEntry: (position: Int, fromBin: Boolean) -> Unit,
    val onRestoreEntry: (Int) -> Unit,
    val onEmptyBin: () -> Unit,
    val onDismissChange: () -> Unit,
    val onShowBin: (Boolean) -> Unit,
    val onChangeKey: () -> Unit,
    val onOpenSettings: () -> Unit,
    val groups: GroupActions,
    val onNextOtp: (Int) -> Unit,
    /** Names the one-time password from a link waiting for an entry, if there is one, and drops it. */
    val pendingOtp: String?,
    val onCancelOtp: () -> Unit,
    val attachments: AttachmentActions,
    /** Shows the past versions of an entry, by its key. */
    val onOpenHistory: (String) -> Unit,
)

/** An item of the more-options menu. */
private class MenuItem(val label: Int, val tag: String, val onClick: () -> Unit)

/** What the settings screen can ask for while a database is open. */
internal class SettingsActions(
    val onOpen: () -> Unit = {},
    val onClose: () -> Unit = {},
    val onThemeChange: (AppSettings.Theme) -> Unit = {},
    val onFontChange: (AppSettings.Font) -> Unit = {},
    val onRecentLimitChange: (Int) -> Unit = {},
    val onLockTimeoutChange: (Int) -> Unit = {},
    val onForgetDeviceUnlock: () -> Unit = {},
    val onAutofillChange: (Boolean) -> Unit = {},
)

/** What the change-master-key form can ask for. */
internal class MasterKeyActions(
    /** Opens the form. */
    val onStart: () -> Unit = {},
    /** Changes the key to what the form holds. */
    val onChange: () -> Unit = {},
    /** Stops the change under way. */
    val onCancel: () -> Unit = {},
    /** Closes the form. */
    val onDiscard: () -> Unit = {},
    val onPickKeyFile: () -> Unit = {},
    val onNewKeyFile: () -> Unit = {},
    /** Dismisses the note that the key changed. */
    val onChangedShown: () -> Unit = {},
)

@Composable
private fun ChangeMasterKeyScreen(change: MasterKeyChange, actions: MasterKeyActions) {
    // Leaving mid-change stops it if it still can; the form only closes once nothing is under way.
    val back = { if (change.busy) actions.onCancel() else actions.onDiscard() }
    BackHandler(onBack = back)
    NewCredentialsScreen(
        title = R.string.master_key_change,
        description = R.string.master_key_change_description,
        credentials = change.credentials,
        error = change.error,
        progress = change.progress,
        action = R.string.master_key_change,
        busyAction = R.string.master_key_changing,
        actionTag = TestTags.SAVE_MASTER_KEY,
        onBack = back,
        onAction = actions.onChange,
        onCancel = actions.onCancel,
        onPickKeyFile = actions.onPickKeyFile,
        onNewKeyFile = actions.onNewKeyFile,
    )
}

@Composable
private fun MoreOptionsButton(onChangeKey: (() -> Unit)?, onOpenSettings: () -> Unit, items: List<MenuItem> = emptyList()) {
    var open by remember { mutableStateOf(false) }
    Box {
        val label = stringResource(R.string.more_options)
        WithTooltip(label) {
            IconButton({ open = true }, shapes = IconButtonDefaults.shapes(), modifier = Modifier.testTag(TestTags.MORE_OPTIONS)) {
                Icon(painterResource(R.drawable.ic_more_vert), label)
            }
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            properties = PopupProperties(focusable = true, securePolicy = SecureFlagPolicy.SecureOn),
        ) {
            items.forEach { item ->
                DropdownMenuItem(
                    text = { Text(stringResource(item.label)) },
                    onClick = {
                        open = false
                        item.onClick()
                    },
                    modifier = Modifier.testTag(item.tag),
                )
            }
            if (onChangeKey != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.master_key_change)) },
                    onClick = {
                        open = false
                        onChangeKey()
                    },
                    modifier = Modifier.testTag(TestTags.CHANGE_MASTER_KEY),
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.settings)) },
                onClick = {
                    open = false
                    onOpenSettings()
                },
                modifier = Modifier.testTag(TestTags.OPEN_SETTINGS),
            )
        }
    }
}

/**
 * The entry list and the open entry, or with [bin] the recycle bin's: one pane at a time on phones,
 * side by side on wider windows. The open entry is the navigator's detail destination, which
 * survives configuration changes, and system back, predictive back included, returns from it to the
 * list. Entries in the bin can't be edited, only restored or deleted for good.
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
private fun DatabaseBrowser(state: BrowserState, fileName: String?, actions: BrowserActions, bin: Boolean) {
    val database = state.database
    val entries = if (bin) database.binned else database.entries
    val onLock = actions.onLock
    // The scaffold moves focus into the pane it navigates to. That helps keyboard users, but by
    // touch it would focus the search field, which opens the search as soon as the list appears.
    val touch = LocalInputModeManager.current.inputMode == InputMode.Touch
    val adaptive = calculatePaneScaffoldDirective(currentWindowAdaptiveInfoV2())
    val directive = remember(adaptive, touch) {
        with(adaptive) {
            PaneScaffoldDirective(
                maxHorizontalPartitions = maxHorizontalPartitions,
                horizontalPartitionSpacerSize = horizontalPartitionSpacerSize,
                maxVerticalPartitions = maxVerticalPartitions,
                verticalPartitionSpacerSize = verticalPartitionSpacerSize,
                defaultPanePreferredWidth = defaultPanePreferredWidth,
                defaultPanePreferredHeight = defaultPanePreferredHeight,
                excludedBounds = excludedBounds,
                shouldAutoFocusCurrentDestination = !touch,
            )
        }
    }
    // Entries are opened by their UUID, since a save can move them in the list.
    val navigator = rememberListDetailPaneScaffoldNavigator<String>(scaffoldDirective = directive)
    val scope = rememberCoroutineScope()
    val value = navigator.scaffoldValue
    val listShown = value[ListDetailPaneScaffoldRole.List] != PaneAdaptedValue.Hidden
    val detailShown = value[ListDetailPaneScaffoldRole.Detail] != PaneAdaptedValue.Hidden
    val open = navigator.currentDestination?.contentKey
    // Going back on a phone clears the destination at once, while the pane is still sliding away.
    var lastOpen by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(open) { if (open != null) lastOpen = open }
    val positions = remember(entries) {
        entries.withIndex().associate { (position, entry) -> keyOf(entry, position) to position }
    }
    // A saved entry opens once the list is back. Clearing it restarts this effect, so the navigation
    // runs in the screen's scope: in the effect's own, it would be cancelled mid-transition.
    val saved = state.savedEntry.takeIf { !bin }
    LaunchedEffect(saved) {
        if (saved == null) return@LaunchedEffect
        actions.onSavedEntryShown()
        if (saved != open && saved in positions) {
            scope.launch { navigator.navigateTo(ListDetailPaneScaffoldRole.Detail, saved) }
        }
    }
    // A deleted or restored entry closes, back to the list.
    LaunchedEffect(positions) {
        if (open != null && open !in positions) navigator.navigateBack()
    }
    val name = database.name.ifBlank { fileName ?: stringResource(R.string.open_database) }
    val adds = state.canEdit && !bin
    // Entries without a valid UUID can't be changed one by one, but emptying the bin removes them too.
    val binEmpty = entries.isEmpty() && database.binnedGroups.isEmpty()
    val empties = state.canEdit && bin && !binEmpty
    var confirmingEmpty by rememberSaveable { mutableStateOf(false) }
    // Once the bin is empty, the dialog has done its job.
    LaunchedEffect(binEmpty) { if (binEmpty) confirmingEmpty = false }
    // The group the list shows, inside the root group or the root group itself. In the bin, or for a
    // database whose root group has no valid UUID, every entry shows at once.
    val root = database.root
    val current = if (bin) null else database.group(state.browsing) ?: root
    val parent = current?.parent?.let { uuid -> database.groups.firstOrNull { it.uuid.contentEquals(uuid) } }
    val inSubgroup = current != null && current !== root && parent != null
    val goUp = { actions.groups.onBrowse(parent?.key?.takeIf { parent !== root }) }
    // Registered before the panes' own, so going back from an open entry still closes it first.
    BackHandler(enabled = inSubgroup) { goUp() }
    val groupRows = when {
        bin -> database.binnedGroups.map { group ->
            GroupRow(group.key, group.name, group.entries) { actions.groups.onOpen(DatabaseViewModel.GroupDialog.Binned(group)) }
        }
        current != null -> database.subgroups(current).map { group ->
            GroupRow(group.key, group.name, group.entries) { actions.groups.onBrowse(group.key) }
        }
        else -> emptyList()
    }
    val shownEntries = if (current != null) database.entriesIn(current) else entries.indices.toList()
    val menu = if (!state.canEdit || current == null) emptyList() else buildList {
        add(MenuItem(R.string.group_new, TestTags.NEW_GROUP) { actions.groups.onOpen(DatabaseViewModel.GroupDialog.Name(current)) })
        add(MenuItem(R.string.group_rename, TestTags.RENAME_GROUP) {
            actions.groups.onOpen(DatabaseViewModel.GroupDialog.Name(current, current))
        })
        if (inSubgroup) {
            add(MenuItem(R.string.group_move, TestTags.MOVE_GROUP) { actions.groups.onOpen(DatabaseViewModel.GroupDialog.Move(current)) })
            add(MenuItem(R.string.group_delete, TestTags.DELETE_GROUP) { actions.groups.onOpen(DatabaseViewModel.GroupDialog.Delete(current)) })
        }
    }
    NavigableListDetailPaneScaffold(
        navigator = navigator,
        listPane = {
            AnimatedPane {
                Scaffold(
                    topBar = {
                        val title = when {
                            bin -> stringResource(R.string.recycle_bin)
                            inSubgroup -> current.name
                            else -> name
                        }
                        // In the bin, the database it belongs to; in a group, the group it's in; and
                        // whether the database can be changed.
                        val subtitle = when {
                            bin -> name
                            !state.canEdit -> stringResource(R.string.database_read_only)
                            inSubgroup -> parent.path.ifBlank { name }
                            else -> null
                        }
                        val heading = @Composable { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        val back = @Composable {
                            BackButton(
                                when {
                                    bin -> { { actions.onShowBin(false) } }
                                    inSubgroup -> goUp
                                    else -> actions.onBack
                                },
                            )
                        }
                        val buttons: @Composable RowScope.() -> Unit = {
                            if (!bin && database.showsRecycleBin) RecycleBinButton { actions.onShowBin(true) }
                            if (empties) {
                                TextButton(
                                    { confirmingEmpty = true },
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier.testTag(TestTags.EMPTY_BIN),
                                ) { Text(stringResource(R.string.recycle_bin_empty_action)) }
                            }
                            LockButton(onLock)
                            if (!bin) MoreOptionsButton(actions.onChangeKey.takeIf { state.canEdit }, actions.onOpenSettings, menu)
                        }
                        if (subtitle == null) {
                            TopAppBar(title = heading, navigationIcon = back, actions = buttons)
                        } else {
                            TopAppBar(
                                title = heading,
                                subtitle = { Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                navigationIcon = back,
                                actions = buttons,
                            )
                        }
                    },
                    floatingActionButton = {
                        if (adds) {
                            val label = stringResource(R.string.entry_new)
                            ExtendedFloatingActionButton(
                                onClick = actions.onNewEntry,
                                modifier = Modifier.testTag(TestTags.NEW_ENTRY),
                                icon = { Icon(painterResource(R.drawable.ic_add), contentDescription = null) },
                                text = { Text(label) },
                            )
                        }
                    },
                ) { padding ->
                    EntryList(
                        entries,
                        groups = groupRows,
                        shown = shownEntries,
                        // In the bin, each entry names the group a restore puts it in.
                        showGroup = bin || current == null,
                        empty = if (bin) R.string.recycle_bin_empty else R.string.database_empty,
                        query = state.query,
                        // Beside the details, the list shows which entry they belong to.
                        selection = if (detailShown) Selection(open?.let(positions::get)) else null,
                        onOpen = { position ->
                            // With a one-time password waiting, choosing an entry opens its form with it added,
                            // or asks first when the entry has one of its own that it would replace.
                            if (actions.pendingOtp != null && !bin) actions.onEditEntry(position)
                            else {
                                val key = keyOf(entries[position], position)
                                scope.launch { navigator.navigateTo(ListDetailPaneScaffoldRole.Detail, key) }
                            }
                        },
                        banner = actions.pendingOtp.takeIf { !bin }?.let { label ->
                            { PendingOtpBanner(label, R.string.otp_pending_choose_entry, actions.onCancelOtp, Modifier.padding(horizontal = 16.dp)) }
                        },
                        // Beside the details, results drop down under the bar; alone, they fill the window.
                        docked = listShown && detailShown,
                        // Room for the last entry to scroll clear of the navigation bar, and of the
                        // new-entry button, which sits 16dp above it.
                        bottomPadding = padding.calculateBottomPadding() + if (adds) 88.dp else 16.dp,
                        modifier = Modifier.padding(padding.withoutBottom()).consumeWindowInsets(padding).imePadding(),
                    )
                }
            }
        },
        detailPane = {
            AnimatedPane {
                val shown = open ?: lastOpen.takeIf { !detailShown }
                val position = shown?.let(positions::get)
                val entry = position?.let(entries::getOrNull)
                if (shown == null || position == null || entry == null) {
                    // With nothing to choose, the list beside it already says it's empty.
                    if (entries.isNotEmpty() || groupRows.isNotEmpty()) Placeholder(R.string.database_no_entry_open)
                } else {
                    // Keyed so a newly opened entry starts with its hidden fields hidden.
                    key(shown) {
                        var confirmingDelete by rememberSaveable { mutableStateOf(false) }
                        var confirmingRestore by rememberSaveable { mutableStateOf(false) }
                        // The attachment whose removal is being confirmed, by name.
                        var confirmingRemoval by rememberSaveable { mutableStateOf<String?>(null) }
                        // Once it's gone, the dialog has done its job.
                        LaunchedEffect(entry.attachments) {
                            if (entry.attachments.none { it.name == confirmingRemoval }) confirmingRemoval = null
                        }
                        val changeable = state.canEdit && entry.uuid != null
                        val entryKey = entry.key
                        EntryDetails(
                            entry,
                            onBack = if (listShown) null else { { scope.launch { navigator.navigateBack() } } },
                            onLock = if (listShown) null else onLock,
                            onEdit = if (changeable && !bin) { { actions.onEditEntry(position) } } else null,
                            onRestore = if (changeable && bin) { { confirmingRestore = true } } else null,
                            onDelete = if (changeable) { { confirmingDelete = true } } else null,
                            deleteLabel = if (bin) R.string.entry_delete_forever_action else R.string.entry_delete_action,
                            onNextOtp = if (changeable && !bin) { { actions.onNextOtp(position) } } else null,
                            changing = state.changing,
                            // A delete, restore or removal shows its own error in its dialog.
                            changeError = state.changeError.takeIf { !confirmingDelete && !confirmingRestore && confirmingRemoval == null },
                            attachments = AttachmentsState(
                                list = entry.attachments,
                                loading = state.loadingAttachment,
                                onOpen = entryKey?.let { key -> { name: String -> actions.attachments.onOpen(key, name, null) } },
                                onSave = entryKey?.let { key -> { name: String -> actions.attachments.onSave(key, name, null) } },
                                onAdd = if (changeable && !bin && entryKey != null) { { actions.attachments.onAdd(entryKey) } } else null,
                                onRemove = if (changeable && !bin) { { name: String -> confirmingRemoval = name } } else null,
                            ),
                            onHistory = entryKey?.takeIf { entry.history > 0 }?.let { key -> { actions.onOpenHistory(key) } },
                        )
                        val title = titleOf(entry)
                        val dismiss = {
                            confirmingDelete = false
                            confirmingRestore = false
                            confirmingRemoval = null
                            actions.onDismissChange()
                        }
                        val removing = confirmingRemoval
                        if (removing != null && entryKey != null) {
                            ChangeDialog(
                                title = R.string.attachment_remove_title,
                                message = stringResource(R.string.attachment_remove_message, removing),
                                confirm = R.string.attachment_remove_confirm,
                                progress = R.string.attachment_removing,
                                confirmTag = TestTags.CONFIRM_REMOVE_ATTACHMENT,
                                busy = state.changing,
                                error = state.changeError,
                                onConfirm = { actions.attachments.onRemove(entryKey, removing) },
                                onDismiss = dismiss,
                            )
                        }
                        if (confirmingDelete) {
                            // From the bin, or with the bin turned off, an entry is deleted for good.
                            val toBin = !bin && database.recycleBin
                            ChangeDialog(
                                title = R.string.entry_delete_title,
                                message = stringResource(if (toBin) R.string.entry_delete_to_bin else R.string.entry_delete_for_good, title),
                                confirm = R.string.entry_delete,
                                progress = R.string.entry_deleting,
                                confirmTag = TestTags.CONFIRM_DELETE,
                                busy = state.changing,
                                error = state.changeError,
                                onConfirm = { actions.onDeleteEntry(position, bin) },
                                onDismiss = dismiss,
                            )
                        }
                        if (confirmingRestore) {
                            ChangeDialog(
                                title = R.string.entry_restore_title,
                                message = if (entry.group.isEmpty()) stringResource(R.string.entry_restore_to_root, title)
                                else stringResource(R.string.entry_restore_to_group, title, entry.group),
                                confirm = R.string.entry_restore,
                                progress = R.string.entry_restoring,
                                confirmTag = TestTags.CONFIRM_RESTORE,
                                busy = state.changing,
                                error = state.changeError,
                                onConfirm = { actions.onRestoreEntry(position) },
                                onDismiss = dismiss,
                            )
                        }
                    }
                }
            }
        },
    )
    state.groupDialog?.let { GroupDialogs(it, database, state.changing, state.changeError, actions.groups) }
    if (confirmingEmpty && empties) {
        ChangeDialog(
            title = R.string.recycle_bin_empty_title,
            message = if (entries.isEmpty()) stringResource(R.string.recycle_bin_empty_groups_message)
            else pluralStringResource(R.plurals.recycle_bin_empty_message, entries.size, entries.size),
            confirm = R.string.recycle_bin_empty_action,
            progress = R.string.recycle_bin_emptying,
            confirmTag = TestTags.CONFIRM_EMPTY_BIN,
            busy = state.changing,
            error = state.changeError,
            onConfirm = actions.onEmptyBin,
            onDismiss = {
                confirmingEmpty = false
                actions.onDismissChange()
            },
        )
    }
}

/** Which entry the list marks as open, when the details are beside it. */
private class Selection(val position: Int?)

/** A group the list shows above its entries, which [onClick] opens. */
private class GroupRow(val key: String, val name: String, val entries: Int, val onClick: () -> Unit)

/**
 * A scaffold's padding without its bottom. Lists take that as content padding instead, so they
 * scroll under the transparent navigation bar rather than stopping above it.
 */
@Composable
internal fun PaddingValues.withoutBottom(): PaddingValues {
    val direction = LocalLayoutDirection.current
    return PaddingValues(start = calculateStartPadding(direction), top = calculateTopPadding(), end = calculateEndPadding(direction))
}

/**
 * The widest an entry's details and its past versions get: about as wide as the details pane beside
 * the list. A window wider than that, such as a tablet's when they fill it, centres them.
 */
private val DETAILS_MAX_WIDTH = 840.dp

/**
 * The padding at each side of a list [width] wide that keeps its content at most [DETAILS_MAX_WIDTH]
 * and centred, and 16dp from the edges when narrower. The list itself still fills the width, so it
 * scrolls from anywhere across it.
 */
internal fun detailsSidePadding(width: Dp): Dp = maxOf(16.dp, (width - DETAILS_MAX_WIDTH) / 2)

/**
 * How far in a large app bar's title moves to start where a scaffold [width] wide puts its content:
 * at most [contentWidth] wide, centred, and 16dp from the edges when narrower. The bar shows its
 * title twice, large and collapsed, so [collapsedFraction] takes the indent away as it collapses and
 * the collapsed title sits by the back button.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun largeTitleIndent(width: Dp, contentWidth: Dp, collapsedFraction: Float): Dp {
    val direction = LocalLayoutDirection.current
    val content = ScaffoldDefaults.contentWindowInsets.asPaddingValues()
    val start = content.calculateStartPadding(direction)
    val room = width - start - content.calculateEndPadding(direction) - 32.dp
    val contentStart = start + 16.dp + maxOf(0.dp, (room - contentWidth) / 2)
    val titleStart = TopAppBarDefaults.windowInsets.asPaddingValues().calculateStartPadding(direction) + 16.dp
    return maxOf(0.dp, contentStart - titleStart) * (1 - collapsedFraction)
}

/** How the navigator names an entry: its UUID, or its place for the rare entry without one. */
private fun keyOf(entry: DatabaseEntry, position: Int): String = entry.key ?: "#$position"

/**
 * List keys for [names], which KeePass keeps unique within an entry but a file written elsewhere may
 * repeat: a repeat gets its count added, since a list with two equal keys stops the app.
 */
internal fun uniqueKeys(names: List<String>): List<String> {
    val seen = HashMap<String, Int>()
    return names.map { name ->
        val count = seen.merge(name, 1, Int::plus)!!
        if (count == 1) "field:$name" else "field:$name#$count"
    }
}

@Composable
internal fun Placeholder(text: Int, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(
            stringResource(text),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun UnlockForm(
    state: UnlockState,
    fileName: String?,
    onUnlock: () -> Unit,
    onCancel: () -> Unit,
    onPickKeyFile: () -> Unit,
    onRemoveKeyFile: () -> Unit,
    onUsePasswordChange: (Boolean) -> Unit,
    onUseYubiKeyChange: (Boolean) -> Unit,
    onRememberDeviceChange: (Boolean) -> Unit,
    onDeviceUnlock: () -> Unit,
    modifier: Modifier,
) {
    val progress = state.progress
    val unlocking = progress != null
    BoxWithConstraints(modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight)
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 464.dp).fillMaxWidth()) {
                if (!fileName.isNullOrBlank()) {
                    Text(
                        fileName,
                        Modifier.semantics { heading() },
                        style = MaterialTheme.typography.headlineMedium,
                        maxLines = 2,
                        overflow = TextOverflow.MiddleEllipsis,
                    )
                }
                if (state.offersPassword) {
                    CheckboxRow(R.string.database_use_password, state.usePassword, !unlocking, onUsePasswordChange)
                }
                if (state.showsPassword) PasswordField(state.password, enabled = !unlocking, onUnlock)
                KeyFileChoice(state.keyName, state.hasKeyFile, enabled = !unlocking, onPickKeyFile, onRemoveKeyFile)
                CheckboxRow(R.string.database_use_yubikey, state.useYubiKey, !unlocking, onUseYubiKeyChange)
                if (state.device.offered) {
                    CheckboxRow(
                        R.string.device_unlock_remember,
                        state.device.remember,
                        !unlocking,
                        onRememberDeviceChange,
                        Modifier.testTag(TestTags.REMEMBER_DEVICE),
                    )
                }
                state.error?.let {
                    Text(
                        stringResource(it),
                        Modifier.padding(top = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                MediumButton(
                    onClick = onUnlock,
                    text = stringResource(if (unlocking) R.string.database_unlocking else R.string.unlock_database),
                    modifier = Modifier.fillMaxWidth().padding(top = 16.dp).testTag(TestTags.UNLOCK),
                    enabled = !unlocking,
                )
                if (state.device.saved) {
                    OutlinedButton(
                        onClick = onDeviceUnlock,
                        shapes = ButtonDefaults.shapes(),
                        enabled = !unlocking,
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag(TestTags.DEVICE_UNLOCK),
                    ) { Text(stringResource(R.string.device_unlock_action)) }
                }
                // Below the buttons, so nothing the user just tapped moves when it appears.
                if (progress != null) TaskProgress(progress, onCancel)
            }
        }
    }
}

@Composable
private fun PasswordField(password: TextFieldState, enabled: Boolean, onUnlock: () -> Unit) {
    var visible by rememberSaveable { mutableStateOf(false) }
    OutlinedSecureTextField(
        state = password,
        enabled = enabled,
        label = { Text(stringResource(R.string.database_password)) },
        textObfuscationMode = if (visible) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
        trailingIcon = {
            IconToggleButton(
                checked = visible,
                onCheckedChange = { visible = it },
                shapes = IconButtonDefaults.toggleableShapes(),
                enabled = enabled,
            ) {
                Icon(
                    painterResource(if (visible) R.drawable.ic_visibility_off else R.drawable.ic_visibility),
                    stringResource(if (visible) R.string.database_hide_password else R.string.database_show_password),
                )
            }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        onKeyboardAction = { onUnlock() },
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp).testTag(TestTags.PASSWORD),
    )
}

/** A slow step under way, such as unlocking or creating a database, with a way to cancel it. */
@Composable
internal fun TaskProgress(progress: DatabaseViewModel.Progress, onCancel: () -> Unit) {
    val status = stringResource(progress.status)
    Column(Modifier.fillMaxWidth().padding(top = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                status,
                Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            progress.percent?.let {
                // The indicator announces the value, so this is only for sighted users.
                Text(
                    stringResource(R.string.database_unlock_percent, it),
                    Modifier.padding(start = 12.dp).clearAndSetSemantics { },
                    style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                )
            }
        }
        val indicator = Modifier.fillMaxWidth().padding(top = 8.dp).semantics { contentDescription = status }
        val percent = progress.percent
        if (percent == null) LinearWavyProgressIndicator(indicator)
        else LinearWavyProgressIndicator(progress = { percent / 100f }, modifier = indicator)
        TextButton(onCancel, shapes = ButtonDefaults.shapes(), modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp)) {
            Text(stringResource(R.string.database_unlock_cancel))
        }
    }
}

/**
 * Every entry, under a search bar. Tapping the bar opens the search view, whose results narrow as
 * the user types; choosing one opens it and closes the search.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EntryList(
    entries: List<DatabaseEntry>,
    /** Groups listed before the entries, and the positions of the entries listed. */
    groups: List<GroupRow>,
    shown: List<Int>,
    /** Whether each entry names its group. */
    showGroup: Boolean,
    /** Shown above the list, under the search bar. */
    banner: (@Composable () -> Unit)? = null,
    empty: Int,
    query: TextFieldState,
    selection: Selection?,
    onOpen: (Int) -> Unit,
    docked: Boolean,
    bottomPadding: Dp,
    modifier: Modifier,
) {
    if (entries.isEmpty() && groups.isEmpty()) {
        Column(modifier.fillMaxSize()) {
            banner?.invoke()
            Placeholder(empty)
        }
        return
    }
    val search = rememberSearchBarState()
    val scope = rememberCoroutineScope()
    val open = { position: Int ->
        scope.launch { search.animateToCollapsed() }
        onOpen(position)
    }
    // Each search starts afresh, so the bar never shows a query the list behind it ignores.
    LaunchedEffect(search.currentValue) {
        if (search.currentValue == SearchBarValue.Collapsed) query.clearText()
    }
    // The docked results have a fixed width of their own; matching the bar keeps them one shape.
    var barWidth by remember { mutableStateOf(Dp.Unspecified) }
    val density = LocalDensity.current
    Column(modifier.fillMaxSize()) {
        SearchBar(
            state = search,
            inputField = { SearchField(query, search, Modifier.testTag(TestTags.SEARCH)) },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .onSizeChanged { barWidth = with(density) { it.width.toDp() } },
        )
        banner?.invoke()
        if (groups.isEmpty() && shown.isEmpty()) Placeholder(R.string.group_empty)
        else EntryItems(entries, shown, selection, open, bottomPadding = bottomPadding, groups = groups, showGroup = showGroup)
    }
    val field = @Composable { SearchField(query, search, Modifier.testTag(TestTags.SEARCH_INPUT)) }
    // Both open in a window of their own, which needs the screen's screenshot protection.
    if (docked) {
        ExpandedDockedSearchBar(
            state = search,
            inputField = field,
            modifier = if (barWidth == Dp.Unspecified) Modifier else Modifier.width(barWidth),
            properties = PopupProperties(focusable = true, clippingEnabled = false, securePolicy = SecureFlagPolicy.SecureOn),
        ) { SearchResults(query.text.toString(), entries, selection, open, bottomInset = 0.dp) }
    } else {
        ExpandedFullScreenSearchBar(
            state = search,
            inputField = field,
            // The results take the bottom inset themselves, to scroll under the navigation bar.
            windowInsets = { WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top) },
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        ) {
            // The keyboard's height when it's open, which includes the navigation bar.
            val inset = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom).asPaddingValues().calculateBottomPadding()
            SearchResults(query.text.toString(), entries, selection, open, bottomInset = inset)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchField(query: TextFieldState, search: SearchBarState, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    SearchBarDefaults.InputField(
        textFieldState = query,
        searchBarState = search,
        // Results already follow the query, so searching only makes room for them.
        onSearch = { keyboard?.hide() },
        modifier = modifier,
        placeholder = { Text(stringResource(R.string.database_search)) },
        leadingIcon = {
            if (search.currentValue == SearchBarValue.Expanded) {
                BackButton { scope.launch { search.animateToCollapsed() } }
            } else {
                Icon(painterResource(R.drawable.ic_search), contentDescription = null)
            }
        },
        trailingIcon = if (query.text.isEmpty()) null else {
            {
                IconButton({ query.clearText() }, shapes = IconButtonDefaults.shapes()) {
                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.database_clear_search))
                }
            }
        },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
    )
}

@Composable
private fun SearchResults(
    query: String,
    entries: List<DatabaseEntry>,
    selection: Selection?,
    onOpen: (Int) -> Unit,
    bottomInset: Dp,
) {
    val index = remember(entries) { entries.map(::searchTextOf) }
    val words = query.lowercase().split(' ').filter(String::isNotBlank)
    // Every word has to appear somewhere in the entry, in any order. Positions map to entries, so
    // results keep the database's order.
    val visible = remember(entries, words) {
        entries.indices.filter { entry -> words.all { index[entry].contains(it) } }
    }
    // Centred in the space the keyboard leaves, not behind it.
    if (visible.isEmpty()) Placeholder(R.string.database_no_matches, Modifier.padding(bottom = bottomInset))
    else EntryItems(entries, visible, selection, onOpen, Modifier.testTag(TestTags.SEARCH_RESULTS), bottomInset + 16.dp)
}

@Composable
private fun EntryItems(
    entries: List<DatabaseEntry>,
    positions: List<Int>,
    selection: Selection?,
    onOpen: (Int) -> Unit,
    modifier: Modifier = Modifier,
    bottomPadding: Dp = 16.dp,
    groups: List<GroupRow> = emptyList(),
    showGroup: Boolean = true,
) {
    val count = groups.size + positions.size
    val now = rememberNow(remember(entries) { entries.mapNotNullTo(HashSet()) { it.expires } })
    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
    ) {
        itemsIndexed(groups, key = { _, group -> "group:${group.key}" }) { index, group ->
            SegmentedListItem(
                onClick = group.onClick,
                shapes = ListItemDefaults.segmentedShapes(index, count),
                colors = segmentedListColors(),
                leadingContent = { Icon(painterResource(R.drawable.ic_folder), contentDescription = null) },
                supportingContent = { Text(pluralStringResource(R.plurals.group_entries, group.entries, group.entries)) },
                modifier = Modifier.testTag(TestTags.groupRow(group.name)),
            ) { Text(group.name, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        itemsIndexed(positions, key = { _, position -> position }) { index, position ->
            val entry = entries[position]
            val open = { onOpen(position) }
            val shapes = ListItemDefaults.segmentedShapes(groups.size + index, count)
            val group = entry.group.takeIf { showGroup && it.isNotEmpty() }
            // An expired entry says so in words, which TalkBack reads, as well as by its struck-out title.
            val expired = entry.expired(now)
            val supporting: (@Composable () -> Unit)? = when {
                expired -> {
                    {
                        Text(
                            group?.let { stringResource(R.string.expiry_expired_in, it) } ?: stringResource(R.string.expiry_expired),
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                group != null -> { { Text(group, maxLines = 1, overflow = TextOverflow.Ellipsis) } }
                else -> null
            }
            val title = @Composable {
                Text(
                    titleOf(entry),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textDecoration = if (expired) TextDecoration.LineThrough else null,
                )
            }
            // Only a list beside the details is a selection; alone, its items just open.
            if (selection == null) {
                SegmentedListItem(
                    onClick = open,
                    shapes = shapes,
                    colors = segmentedListColors(),
                    supportingContent = supporting,
                    content = title,
                )
            } else {
                SegmentedListItem(
                    selected = position == selection.position,
                    onClick = open,
                    shapes = shapes,
                    colors = segmentedListColors(),
                    supportingContent = supporting,
                    content = title,
                )
            }
        }
    }
}

/**
 * An open entry. In a pane rather than a dialog, it has room for long notes and many custom fields,
 * and it stays inside the activity's window, so the screenshot protection covers it.
 * [onBack] and [onLock] are given when the details fill the window and the list's bar is gone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EntryDetails(
    entry: DatabaseEntry,
    onBack: (() -> Unit)?,
    onLock: (() -> Unit)?,
    onEdit: (() -> Unit)?,
    onRestore: (() -> Unit)?,
    onDelete: (() -> Unit)?,
    deleteLabel: Int,
    /** Moves a counter-based one-time password on to its next code, when the entry can be changed. */
    onNextOtp: (() -> Unit)? = null,
    changing: Boolean = false,
    changeError: Int? = null,
    attachments: AttachmentsState = AttachmentsState(entry.attachments),
    /** Shows the entry's past versions, when it has some. */
    onHistory: (() -> Unit)? = null,
    /** Under the title: the group by default, or what a past version is. */
    subtitle: String? = entry.group.ifEmpty { null },
    restoreLabel: Int = R.string.entry_restore_action,
) {
    // The one-time password, if the entry has one KeeBerry can read, shows as a live code in place
    // of the fields that store it, right after the password.
    val otp = remember(entry) { Otp.fromEntry(entry.fields) }
    DisposableEffect(otp) { onDispose { otp?.clear() } }
    // Standard fields first in the order KeePass shows them, then custom fields as stored.
    // The title is the bar's; another field named Title, which KeePass wouldn't keep, still shows.
    val fields = remember(entry, otp) {
        val title = entry.fields.firstOrNull { it.name == "Title" }
        entry.fields.filter { it !== title && !Otp.showsAsCode(otp, it.name) }
            .sortedBy { field -> STANDARD_FIELDS.indexOf(field.name).let { if (it < 0) STANDARD_FIELDS.size else it } }
    }
    val keys = remember(fields) { uniqueKeys(fields.map { it.name }) }
    val otpAt = fields.indexOfFirst { it.name == "Password" }.let { if (it < 0) 0 else it + 1 }
    val expires = entry.expires
    val count = fields.size + (if (otp != null) 1 else 0) + (if (expires != null) 1 else 0)
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = maxWidth
        Scaffold(
            Modifier.nestedScroll(scroll.nestedScrollConnection),
            topBar = {
                MediumFlexibleTopAppBar(
                    title = {
                        val indent = largeTitleIndent(width, DETAILS_MAX_WIDTH, scroll.state.collapsedFraction)
                        Text(titleOf(entry), Modifier.padding(start = indent), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    },
                    subtitle = subtitle?.let { text ->
                        {
                            val indent = largeTitleIndent(width, DETAILS_MAX_WIDTH, scroll.state.collapsedFraction)
                            Text(text, Modifier.padding(start = indent), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    },
                    navigationIcon = { onBack?.let { BackButton(it) } },
                    actions = {
                        onEdit?.let {
                            val edit = stringResource(R.string.entry_edit_action)
                            WithTooltip(edit) {
                                IconButton(it, shapes = IconButtonDefaults.shapes(), modifier = Modifier.testTag(TestTags.EDIT_ENTRY)) {
                                    Icon(painterResource(R.drawable.ic_edit), edit)
                                }
                            }
                        }
                        onRestore?.let {
                            val restore = stringResource(restoreLabel)
                            WithTooltip(restore) {
                                IconButton(it, shapes = IconButtonDefaults.shapes(), modifier = Modifier.testTag(TestTags.RESTORE_ENTRY)) {
                                    Icon(painterResource(R.drawable.ic_restore), restore)
                                }
                            }
                        }
                        onDelete?.let {
                            val delete = stringResource(deleteLabel)
                            WithTooltip(delete) {
                                IconButton(it, shapes = IconButtonDefaults.shapes(), modifier = Modifier.testTag(TestTags.DELETE_ENTRY)) {
                                    Icon(painterResource(R.drawable.ic_delete), delete)
                                }
                            }
                        }
                        onLock?.let { LockButton(it) }
                    },
                    scrollBehavior = scroll,
                )
            },
        ) { padding ->
            val direction = LocalLayoutDirection.current
            val side = detailsSidePadding(width - padding.calculateStartPadding(direction) - padding.calculateEndPadding(direction))
            LazyColumn(
                Modifier.fillMaxSize().padding(padding.withoutBottom()).consumeWindowInsets(padding).testTag(TestTags.ENTRY_DETAILS),
                contentPadding = PaddingValues(start = side, top = 8.dp, end = side, bottom = padding.calculateBottomPadding() + 16.dp),
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) {
                itemsIndexed(fields.take(otpAt), key = { index, _ -> keys[index] }) { index, field ->
                    FieldItem(field, ListItemDefaults.segmentedShapes(index, count))
                }
                if (otp != null) {
                    item(key = "otp code") {
                        OtpItem(otp, ListItemDefaults.segmentedShapes(otpAt, count), onNextOtp, changing, changeError.takeIf { onNextOtp != null })
                    }
                }
                itemsIndexed(fields.drop(otpAt), key = { index, _ -> keys[otpAt + index] }) { index, field ->
                    val at = otpAt + index + if (otp != null) 1 else 0
                    FieldItem(field, ListItemDefaults.segmentedShapes(at, count))
                }
                if (expires != null) item(key = "expiry") { ExpiryItem(expires, ListItemDefaults.segmentedShapes(count - 1, count)) }
                attachmentItems(attachments, changing)
                onHistory?.let { historyItem(entry.history, it) }
            }
        }
    }
}

/** When the entry expires, or that it has, which shows in the error colour. */
@Composable
private fun ExpiryItem(expires: Long, shapes: ListItemShapes) {
    val expired = expires <= rememberNow(remember(expires) { setOf(expires) })
    val color = if (expired) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    SegmentedListItem(
        shapes = shapes,
        colors = segmentedListColors(),
        modifier = Modifier.testTag(TestTags.ENTRY_EXPIRY),
        leadingContent = { Icon(painterResource(R.drawable.ic_event), contentDescription = null, tint = color) },
        overlineContent = {
            Text(stringResource(if (expired) R.string.expiry_expired else R.string.expiry_expires), color = color)
        },
    ) { Text(dateTimeText(expires)) }
}

/** The entry's history: how many past versions it has, which [onOpen] shows. */
private fun LazyListScope.historyItem(count: Int, onOpen: () -> Unit) {
    item(key = "history heading") { SectionHeading(R.string.history) }
    item(key = "history") {
        SegmentedListItem(
            onClick = onOpen,
            shapes = ListItemDefaults.segmentedShapes(0, 1),
            colors = segmentedListColors(),
            modifier = Modifier.testTag(TestTags.OPEN_HISTORY),
            leadingContent = { Icon(painterResource(R.drawable.ic_history), contentDescription = null) },
            trailingContent = { Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null) },
            supportingContent = { Text(pluralStringResource(R.plurals.history_versions, count, count)) },
        ) { Text(stringResource(R.string.history_open)) }
    }
}

/** A heading over a section of an entry's details. */
@Composable
private fun SectionHeading(text: Int) {
    Text(
        stringResource(text),
        Modifier.padding(start = 16.dp, top = 24.dp, bottom = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
}

/**
 * An entry's attachments and what can be done with them: [onOpen] and [onSave] for an entry with a
 * UUID, [onAdd] and [onRemove] when it can be changed too.
 */
internal class AttachmentsState(
    val list: List<DatabaseAttachment>,
    /** Whether one is being read, to be opened or saved. */
    val loading: Boolean = false,
    val onOpen: ((String) -> Unit)? = null,
    val onSave: ((String) -> Unit)? = null,
    val onAdd: (() -> Unit)? = null,
    val onRemove: ((String) -> Unit)? = null,
)

/** The attachments section of an entry's details, shown when it has some or can have some added. */
private fun LazyListScope.attachmentItems(state: AttachmentsState, changing: Boolean) {
    val list = state.list
    val onAdd = state.onAdd
    if (list.isEmpty() && onAdd == null) return
    item(key = "attachments heading") { SectionHeading(R.string.attachments) }
    val keys = uniqueKeys(list.map { it.name })
    itemsIndexed(list, key = { index, _ -> "attachment " + keys[index] }) { index, attachment ->
        AttachmentItem(attachment, ListItemDefaults.segmentedShapes(index, list.size), state)
    }
    if (state.loading) {
        item(key = "attachment loading") {
            val status = stringResource(R.string.attachment_loading)
            LinearWavyProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp).semantics { contentDescription = status })
        }
    }
    if (onAdd != null) {
        item(key = "add attachment") {
            OutlinedButton(
                onAdd,
                enabled = !changing,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.padding(top = 12.dp).testTag(TestTags.ADD_ATTACHMENT),
            ) {
                Icon(painterResource(R.drawable.ic_attach), contentDescription = null, Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                Text(stringResource(if (changing) R.string.attachment_adding else R.string.attachment_add))
            }
        }
    }
}

@Composable
private fun AttachmentItem(attachment: DatabaseAttachment, shapes: ListItemShapes, state: AttachmentsState) {
    val context = LocalContext.current
    val name = attachment.name
    val trailing: @Composable () -> Unit = {
        Row {
            state.onSave?.let { onSave ->
                val save = stringResource(R.string.attachment_save, name)
                WithTooltip(save) {
                    IconButton({ onSave(name) }, enabled = !state.loading, shapes = IconButtonDefaults.shapes()) {
                        Icon(painterResource(R.drawable.ic_download), save)
                    }
                }
            }
            state.onRemove?.let { onRemove ->
                val remove = stringResource(R.string.attachment_remove, name)
                WithTooltip(remove) {
                    IconButton(
                        { onRemove(name) },
                        shapes = IconButtonDefaults.shapes(),
                        modifier = Modifier.testTag(TestTags.removeAttachment(name)),
                    ) { Icon(painterResource(R.drawable.ic_delete), remove) }
                }
            }
        }
    }
    val supporting: (@Composable () -> Unit)? = attachment.size?.let { size -> { Text(Formatter.formatShortFileSize(context, size)) } }
    val leading: @Composable () -> Unit = { Icon(painterResource(R.drawable.ic_attach), contentDescription = null) }
    val title: @Composable () -> Unit = { Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis) }
    val onOpen = state.onOpen
    if (onOpen == null) {
        SegmentedListItem(
            shapes = shapes, colors = segmentedListColors(), leadingContent = leading, trailingContent = trailing,
            supportingContent = supporting, content = title,
        )
    } else {
        val open = stringResource(R.string.attachment_open, name)
        SegmentedListItem(
            onClick = { if (!state.loading) onOpen(name) },
            shapes = shapes,
            colors = segmentedListColors(),
            modifier = Modifier.testTag(TestTags.attachment(name)).semantics { onClick(label = open, action = null) },
            leadingContent = leading,
            trailingContent = trailing,
            supportingContent = supporting,
            content = title,
        )
    }
}

/**
 * Confirms deleting or restoring an entry and stays open while it runs, showing why it failed if it
 * does. Once the entry has left the list, the details close and the dialog with them.
 */
@Composable
internal fun ChangeDialog(
    title: Int,
    message: String,
    confirm: Int,
    progress: Int,
    confirmTag: String,
    busy: Boolean,
    error: Int?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(title)) },
        text = {
            Column {
                Text(message)
                if (busy) {
                    val status = stringResource(progress)
                    LinearWavyProgressIndicator(Modifier.fillMaxWidth().padding(top = 16.dp).semantics { contentDescription = status })
                }
                error?.let {
                    Text(
                        stringResource(it),
                        Modifier.padding(top = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onConfirm,
                enabled = !busy,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.testTag(confirmTag),
            ) { Text(stringResource(if (busy) progress else confirm)) }
        },
        dismissButton = {
            TextButton(onDismiss, enabled = !busy, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.cancel)) }
        },
        // A dialog has a window of its own, which needs the screen's screenshot protection.
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
    )
}

@Composable
private fun FieldItem(field: DatabaseField, shapes: ListItemShapes) {
    val context = LocalContext.current
    val label = labelOf(field.name)
    // Each hidden field is revealed on its own, so showing one secret doesn't expose the rest.
    var revealed by rememberSaveable { mutableStateOf(false) }
    SegmentedListItem(
        shapes = shapes,
        colors = segmentedListColors(),
        overlineContent = { Text(label) },
        trailingContent = {
            Row {
                if (field.sensitive) {
                    val toggle = stringResource(if (revealed) R.string.database_hide_field else R.string.database_show_field, label)
                    WithTooltip(toggle) {
                        IconToggleButton(revealed, { revealed = it }, shapes = IconButtonDefaults.toggleableShapes()) {
                            Icon(painterResource(if (revealed) R.drawable.ic_visibility_off else R.drawable.ic_visibility), toggle)
                        }
                    }
                }
                val copy = stringResource(R.string.database_copy_field, label)
                WithTooltip(copy) {
                    // Copying a hidden field doesn't reveal it on screen.
                    IconButton({ DatabaseClipboard.copy(context, label, field.text(), field.sensitive) }, shapes = IconButtonDefaults.shapes()) {
                        Icon(painterResource(R.drawable.ic_copy), copy)
                    }
                }
            }
        },
    ) {
        when {
            field.sensitive && !revealed -> {
                val hidden = stringResource(R.string.database_hidden)
                Text(stringResource(R.string.database_hidden_value), Modifier.clearAndSetSemantics { contentDescription = hidden })
            }
            // Text selection would copy without the sensitive flag or the timed clear, so secrets
            // go to the clipboard only through the copy button.
            field.sensitive -> Text(displayValue(field))
            else -> SelectionContainer { Text(displayValue(field)) }
        }
    }
}

/** Names an icon-only button for sighted users, as its content description does for TalkBack. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WithTooltip(text: String, content: @Composable () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(text) } },
        state = rememberTooltipState(),
        content = content,
    )
}

@Composable
private fun displayValue(field: DatabaseField): String {
    val value = field.text()
    return if (value.length > 16_384) stringResource(R.string.database_truncated_field, value.take(16_384)) else value
}

@Composable
internal fun titleOf(entry: DatabaseEntry): String =
    entry.title.take(256).ifBlank { stringResource(R.string.database_untitled_entry) }

@Composable
private fun labelOf(name: String): String = when (name) {
    "UserName" -> stringResource(R.string.field_username)
    "Password" -> stringResource(R.string.field_password)
    "URL" -> stringResource(R.string.field_url)
    "Notes" -> stringResource(R.string.field_notes)
    else -> name
}

/** What a search matches: the title, group and visible standard fields, never protected ones. */
internal fun searchTextOf(entry: DatabaseEntry): String = buildString {
    append(entry.title).append('\n').append(entry.group)
    for (field in entry.fields) {
        if (!field.sensitive && field.name in SEARCHED_FIELDS) append('\n').append(field.text().take(4096))
    }
}.lowercase()

private val STANDARD_FIELDS = listOf("UserName", "Password", "URL", "Notes")
private val SEARCHED_FIELDS = setOf("UserName", "URL", "Notes")

private fun previewUnlock(
    hasKeyFile: Boolean = false,
    useYubiKey: Boolean = false,
    error: Int? = null,
    progress: DatabaseViewModel.Progress? = null,
    device: DeviceUnlockState = DeviceUnlockState(),
) = UnlockState(
    password = TextFieldState(),
    // As the view model has it: the password is optional only next to another credential.
    offersPassword = hasKeyFile || useYubiKey,
    usePassword = false,
    showsPassword = !hasKeyFile && !useYubiKey,
    hasKeyFile = hasKeyFile,
    keyName = if (hasKeyFile) "personal.keyx" else null,
    useYubiKey = useYubiKey,
    error = error,
    progress = progress,
    device = device,
)

private fun previewBrowser(
    entries: Boolean = true,
    canEdit: Boolean = true,
    savedEntry: String? = null,
    showingBin: Boolean = false,
) = BrowserState(
    database = previewDatabase(entries),
    canEdit = canEdit,
    query = TextFieldState(),
    savedEntry = savedEntry,
    changing = false,
    changeError = null,
    showingBin = showingBin,
)

@Composable
private fun DatabasePreview(unlock: UnlockState = previewUnlock(), browser: BrowserState? = null) {
    KeeBerryTheme {
        DatabaseScreen(
            fileName = "Personal.kdbx",
            unlock = unlock,
            browser = browser,
            editor = null,
            onBack = {},
            onLock = {},
            onUnlock = {},
            onCancelUnlock = {},
            onPickKeyFile = {},
            onRemoveKeyFile = {},
            onUsePasswordChange = {},
            onUseYubiKeyChange = {},
            onSavedEntryShown = {},
            onNewEntry = {},
            onEditEntry = {},
            onDeleteEntry = { _, _ -> },
            onRestoreEntry = {},
            onEmptyBin = {},
            onDismissChange = {},
            onShowBin = {},
            onSaveEntry = {},
            onDiscardEntry = {},
        )
    }
}

@ScreenPreviews
@Composable
private fun UnlockPreview() = DatabasePreview()

@Preview(name = "Wrong password", showSystemUi = true)
@Composable
private fun UnlockErrorPreview() = DatabasePreview(previewUnlock(error = R.string.database_credentials_error))

@Preview(name = "Key file and YubiKey", showSystemUi = true)
@Composable
private fun UnlockKeyFilePreview() = DatabasePreview(previewUnlock(hasKeyFile = true, useYubiKey = true))

@Preview(name = "Biometric unlock", showSystemUi = true)
@Composable
private fun UnlockBiometricPreview() =
    DatabasePreview(previewUnlock(device = DeviceUnlockState(offered = true, saved = true, remember = true)))

@Preview(name = "Unlocking", showSystemUi = true)
@Composable
private fun UnlockingPreview() =
    DatabasePreview(previewUnlock(progress = DatabaseViewModel.Progress(R.string.database_unlock_deriving, 42)))

@ScreenPreviews
@Composable
private fun EntryListPreview() = DatabasePreview(browser = previewBrowser())

@Preview(name = "Read only", showSystemUi = true)
@Composable
private fun EntryListReadOnlyPreview() = DatabasePreview(browser = previewBrowser(canEdit = false))

@Preview(name = "Recycle bin", showSystemUi = true)
@Composable
private fun RecycleBinPreview() = DatabasePreview(browser = previewBrowser(showingBin = true))

@Preview(name = "No entries", showSystemUi = true)
@Composable
private fun EntryListEmptyPreview() = DatabasePreview(browser = previewBrowser(entries = false))

// The screen opens the entry from an effect, which a static preview may not run: use interactive mode
// if it shows the list.
@Preview(name = "Entry details", showSystemUi = true)
@Composable
private fun EntryDetailsPreview() = DatabasePreview(browser = previewBrowser(savedEntry = PREVIEW_BANK_ENTRY))

@Preview(name = "List and details, tablet", showSystemUi = true, device = Devices.TABLET)
@Composable
private fun EntryListDetailPreview() = DatabasePreview(browser = previewBrowser(savedEntry = PREVIEW_BANK_ENTRY))
