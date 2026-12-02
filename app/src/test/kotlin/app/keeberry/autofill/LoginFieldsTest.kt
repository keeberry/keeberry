package app.keeberry.autofill

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LoginFieldsTest {
    // android.text.InputType values, as apps set them.
    private val text = 0x01
    private val email = 0x21
    private val password = 0x81
    private val visiblePassword = 0x91
    private val webPassword = 0xe1
    private val pin = 0x12
    private val number = 0x02

    private fun input(type: String, name: String? = null, autocomplete: String? = null) = FormField(
        htmlTag = "input",
        htmlAttributes = buildMap {
            put("type", type)
            name?.let { put("name", it) }
            autocomplete?.let { put("autocomplete", it) }
        },
    )

    @Test
    fun findsFieldsByAutofillHints() {
        val login = LoginFields.find(listOf(FormField(hints = listOf("username")), FormField(hints = listOf("password"))))!!
        assertEquals(0, login.username)
        assertEquals(1, login.password)
    }

    @Test
    fun findsFieldsByInputType() {
        val login = LoginFields.find(listOf(FormField(inputType = email), FormField(inputType = password)))!!
        assertEquals(0, login.username)
        assertEquals(1, login.password)
    }

    @Test
    fun takesThePlainTextFieldJustBeforeThePasswordAsTheUsername() {
        val login = LoginFields.find(
            listOf(FormField(inputType = text), FormField(inputType = text), FormField(inputType = webPassword)),
        )!!
        assertEquals(1, login.username)
        assertEquals(2, login.password)
    }

    @Test
    fun aUsernameFormWithoutPasswordStillFills() {
        val login = LoginFields.find(listOf(FormField(hints = listOf("emailAddress"))))!!
        assertEquals(0, login.username)
        assertNull(login.password)
    }

    @Test
    fun aFormWithOnlyPlainTextIsNotALogin() {
        assertNull(LoginFields.find(listOf(FormField(inputType = text, hint = "Search"))))
        assertNull(LoginFields.find(emptyList()))
    }

    @Test
    fun oneTimeCodeFieldsAreLeftAlone() {
        // Their hints say "password" too.
        assertNull(LoginFields.find(listOf(FormField(hints = listOf("2faAppOTPCode")), FormField(hints = listOf("smsOTPCode")))))
        assertNull(LoginFields.find(listOf(input("text", name = "otp"), input("text", autocomplete = "one-time-code"))))
        assertNull(LoginFields.find(listOf(FormField(inputType = number, idEntry = "verification_code"))))
    }

    @Test
    fun readsWebForms() {
        val login = LoginFields.find(listOf(input("search", "q"), input("email", "login"), input("password", "pass")))!!
        assertEquals(1, login.username)
        assertEquals(2, login.password)
    }

    @Test
    fun webAutocompleteNamesTheFields() {
        val login = LoginFields.find(listOf(input("text", autocomplete = "username"), input("text", autocomplete = "current-password")))!!
        assertEquals(0, login.username)
        assertEquals(1, login.password)
    }

    @Test
    fun webOnAndOffHintsFallBackToTheFieldType() {
        val login = LoginFields.find(
            listOf(
                FormField(hints = listOf("off"), htmlTag = "input", htmlAttributes = mapOf("type" to "text", "name" to "user")),
                FormField(hints = listOf("on"), htmlTag = "input", htmlAttributes = mapOf("type" to "password")),
            ),
        )!!
        assertEquals(0, login.username)
        assertEquals(1, login.password)
    }

    @Test
    fun aVisiblePasswordIsAPasswordUnlessItsNameSaysUsername() {
        assertEquals(1, LoginFields.find(listOf(FormField(inputType = email), FormField(inputType = visiblePassword)))!!.password)
        val login = LoginFields.find(listOf(FormField(inputType = visiblePassword, idEntry = "username"), FormField(inputType = password)))!!
        assertEquals(0, login.username)
        assertEquals(1, login.password)
    }

    @Test
    fun aNumericPinIsAPassword() {
        val login = LoginFields.find(listOf(FormField(inputType = number, idEntry = "account_number"), FormField(inputType = pin)))!!
        assertEquals(0, login.username)
        assertEquals(1, login.password)
    }

    @Test
    fun fillsTheFirstPasswordOfAChangePasswordForm() {
        val login = LoginFields.find(
            listOf(FormField(inputType = email), FormField(inputType = password), FormField(inputType = password)),
        )!!
        assertEquals(0, login.username)
        assertEquals(1, login.password)
    }

    @Test
    fun fieldsWithoutAnInputTypeGoByTheirName() {
        val login = LoginFields.find(listOf(FormField(idEntry = "login_field"), FormField(idEntry = "password_field")))!!
        assertEquals(0, login.username)
        assertEquals(1, login.password)
    }
}
