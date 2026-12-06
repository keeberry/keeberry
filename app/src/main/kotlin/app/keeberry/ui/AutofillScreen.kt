package app.keeberry.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import app.keeberry.R
import app.keeberry.RecentDatabases
import app.keeberry.kdbx.Database
import app.keeberry.kdbx.DatabaseEntry

/**
 * The app bar of the autofill screens: [title], with what is being filled in under it. A long name
 * loses its middle, as its end tells a look-alike apart, such as "paypal.com.example.net".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AutofillTopBar(title: Int, target: String, onBack: () -> Unit) {
    TopAppBar(
        title = { Text(stringResource(title)) },
        subtitle = { Text(stringResource(R.string.autofill_for, target), maxLines = 1, overflow = TextOverflow.MiddleEllipsis) },
        navigationIcon = { BackButton(onBack) },
    )
}

/** The recent databases, to choose the one to fill [target] from. */
@Composable
internal fun AutofillDatabaseScreen(
    target: String,
    recents: List<RecentDatabases.Recent>,
    onChoose: (RecentDatabases.Recent) -> Unit,
    onBack: () -> Unit,
) {
    Scaffold(topBar = { AutofillTopBar(R.string.autofill_choose_database, target, onBack) }) { padding ->
        if (recents.isEmpty()) {
            Placeholder(R.string.autofill_no_databases, Modifier.padding(padding))
            return@Scaffold
        }
        LazyColumn(
            Modifier.fillMaxSize().consumeWindowInsets(padding),
            contentPadding = PaddingValues(
                start = 16.dp,
                top = padding.calculateTopPadding() + 8.dp,
                end = 16.dp,
                bottom = padding.calculateBottomPadding() + 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        ) {
            itemsIndexed(recents, key = { _, recent -> recent.uri.toString() }) { index, recent ->
                SegmentedListItem(
                    onClick = { onChoose(recent) },
                    shapes = ListItemDefaults.segmentedShapes(index, recents.size),
                    colors = segmentedListColors(),
                    leadingContent = { Icon(painterResource(R.drawable.ic_folder_open), contentDescription = null) },
                ) {
                    Text(recent.name.ifBlank { recent.uri.lastPathSegment.orEmpty() }, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                }
            }
        }
    }
}

/** What the entry chooser shows. */
internal class AutofillEntryState(
    val database: Database,
    /** The website or app being filled in, as the user knows it. */
    val target: String,
    val query: TextFieldState,
    /** The positions of the entries that hold an address for the target, suggested first. */
    val matches: List<Int>,
    /** The entry the user chose that holds no address for the target, while asked whether to add one. */
    val remembering: Int? = null,
    /** Whether that address is being saved. */
    val saving: Boolean = false,
)

/**
 * The unlocked database's entries, to choose the one whose username and password fill the form. The
 * entries suggested for the website or app come first; a search looks through all of them.
 */
@Composable
internal fun AutofillEntryScreen(
    state: AutofillEntryState,
    onChoose: (Int) -> Unit,
    onBack: () -> Unit,
    /** Fills with the entry being asked about, adding the target's address to it if [remember]. */
    onFill: (remember: Boolean) -> Unit,
    onDismissRemember: () -> Unit,
) {
    val entries = state.database.entries
    Scaffold(topBar = { AutofillTopBar(R.string.autofill_choose_entry, state.target, onBack) }) { padding ->
        Column(Modifier.padding(top = padding.calculateTopPadding()).consumeWindowInsets(padding).imePadding()) {
            SearchInput(state.query)
            val words = state.query.text.toString().lowercase().split(' ').filter(String::isNotBlank)
            val index = remember(entries) { entries.map(::searchTextOf) }
            val bottom = padding.calculateBottomPadding() + 16.dp
            val suggested = stringResource(R.string.autofill_suggested)
            val all = stringResource(R.string.autofill_all_entries)
            if (words.isNotEmpty()) {
                val found = remember(entries, words) { entries.indices.filter { entry -> words.all { index[entry].contains(it) } } }
                if (found.isEmpty()) Placeholder(R.string.database_no_matches)
                else EntrySections(entries, bottom) { section(null, found, onChoose) }
            } else if (entries.isEmpty()) {
                Placeholder(R.string.database_empty)
            } else {
                EntrySections(entries, bottom) {
                    if (state.matches.isNotEmpty()) section(suggested, state.matches, onChoose, "match")
                    section(all, entries.indices.toList(), onChoose, "all")
                }
            }
        }
    }
    state.remembering?.let { position ->
        val title = titleOf(entries[position])
        AlertDialog(
            onDismissRequest = { if (!state.saving) onDismissRemember() },
            title = { Text(stringResource(R.string.autofill_remember_title, state.target)) },
            text = {
                Text(stringResource(if (state.saving) R.string.autofill_remembering else R.string.autofill_remember_message, state.target, title))
            },
            confirmButton = {
                TextButton(
                    { onFill(true) },
                    enabled = !state.saving,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.testTag(TestTags.AUTOFILL_REMEMBER),
                ) { Text(stringResource(R.string.autofill_remember)) }
            },
            dismissButton = {
                TextButton(
                    { onFill(false) },
                    enabled = !state.saving,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.testTag(TestTags.AUTOFILL_JUST_FILL),
                ) { Text(stringResource(R.string.autofill_just_fill)) }
            },
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        )
    }
}

@Composable
private fun SearchInput(query: TextFieldState) {
    OutlinedTextField(
        state = query,
        placeholder = { Text(stringResource(R.string.database_search)) },
        leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
        trailingIcon = if (query.text.isEmpty()) null else {
            {
                IconButton({ query.clearText() }, shapes = IconButtonDefaults.shapes()) {
                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.database_clear_search))
                }
            }
        },
        lineLimits = TextFieldLineLimits.SingleLine,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag(TestTags.AUTOFILL_SEARCH),
    )
}

@Composable
private fun EntrySections(entries: List<DatabaseEntry>, bottomPadding: Dp, content: SectionScope.() -> Unit) {
    val sections = SectionScope().apply(content).sections
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
    ) {
        sections.forEach { section -> entrySection(entries, section) }
    }
}

/** A titled run of entries in the chooser, keyed by [keyPrefix] so an entry can be in two runs. */
private class Section(val title: String?, val positions: List<Int>, val onChoose: (Int) -> Unit, val keyPrefix: String)

private class SectionScope {
    val sections = mutableListOf<Section>()

    fun section(title: String?, positions: List<Int>, onChoose: (Int) -> Unit, keyPrefix: String = "found") {
        sections.add(Section(title, positions, onChoose, keyPrefix))
    }
}

private fun LazyListScope.entrySection(entries: List<DatabaseEntry>, section: Section) {
    if (section.title != null) {
        item(key = "title:${section.keyPrefix}") {
            Text(
                section.title,
                Modifier.padding(start = 8.dp, top = 16.dp, bottom = 8.dp).semantics { heading() },
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
    itemsIndexed(section.positions, key = { _, position -> "${section.keyPrefix}:$position" }) { index, position ->
        val entry = entries[position]
        val username = entry.fields.firstOrNull { it.name == "UserName" && !it.protected }?.text()?.take(256).orEmpty()
        SegmentedListItem(
            onClick = { section.onChoose(position) },
            shapes = ListItemDefaults.segmentedShapes(index, section.positions.size),
            colors = segmentedListColors(),
            supportingContent = if (username.isBlank()) null else {
                { Text(username, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            },
            modifier = Modifier.testTag(TestTags.autofillEntry(section.keyPrefix, position)),
        ) { Text(titleOf(entry), maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}
