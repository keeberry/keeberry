package app.keeberry

import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.view.autofill.AutofillManager
import android.view.autofill.AutofillValue
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import app.keeberry.autofill.AutofillRequest
import app.keeberry.autofill.AutofillTarget
import app.keeberry.autofill.KeeBerryAutofillService
import app.keeberry.autofill.PublicSuffixes
import app.keeberry.kdbx.Database
import app.keeberry.kdbx.DatabaseEntry
import app.keeberry.ui.AutofillDatabaseScreen
import app.keeberry.ui.AutofillEntryScreen
import app.keeberry.ui.AutofillEntryState
import app.keeberry.ui.DeviceUnlockState
import app.keeberry.ui.KeeBerryTheme
import app.keeberry.ui.UnlockScreen
import app.keeberry.ui.UnlockState
import kotlin.concurrent.thread

/**
 * Fills a login form in another app with an entry's username and password. [KeeBerryAutofillService]
 * opens it when the user chooses "Fill with KeeBerry": it unlocks one of the recent databases, then
 * lists its entries with those for the website or app first. A single suggested entry fills right
 * away. Choosing another can also add the website or app to it, so it's suggested next time.
 *
 * The database is only open while this screen is: it locks as soon as the entry is chosen, when the
 * user leaves, or when the screen turns off.
 */
