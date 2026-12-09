package app.keeberry

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.keeberry.kdbx.DatabaseEntry
import app.keeberry.kdbx.DatabaseGroup
import app.keeberry.kdbx.EntryField
import app.keeberry.kdbx.ExpiryChange
import app.keeberry.kdbx.utf8

/**
 * The form for a new entry, or for changing [original]. A new entry goes in one of [groups],
 * [startGroup] or else the root group unless another is chosen; an existing one stays in its group
 * unless another is chosen. Its state is Compose state, read and written on the main thread, and it
 * lives in [DatabaseViewModel] so a configuration change keeps it.
 */
internal class EntryEditor(
    private val original: DatabaseEntry?,
    val groups: List<DatabaseGroup> = emptyList(),
    startGroup: DatabaseGroup? = null,
    now: () -> Long = System::currentTimeMillis,
) {
    /**
     * A field of the entry's own, beyond the standard ones. One that's [otp] holds the one-time
     * password, which the form shows as a code in a section of its own rather than as a field.
     */
    class CustomField(name: String = "", value: String = "", protected: Boolean = false, val otp: Boolean = false) {
        val name = TextFieldState(name)
        val value = TextFieldState(value)
        var protected by mutableStateOf(protected)
        internal val initialName = name
        internal val initialValue = value
        internal val initialProtected = protected

        fun clear() {
            name.clearText()
            value.clearText()
        }
    }

    val uuid: ByteArray? = original?.uuid
    val isNew: Boolean get() = original == null

    /** Where the entry goes; null puts a new one in the root group and leaves an existing one where it is. */
    var group by mutableStateOf(
        if (original == null) startGroup ?: groups.firstOrNull()
        else groups.firstOrNull { it.uuid.contentEquals(original.groupUuid) },
    )
    private val initialGroup = group

    /** Whether another group was chosen for an existing entry. */
    val groupChanged: Boolean get() = group !== initialGroup

    val title = TextFieldState(text("Title"))
    val userName = TextFieldState(text("UserName"))
    val password = TextFieldState(text("Password"))
    val url = TextFieldState(text("URL"))
    val notes = TextFieldState(text("Notes"))
    /**
     * The fields besides the standard ones, as stored. A standard field stored twice, which KeePass
     * wouldn't write, keeps its later copies here: the form flags their names, so they're renamed or
     * removed rather than dropped without a word when the entry is saved.
     */
    val custom = mutableStateListOf<CustomField>().apply {
        val fields = original?.fields.orEmpty()
        val standard = STANDARD.mapNotNull { name -> fields.firstOrNull { it.name == name } }
        // As in the entry's details, fields named for a one-time password go to its section only when
        // KeeBerry reads a code from them. Otherwise they're listed, and can be changed, like the rest.
        val code = Otp.fromEntry(fields)
        fields.filter { field -> standard.none { it === field } }.forEach {
            add(CustomField(it.name, it.text(), it.protected, otp = Otp.showsAsCode(code, it.name)))
        }
        code?.clear()
    }

    /**
     * The one-time password the form's OTP fields describe, in any format KeePass apps store, or null.
     * The form lists those fields apart from the other custom fields, and shows this instead.
     */
    val otp: OtpConfig?
        get() = Otp.fromFields { name -> custom.firstOrNull { it.otp && it.name.text.contentEquals(name) }?.value?.text?.toString() }

    /**
     * Replaces any one-time password the entry had with [config], stored as KeePassXC and KeePassDX
     * store it: an `otp` field holding its otpauth:// link, hidden like a password. Null removes it.
     * Only the fields that showed as its code go. One listed with the others stays, even if it's named
     * for a one-time password, and [problem] asks for it to be renamed or removed before saving.
     */
    fun setOtp(config: OtpConfig?) {
        custom.filter { it.otp }.forEach(::removeField)
        if (config != null) custom.add(CustomField(Otp.FIELD, config.uri(), protected = true, otp = true))
    }

    /** Adds [config] from a link, and for a new entry names it after the site and account the link gives. */
    fun applyLink(config: OtpConfig) {
        setOtp(config)
        if (isNew && title.text.isEmpty()) title.setTextAndPlaceCursorAtEnd(config.issuer)
        if (isNew && userName.text.isEmpty()) userName.setTextAndPlaceCursorAtEnd(config.account)
    }

    /**
     * A one-time password from a link that would replace the one the entry has, until the user says
     * whether it should with [acceptLink] or [declineLink]. Meanwhile the form is as the entry was.
     */
    var offeredLink by mutableStateOf<OtpConfig?>(null)
        private set

    /**
     * Takes [config], a one-time password from a link, which the form now owns. An entry without one
     * gets it right away, as [applyLink] adds it. An entry with a code of its own keeps it until the
     * user confirms the replacement: any website or app can open such a link, and must not be able to
     * swap an entry's one-time password without a word.
     */
    fun receiveLink(config: OtpConfig) {
        val current = otp
        if (current == null) {
            applyLink(config)
            config.clear()
            return
        }
        current.clear()
        offeredLink?.clear()
        offeredLink = config
    }

    /** Replaces the entry's one-time password with the [offeredLink]'s. */
    fun acceptLink() {
        val config = offeredLink ?: return
        offeredLink = null
        applyLink(config)
        config.clear()
    }

    /** Hands back the [offeredLink], which the caller now owns, leaving the form as the entry was. */
    fun declineLink(): OtpConfig? = offeredLink.also { offeredLink = null }
    private val initialCustom = custom.toList()

    /** Whether the entry expires, at [expiryTime]. */
    var expires by mutableStateOf(original?.expires != null)

    /**
     * When the entry expires, in milliseconds, kept while [expires] is off so turning it back on finds
     * it again. An entry without one starts with a year from now, to the minute.
     */
    var expiryTime by mutableLongStateOf(original?.expires ?: (now() + 365L * DAY).let { it - it % MINUTE })

    /** When the entry expires once saved, to the second as files store it, or null if it doesn't. */
    private val expiry: Long? get() = if (expires) toSecond(expiryTime) else null
    private val initialExpiry = original?.expires?.let(::toSecond)

    var saving by mutableStateOf(false)
    var error by mutableStateOf<Int?>(null)

    private val standard: List<Pair<String, TextFieldState>>
        get() = listOf("Title" to title, "UserName" to userName, "Password" to password, "URL" to url, "Notes" to notes)

    /** Whether anything differs from what the form started with. */
    val changed: Boolean
        get() = group !== initialGroup || expiry != initialExpiry ||
            standard.any { (name, state) -> !state.text.contentEquals(text(name)) } ||
            custom.toList() != initialCustom ||
            custom.any {
                !it.name.text.contentEquals(it.initialName) || !it.value.text.contentEquals(it.initialValue) ||
                    it.protected != it.initialProtected
            }

    fun addField() {
        custom.add(CustomField())
    }

    fun removeField(field: CustomField) {
        custom.remove(field)
        field.clear()
    }

    /** What is wrong with the form, or null if it can be saved. */
    fun problem(): Int? {
        val names = custom.map { it.name.text.toString() }
        return when {
            names.any(String::isBlank) -> R.string.entry_field_name_required
            // Saved beside the code, a listed field with such a name would be read as part of it, or
            // keep it from being read, and next time it would be hidden with the code's own fields.
            custom.any { it.otp } && custom.any { !it.otp && Otp.isOtpField(it.name.text.toString()) } ->
                R.string.entry_field_name_otp
            names.any { it in STANDARD } || names.toSet().size != names.size -> R.string.entry_field_name_taken
            else -> null
        }
    }

    /**
     * The values to store, standard fields first as KeePass writes them. A field keeps the protection
     * it had; new standard fields protect only the password, as KeePass does by default.
     */
    fun fields(): List<EntryField> {
        val values = standard.map { (name, state) -> EntryField(name, utf8(state.text), protection(name)) }
        return values + custom.map { EntryField(it.name.text.toString(), utf8(it.value.text), it.protected) }
    }

    /**
     * What [fields] gave when the form opened, or null for a new entry. A save stores only the fields
     * that differ from these, so what another app changed since in the others is kept.
     */
    fun initialFields(): List<EntryField>? {
        if (original == null) return null
        val values = standard.map { (name, _) -> EntryField(name, utf8(text(name)), protection(name)) }
        return values + initialCustom.map { EntryField(it.initialName, utf8(it.initialValue), it.initialProtected) }
    }

    private fun protection(name: String): Boolean = original?.fields?.firstOrNull { it.name == name }?.protected ?: (name == "Password")

    /** The new expiry to store, or null if it's as the entry had it. */
    fun expiryChange(): ExpiryChange? = if (expiry == initialExpiry) null else ExpiryChange(expiry)

    fun clear() {
        offeredLink?.clear()
        offeredLink = null
        standard.forEach { (_, state) -> state.clearText() }
        custom.forEach(CustomField::clear)
        initialCustom.forEach(CustomField::clear)
    }

    private fun toSecond(millis: Long): Long = millis - Math.floorMod(millis, 1000L)

    private fun text(name: String): String = original?.fields?.firstOrNull { it.name == name }?.text().orEmpty()

    companion object {
        val STANDARD = setOf("Title", "UserName", "Password", "URL", "Notes")
        private const val MINUTE = 60_000L
        private const val DAY = 24 * 60 * MINUTE
    }
}
