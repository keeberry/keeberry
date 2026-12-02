package app.keeberry

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.keeberry.autofill.AutofillSetup
import app.keeberry.ui.BackupActions
import app.keeberry.ui.InterruptedSaveState
import app.keeberry.ui.KeeBerryTheme
import app.keeberry.ui.SettingsScreen
import app.keeberry.ui.StartScreen
import app.keeberry.ui.StartState

class MainActivity : ThemedActivity() {
    private lateinit var model: MainViewModel
    private lateinit var settings: SettingsViewModel

    private val pickDocument = registerForActivityResult(StartActivityForResult()) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val data = result.data ?: return@registerForActivityResult
        val uri = data.data ?: return@registerForActivityResult
        if (uri.scheme == ContentResolver.SCHEME_CONTENT) model.onPicked(uri, data.flags)
        else model.message = R.string.file_unreadable
    }

    private val createDatabase = registerForActivityResult(StartActivityForResult()) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val data = result.data ?: return@registerForActivityResult
        val name = data.getStringExtra(CreateDatabaseActivity.EXTRA_DISPLAY_NAME)
        model.onCreated(name ?: data.data?.lastPathSegment.orEmpty())
    }

    private val saveBackupCopy = registerForActivityResult(StartActivityForResult()) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val uri = result.data?.data ?: return@registerForActivityResult
        if (uri.scheme == ContentResolver.SCHEME_CONTENT) model.copyBackup(uri)
        else model.interrupted?.error = R.string.backup_copy_error
    }

    // Android's screen for choosing the autofill service; the settings show the choice once it's made.
    private val setAutofillService = registerForActivityResult(StartActivityForResult()) { settings.reload() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        model = ViewModelProvider(this)[MainViewModel::class.java]
        settings = ViewModelProvider(this)[SettingsViewModel::class.java]
        enableEdgeToEdge()
        setContent {
            KeeBerryTheme(settings.font) {
                // The database screen can't change the list, but a provider can revoke access meanwhile.
                // Its settings can change the font and how many databases to remember.
                LifecycleResumeEffect(Unit) {
                    settings.reload()
                    model.refreshRecents()
                    // A save that the app didn't live to finish left a backup to recover the file from.
                    model.checkBackups()
                    onPauseOrDispose {}
                }
                val request = model.openRequest
                LaunchedEffect(request) {
                    if (request == null) return@LaunchedEffect
                    model.onOpened()
                    startActivity(
                        Intent(this@MainActivity, DatabaseActivity::class.java)
                            .setData(request.uri)
                            .putExtra(DatabaseActivity.EXTRA_DISPLAY_NAME, request.name),
                    )
                }
                if (settings.showing) {
                    SettingsScreen(
                        settings.state,
                        onBack = { settings.showing = false },
                        onThemeChange = {
                            settings.changeTheme(it)
                            applyTheme()
                        },
                        onFontChange = settings::changeFont,
                        onRecentLimitChange = {
                            settings.changeRecentLimit(it)
                            model.refreshRecents()
                        },
                        onLockTimeoutChange = settings::changeLockTimeout,
                        onForgetDeviceUnlock = settings::forgetDeviceUnlock,
                        onAutofillChange = ::changeAutofill,
                    )
                } else {
                    StartScreen(
                        state = StartState(
                            model.recentDatabases,
                            model.checking,
                            model.message,
                            model.created,
                            model.unavailable,
                            PendingOtp.label,
                            model.interrupted?.let {
                                InterruptedSaveState(it.backup.name, it.backup.time, it.canRestore, it.busy, it.error)
                            },
                            model.recovered,
                        ),
                        onOpenDatabase = ::pickDatabase,
                        onCreateDatabase = ::startCreating,
                        onRecent = model::onRecentChosen,
                        onRemoveRecent = model::removeRecent,
                        onDismissMessage = { model.message = null },
                        onDismissUnavailable = { model.unavailable = null },
                        onDismissCreated = { model.created = null },
                        onOpenSettings = { settings.showing = true },
                        onCancelOtp = PendingOtp::cancel,
                        backupActions = BackupActions(
                            onRestore = model::restoreBackup,
                            onSaveCopy = ::chooseBackupCopy,
                            onDelete = model::deleteBackup,
                            onLater = model::postponeBackup,
                            onRecoveredShown = { model.recovered = null },
                        ),
                    )
                }
            }
        }
    }

    private fun changeAutofill(on: Boolean) {
        if (!on) return settings.disableAutofill()
        try {
            setAutofillService.launch(AutofillSetup.request(this))
        } catch (_: ActivityNotFoundException) {
            settings.reload()
        }
    }

    private fun startCreating() {
        createDatabase.launch(Intent(this, CreateDatabaseActivity::class.java))
    }

    /** Asks where to save the backup of a save that didn't finish, named after its database. */
    private fun chooseBackupCopy() {
        val save = model.interrupted ?: return
        val name = save.backup.name.ifBlank { getString(R.string.app_name) }
        val base = if (name.contains('.')) name.substringBeforeLast('.') else name
        val extension = if (name.contains('.')) name.substringAfterLast('.') else "kdbx"
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            // Octet-stream keeps the extension: providers add their own for known types only.
            .setType("application/octet-stream")
            .putExtra(Intent.EXTRA_TITLE, "$base ${getString(R.string.backup_copy_suffix)}.$extension")
        try {
            saveBackupCopy.launch(intent)
        } catch (_: ActivityNotFoundException) {
            save.error = R.string.file_picker_unavailable
        }
    }

    private fun pickDatabase() {
        // Providers don't consistently assign a MIME type to KDBX files. Cloud providers are
        // offered too: the database is read through the provider, which downloads it when needed.
        // Write access is asked for so entries can be saved. Providers that can't write grant read only.
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        try {
            pickDocument.launch(intent)
        } catch (_: ActivityNotFoundException) {
            model.message = R.string.file_picker_unavailable
        }
    }
}