class AutofillActivity : ThemedActivity() {
    private lateinit var request: AutofillRequest
    private lateinit var choice: AutofillViewModel
    private lateinit var recents: List<RecentDatabases.Recent>
    private var pickingKey = false
    private var promptSignal: CancellationSignal? = null
    private val main = Handler(Looper.getMainLooper())
    private val giveUpLater = Runnable(::cancel)
    private var listeningForScreenOff = false
    /** The public suffixes, which only a website's entries are matched by. */
    private val suffixes = lazy { PublicSuffixes.load(applicationContext) }

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = cancel()
    }

    private val pickKeyDocument = registerForActivityResult(StartActivityForResult()) { result ->
        pickingKey = false
        main.removeCallbacks(giveUpLater)
        val model = currentModel() ?: return@registerForActivityResult
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val uri = result.data?.data
        if (uri?.scheme == ContentResolver.SCHEME_CONTENT) model.setKeyFile(uri, documentName(uri))
        else model.error = R.string.database_key_file_error
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        request = AutofillRequest.from(intent) ?: return finish()
        // A website's entries are matched by the public suffixes, so they're read while the database
        // unlocks, rather than when its entries show.
        if (request.target is AutofillTarget.Web) thread(name = "PublicSuffixes") { suffixes.value }
        choice = ViewModelProvider(this)[AutofillViewModel::class.java]
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        ContextCompat.registerReceiver(this, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        listeningForScreenOff = true
        recents = RecentDatabases(this).list()
        // After a configuration change, the chosen database's model goes on with the new screen.
        val chosen = choice.database
        if (chosen != null) modelFor(chosen).attach(this)
        else recents.singleOrNull()?.let(::choose)
        // An app is named by its package: the name it gives itself could be any other app's.
        val target = request.target.label
        val font = AppSettings(this).font
        setContent {
            KeeBerryTheme(font) {
                val ready = choice.ready
                LaunchedEffect(ready) { if (ready != null) finishWith(ready) }
                val database = choice.database
                val model = database?.let(::modelFor)
                // The prompt that unlocks, or that turns biometric unlock on once the database is open.
                val prompt = model?.prompt
                LaunchedEffect(prompt) { if (prompt != null && model != null && database != null) showPrompt(model, nameOf(database)) }
                when {
                    database == null || model == null -> AutofillDatabaseScreen(target, recents, ::choose, onBack = ::cancel)
                    model.database == null -> Unlock(model, database, target)
                    else -> Entries(model, model.database!!, target)
                }
            }
        }
    }

    @Composable
    private fun Unlock(model: DatabaseViewModel, database: RecentDatabases.Recent, target: String) {
        val name = nameOf(database)
        // With more than one database, going back returns to the list of them.
        val back = if (recents.size > 1) ({ unchoose(model) }) else ::cancel
        BackHandler(onBack = back)
        UnlockScreen(
            fileName = name,
            unlock = UnlockState(
                password = model.password,
                offersPassword = model.hasOtherCredential,
                usePassword = model.usePassword,
                showsPassword = model.showsPassword,
                hasKeyFile = model.keyUri != null,
                keyName = model.keyName,
                useYubiKey = model.useYubiKey,
                error = model.error,
                progress = model.progress,
                device = DeviceUnlockState(
                    offered = model.deviceUnlockOffered,
                    saved = model.deviceUnlockSaved,
                    remember = model.rememberDevice,
                ),
            ),
            onBack = back,
            onUnlock = { model.unlock(database.uri, this) },
            onCancelUnlock = model::cancel,
            onPickKeyFile = ::chooseKeyFile,
            onRemoveKeyFile = model::removeKeyFile,
            onUsePasswordChange = model::onUsePasswordChanged,
            onUseYubiKeyChange = model::onUseYubiKeyChanged,
            onRememberDeviceChange = model::onRememberDeviceChanged,
            onDeviceUnlock = model::startDeviceUnlock,
            subtitle = getString(R.string.autofill_for, target),
        )
    }

    @Composable
    private fun Entries(model: DatabaseViewModel, database: Database, target: String) {
        val matches = remember(database) { database.entries.indices.filter { suggested(database.entries[it]) } }
        // The one entry for this website or app fills as soon as the database is open, once biometric
        // unlock is turned on if the form asked for it.
        val enabling = model.enablingDeviceUnlock
        LaunchedEffect(database, enabling) {
            if (!enabling && matches.size == 1 && !choice.choseAlone) {
                choice.choseAlone = true
                fill(model, matches.single(), remember = false)
            }
        }
        AutofillEntryScreen(
            AutofillEntryState(database, target, choice.query, matches, choice.remembering, choice.saving),
            onChoose = { position -> onEntryChosen(model, position) },
            onBack = ::cancel,
            onFill = { remember -> choice.remembering?.let { fill(model, it, remember) } },
            onDismissRemember = { choice.remembering = null },
        )
    }

    private fun nameOf(database: RecentDatabases.Recent) = database.name.ifBlank { database.uri.lastPathSegment.orEmpty() }

    private fun suggested(entry: DatabaseEntry) = request.target.matches(entry.fields.map { it.name to it.text() }, suffixes)

    /** The view model of [database]'s unlock, one for each database, so each starts with an empty form. */
    private fun modelFor(database: RecentDatabases.Recent): DatabaseViewModel =
        ViewModelProvider(this)[database.uri.toString(), DatabaseViewModel::class.java]

    private fun currentModel(): DatabaseViewModel? = choice.database?.let(::modelFor)

    private fun choose(database: RecentDatabases.Recent) {
        choice.database = database
        val model = modelFor(database)
        model.attach(this)
        model.displayName = database.name
        // With biometric unlock on, its prompt shows right away.
        model.prepareDeviceUnlock(database.uri)
    }

    private fun unchoose(model: DatabaseViewModel) {
        promptSignal?.cancel()
        model.lock()
        choice.database = null
    }

    /** Asks whether to remember the website or app for an entry the user chose that wasn't suggested. */
    private fun onEntryChosen(model: DatabaseViewModel, position: Int) {
        val database = model.database ?: return
        val entry = database.entries.getOrNull(position) ?: return
        if (choice.saving) return
        if (!suggested(entry) && model.canEdit && entry.uuid != null) choice.remembering = position
        else fill(model, position, remember = false)
    }

    /**
     * Fills the form with the entry at [position]. With [remember], the website or app is added to
     * the entry first, and the form fills whether or not that could be saved.
     */
    private fun fill(model: DatabaseViewModel, position: Int, remember: Boolean) {
        val entry = model.database?.entries?.getOrNull(position) ?: return
        // Read now: saving replaces the database, which wipes the entries it had.
        fun value(name: String) = entry.fields.firstOrNull { it.name == name }?.text()
        val fill = AutofillViewModel.Fill(entry.title.ifBlank { getString(R.string.database_untitled_entry) }, value("UserName"), value("Password"))
        if (!remember) {
            choice.ready = fill
            return
        }
        val (name, address) = request.target.link(entry.fields.map { it.name to it.text() })
        choice.saving = true
        model.setField(position, name, address) {
            choice.saving = false
            choice.ready = fill
        }
    }

    /** Hands the username and password of [fill] back to fill the form, and locks the database. */
    private fun finishWith(fill: AutofillViewModel.Fill) {
        if (isFinishing) return
        val values = buildList {
            val username = request.username
            val password = request.password
            if (username != null && !fill.username.isNullOrEmpty()) add(username to AutofillValue.forText(fill.username))
            if (password != null && !fill.password.isNullOrEmpty()) add(password to AutofillValue.forText(fill.password))
        }
        if (values.isEmpty()) {
            setResult(RESULT_CANCELED)
        } else {
            val dataset = KeeBerryAutofillService.dataset(KeeBerryAutofillService.presentation(this, fill.title), values)
            setResult(RESULT_OK, Intent().putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, dataset))
        }
        choice.ready = null
        lockAndFinish()
    }

    /** Fills nothing, and locks the database. */
    private fun cancel() {
        if (isFinishing) return
        setResult(RESULT_CANCELED)
        lockAndFinish()
    }

    private fun lockAndFinish() {
        main.removeCallbacks(giveUpLater)
        promptSignal?.cancel()
        currentModel()?.lock()
        choice.clear()
        finish()
    }

    private fun chooseKeyFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        try {
            pickingKey = true
            pickKeyDocument.launch(intent)
        } catch (_: ActivityNotFoundException) {
            pickingKey = false
            currentModel()?.error = R.string.file_picker_unavailable
        }
    }

    private fun showPrompt(model: DatabaseViewModel, fileName: String) {
        val request = model.takePrompt() ?: return
        val signal = CancellationSignal()
        promptSignal = signal
        val enable = request is DatabaseViewModel.DevicePrompt.Enable
        val title = getString(if (enable) R.string.device_unlock_enable_title else R.string.device_unlock_title)
        val dismiss = getString(if (enable) R.string.device_unlock_not_now else R.string.device_unlock_use_password)
        showBiometricPrompt(title, fileName, dismiss, request.cipher, signal) { result ->
            if (promptSignal === signal) promptSignal = null
            model.onPromptResult(request, result)
        }
    }

    override fun onStart() {
        super.onStart()
        main.removeCallbacks(giveUpLater)
    }

    override fun onStop() {
        // Leaving fills nothing and locks the database. A key file picker keeps the form for a while,
        // as on the database screen, and a configuration change keeps everything.
        if (!isChangingConfigurations && !isFinishing) {
            if (pickingKey) main.postDelayed(giveUpLater, DatabaseActivity.pickerAllowanceMs) else cancel()
        }
        super.onStop()
    }

    override fun onDestroy() {
        main.removeCallbacks(giveUpLater)
        if (listeningForScreenOff) unregisterReceiver(screenOff)
        super.onDestroy()
    }
}

/** What the autofill screen holds across configuration changes. */
internal class AutofillViewModel : ViewModel() {
    /** An entry's title, username and password, ready to fill the form with. */
    class Fill(val title: String, val username: String?, val password: String?)

    var database by mutableStateOf<RecentDatabases.Recent?>(null)
    val query = TextFieldState()
    /** The entry the user chose that wasn't suggested, while asked whether to remember the website or app for it. */
    var remembering by mutableStateOf<Int?>(null)
    /** Whether the website or app is being added to that entry. */
    var saving by mutableStateOf(false)
    /** The entry to fill with, which the screen hands back and then clears. */
    var ready by mutableStateOf<Fill?>(null)
    /** Whether the single suggested entry was already filled with, so it isn't again. */
    var choseAlone = false

    fun clear() {
        query.clearText()
        remembering = null
        ready = null
    }

    override fun onCleared() = clear()
}
