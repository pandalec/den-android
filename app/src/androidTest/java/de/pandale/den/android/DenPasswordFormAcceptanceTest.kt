package de.pandale.den.android

import android.graphics.Bitmap
import android.os.Build
import android.os.ParcelFileDescriptor
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.pandale.den.android.ui.ConnectAuthMethod
import de.pandale.den.android.ui.ConnectField
import de.pandale.den.android.ui.ConnectFieldError
import de.pandale.den.android.ui.ConnectFormState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DenPasswordFormAcceptanceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<DenEmulatorTestActivity>()

    @Test
    fun passwordFormRequiresPasswordWithoutPrivateKey() {
        val target = composeRule.activity.viewModel
        target.onHostChange("10.10.10.12")
        target.onPortChange("22")
        target.onUsernameChange("panda")
        target.onPrivateKeyChange("")
        target.onHostKeyChange("ssh-ed25519 AQID")
        target.onPasswordChange("")
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Password", useUnmergedTree = true)
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithText("SSH password", useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText("Connect", useUnmergedTree = true)
            .performScrollTo()
            .performClick()

        val deadline = System.currentTimeMillis() + 10_000
        while (target.state.value.form.errors[ConnectField.PASSWORD] != ConnectFieldError.REQUIRED) {
            if (System.currentTimeMillis() >= deadline) {
                throw AssertionError("password required error did not appear")
            }
            Thread.sleep(50)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Required", useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
        captureScreenshot("shot-password-required.png")

        target.onPasswordChange("secret")
        composeRule.waitForIdle()
        assertNull(target.state.value.form.errors[ConnectField.PASSWORD])
        assertEquals("secret", target.state.value.form.password)
        target.onPasswordChange("")
    }

    @Test
    fun passwordKeyboardDisablesSuggestions() {
        composeRule.activity.viewModel.onAuthMethodChange(ConnectAuthMethod.PASSWORD)
        composeRule.waitForIdle()
        assertSecureKeyboard("SSH password", password = true, multiline = false)
    }

    @Test
    fun passphraseKeyboardDisablesSuggestions() {
        assertSecureKeyboard("Private-key passphrase (optional)", password = true, multiline = false)
    }

    @Test
    fun privateKeyKeyboardDisablesSuggestionsWithoutChangingMultiline() {
        assertSecureKeyboard("OpenSSH private key", password = true, multiline = true)
    }

    @Test
    fun passwordTypingUpdatesForm() {
        val target = composeRule.activity.viewModel
        target.onAuthMethodChange(ConnectAuthMethod.PASSWORD)
        composeRule.waitForIdle()
        typeSensitiveText("SSH password", multiline = false)
        awaitFormValue { it.password == "abcdef" }
        captureFullScreen("den-password-typed.png")
        captureScreenshot("shot-password-typing.png")
        target.onPasswordChange("")
    }

    @Test
    fun passphraseTypingUpdatesForm() {
        val target = composeRule.activity.viewModel
        typeSensitiveText("Private-key passphrase (optional)", multiline = false)
        awaitFormValue { it.passphrase == "abcdef" }
        target.onPassphraseChange("")
    }

    @Test
    fun privateKeyTypingPreservesNewlines() {
        val target = composeRule.activity.viewModel
        typeSensitiveText("OpenSSH private key", multiline = true)
        awaitFormValue { it.privateKey == "abc\ndef" }
        captureFullScreen("den-private-key-typed.png")
        captureScreenshot("shot-private-key-typing.png")
        target.onPrivateKeyChange("")
    }

    private fun assertSecureKeyboard(label: String, password: Boolean, multiline: Boolean) {
        focusSensitiveField(label)
        Thread.sleep(750)
        val editor = currentEditorInfo()
        val inputType = editor.inputType
        val inputId = when (label) {
            "OpenSSH private key" -> R.id.connect_private_key_input
            "Private-key passphrase (optional)" -> R.id.connect_passphrase_input
            "SSH password" -> R.id.connect_password_input
            else -> throw AssertionError("unknown secure field: $label")
        }
        val input = composeRule.activity.findViewById<View>(inputId)
        assertFalse("View state saving is enabled for $label", input.isSaveEnabled)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO, input.importantForAutofill)
        }
        assertEquals("de.pandale.den.android", editor.packageName)
        assertTrue(
            "IME personalized learning is enabled for $label",
            editor.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0,
        )
        assertEquals(EditorInfo.TYPE_CLASS_TEXT, inputType and EditorInfo.TYPE_MASK_CLASS)
        assertEquals(multiline, inputType and EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE != 0)
        assertTrue(
            "IME suggestions are enabled for $label: 0x${inputType.toString(16)}",
            inputType and EditorInfo.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0,
        )
        val forbiddenFlags = EditorInfo.TYPE_TEXT_FLAG_AUTO_COMPLETE or
            EditorInfo.TYPE_TEXT_FLAG_AUTO_CORRECT or
            EditorInfo.TYPE_TEXT_FLAG_ENABLE_TEXT_CONVERSION_SUGGESTIONS or
            EditorInfo.TYPE_TEXT_FLAG_ENABLE_TEXT_SUGGESTION_SELECTED or
            EditorInfo.TYPE_TEXT_FLAG_CAP_CHARACTERS or
            EditorInfo.TYPE_TEXT_FLAG_CAP_WORDS or
            EditorInfo.TYPE_TEXT_FLAG_CAP_SENTENCES
        assertEquals(
            "IME autocorrect, autocomplete, or capitalization is enabled for $label",
            0,
            inputType and forbiddenFlags,
        )
        if (password) {
            assertEquals(
                EditorInfo.TYPE_TEXT_VARIATION_PASSWORD,
                inputType and EditorInfo.TYPE_MASK_VARIATION,
            )
        }
        val evidenceName = when {
            multiline -> "private-key"
            label == "SSH password" -> "password"
            else -> "passphrase"
        }
        captureFullScreen("den-secure-$evidenceName.png")
    }

    private fun captureFullScreen(name: String) {
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("screencap -p /data/local/tmp/$name")
            .close()
    }

    private fun focusSensitiveField(label: String) {
        composeRule.onNodeWithText(label, useUnmergedTree = true).performScrollTo()
        composeRule.onNodeWithTag(label)
            .performScrollTo()
            .performTouchInput { click(center) }
        composeRule.waitForIdle()
    }

    private fun typeSensitiveText(label: String, multiline: Boolean) {
        focusSensitiveField(label)
        Thread.sleep(250)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.sendStringSync("abc")
        if (multiline) {
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
        }
        instrumentation.sendStringSync("def")
        composeRule.waitForIdle()
    }

    private fun awaitFormValue(predicate: (ConnectFormState) -> Boolean) {
        val target = composeRule.activity.viewModel
        val deadline = System.currentTimeMillis() + 10_000
        while (!predicate(target.state.value.form)) {
            if (System.currentTimeMillis() >= deadline) {
                throw AssertionError("form value did not update")
            }
            Thread.sleep(50)
        }
    }

    private fun currentEditorInfo(): EditorState {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val dump = ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand("dumpsys input_method"),
        ).bufferedReader().use { it.readText() }
        val lines = dump.lineSequence().toList()
        val start = lines.indexOfLast { it.trim().startsWith("curEditorInfo:") }
        if (start < 0) {
            throw AssertionError("current EditorInfo is unavailable")
        }
        val block = lines.drop(start + 1).take(24)
        val inputLine = block.firstOrNull { it.contains("inputType=") }
            ?: throw AssertionError("current EditorInfo has no inputType")
        val imeLine = block.firstOrNull { it.contains("imeOptions=") }
            ?: throw AssertionError("current EditorInfo has no imeOptions")
        val packageLine = block.firstOrNull { it.contains("packageName=") }
            ?: throw AssertionError("current EditorInfo has no packageName")
        val inputType = inputLine.substringAfter("inputType=")
            .substringBefore(" ")
            .trim()
            .removePrefix("0x")
            .toInt(16)
        val imeOptions = imeLine.substringAfter("imeOptions=")
            .substringBefore(" ")
            .trim()
            .removePrefix("0x")
            .toInt(16)
        return EditorState(
            packageName = packageLine.substringAfter("packageName=").substringBefore(" ").trim(),
            inputType = inputType,
            imeOptions = imeOptions,
        )
    }

    private data class EditorState(
        val packageName: String,
        val inputType: Int,
        val imeOptions: Int,
    )

    private fun captureScreenshot(name: String) {
        val image = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val directory = File(externalFilesDir(), "den-e2e-evidence")
        if (!directory.isDirectory && !directory.mkdirs()) {
            throw IllegalStateException("cannot create evidence dir: ${directory.absolutePath}")
        }
        File(directory, name).outputStream().use { output ->
            if (!image.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                throw IllegalStateException("cannot encode screenshot: $name")
            }
        }
    }

    private fun externalFilesDir(): File {
        return InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null)
            ?: throw IllegalStateException("external files dir unavailable")
    }
}
