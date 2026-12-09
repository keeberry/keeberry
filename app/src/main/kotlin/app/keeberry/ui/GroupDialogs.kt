package app.keeberry.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import app.keeberry.DatabaseViewModel.GroupDialog
import app.keeberry.KeepAutofillOut
import app.keeberry.R
import app.keeberry.kdbx.Database

/** What the group dialogs can ask for. */
internal class GroupActions(
    val onBrowse: (String?) -> Unit = {},
    val onOpen: (GroupDialog?) -> Unit = {},
    val onSaveName: () -> Unit = {},
    val onMove: () -> Unit = {},
    val onDelete: () -> Unit = {},
    val onRestore: () -> Unit = {},
    val onDeleteBinned: () -> Unit = {},
)

/**
 * The open group dialog. While its change is saved, nothing in it can be changed or closed, and a
 * change that fails shows [error] and leaves the dialog open.
 */
@Composable
internal fun GroupDialogs(
    dialog: GroupDialog,
    database: Database,
    busy: Boolean,
    error: Int?,
    actions: GroupActions,
) {
    val dismiss = { actions.onOpen(null) }
    when (dialog) {
        is GroupDialog.Name -> GroupDialogFrame(
            title = stringResource(if (dialog.group == null) R.string.group_new else R.string.group_rename),
            confirm = if (dialog.group == null) R.string.group_create else R.string.entry_save,
            confirmTag = TestTags.SAVE_GROUP,
            busy = busy,
            error = dialog.error ?: error,
            onConfirm = actions.onSaveName,
            onDismiss = dismiss,
        ) {
            KeepAutofillOut()
            OutlinedTextField(
                state = dialog.name,
                enabled = !busy,
                label = { Text(stringResource(R.string.group_name)) },
                lineLimits = TextFieldLineLimits.SingleLine,
                onKeyboardAction = { actions.onSaveName() },
                modifier = Modifier.fillMaxWidth().testTag(TestTags.GROUP_NAME),
            )
        }
        is GroupDialog.Move -> {
            val group = dialog.group
            // Not into itself or a group inside it, nor where it already is.
            val excluded = database.withDescendants(group)
            val targets = database.groups.filter { it.key !in excluded && !it.uuid.contentEquals(group.parent) }
            GroupDialogFrame(
                title = stringResource(R.string.group_move_title, group.name),
                confirm = R.string.group_move,
                confirmTag = TestTags.CONFIRM_MOVE_GROUP,
                busy = busy,
                error = error,
                confirmEnabled = dialog.target != null,
                onConfirm = actions.onMove,
                onDismiss = dismiss,
            ) {
                LazyColumn(Modifier.heightIn(max = 360.dp).selectableGroup()) {
                    items(targets, key = { it.key }) { target ->
                        val selected = dialog.target === target
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .selectable(selected, enabled = !busy, role = Role.RadioButton) { dialog.target = target }
                                .padding(start = (target.depth * 16).dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected, onClick = null, enabled = !busy)
                            Spacer(Modifier.width(12.dp))
                            Text(target.name.ifBlank { database.name }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        is GroupDialog.Delete -> {
            val group = dialog.group
            val message = when {
                // Deleted, it would take the bin and what's in it along, so it can't be.
                group.holdsRecycleBin -> stringResource(R.string.group_delete_holds_bin, group.name)
                database.recycleBin -> pluralStringResource(R.plurals.group_delete_to_bin, group.entries, group.name, group.entries)
                else -> pluralStringResource(R.plurals.group_delete_for_good, group.entries, group.name, group.entries)
            }
            GroupDialogFrame(
                title = stringResource(R.string.group_delete_title),
                confirm = R.string.entry_delete,
                confirmTag = TestTags.CONFIRM_DELETE_GROUP,
                busy = busy,
                error = error,
                confirmEnabled = !group.holdsRecycleBin,
                onConfirm = actions.onDelete,
                onDismiss = dismiss,
            ) { Text(message) }
        }
        is GroupDialog.Binned -> {
            val group = dialog.group
            val restoreTo = group.restoreTo.ifBlank { database.name }
            GroupDialogFrame(
                title = group.name,
                confirm = R.string.entry_restore,
                confirmTag = TestTags.RESTORE_GROUP,
                busy = busy,
                error = error,
                onConfirm = actions.onRestore,
                onDismiss = dismiss,
                extra = {
                    TextButton(
                        actions.onDeleteBinned,
                        enabled = !busy,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.testTag(TestTags.DELETE_BINNED_GROUP),
                    ) { Text(stringResource(R.string.entry_delete_forever_action)) }
                },
            ) { Text(pluralStringResource(R.plurals.group_binned_message, group.entries, group.entries, restoreTo)) }
        }
    }
}

@Composable
private fun GroupDialogFrame(
    title: String,
    confirm: Int,
    confirmTag: String,
    busy: Boolean,
    error: Int?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    confirmEnabled: Boolean = true,
    /** Another action, beside cancelling. */
    extra: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                content()
                if (busy) {
                    val status = stringResource(R.string.group_saving)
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
                enabled = !busy && confirmEnabled,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.testTag(confirmTag),
            ) { Text(stringResource(confirm)) }
        },
        dismissButton = {
            Row {
                extra?.invoke()
                TextButton(onDismiss, enabled = !busy, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.cancel)) }
            }
        },
        // A dialog has a window of its own, which needs the screen's screenshot protection.
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
    )
}
