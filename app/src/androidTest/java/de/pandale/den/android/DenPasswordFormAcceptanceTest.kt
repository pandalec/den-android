package de.pandale.den.android

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.pandale.den.android.ui.ConnectField
import de.pandale.den.android.ui.ConnectFieldError
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
