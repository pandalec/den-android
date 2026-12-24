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
import de.pandale.den.android.ssh.OpenSshPublicKey
import de.pandale.den.android.ssh.SharedPreferencesDenHostKeyStore
import de.pandale.den.android.ui.ConnectAuthMethod
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val PROMPT_HOST = "10.10.10.12"
private const val PROMPT_PORT = 22
private const val PROMPT_FINGERPRINT = "SHA256:QAV4uirSCZyNKQdNdEDooLfbsf1QtIMRJRXI1GzOef8"

@RunWith(AndroidJUnit4::class)
class DenHostKeyPromptAcceptanceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<DenHostKeyPromptTestActivity>()

    @Test
    fun hostKeyPromptShowsFingerprintAndAcknowledges() {
        val activity = composeRule.activity
        val target = activity.viewModel
        target.onHostChange(PROMPT_HOST)
        target.onPortChange(PROMPT_PORT.toString())
        target.onUsernameChange("panda")
        target.onAuthMethodChange(ConnectAuthMethod.PASSWORD)
        target.onPrivateKeyChange("")
        target.onHostKeyChange("")
        target.onPasswordChange("secret")
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Connect", useUnmergedTree = true)
            .performScrollTo()
            .performClick()
        awaitUntil { target.state.value.hostKeyPrompt != null && !target.state.value.busy }
        composeRule.waitForIdle()

        assertEquals(PROMPT_FINGERPRINT, target.state.value.hostKeyPrompt?.fingerprint)
        composeRule.onNodeWithText("Acknowledge server host key", useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule.onNodeWithText("Fingerprint: $PROMPT_FINGERPRINT", useUnmergedTree = true)
            .assertIsDisplayed()
        captureScreenshot("shot-host-key-acknowledgment.png")

        composeRule.onNodeWithText("Acknowledge and connect", useUnmergedTree = true)
            .performClick()
        awaitUntil {
            activity.attempts == 2 && target.state.value.connectError == "stop" && !target.state.value.busy
        }

        assertEquals(activity.presentedKey, activity.hostKeyStore.load(PROMPT_HOST, PROMPT_PORT))
        assertNull(target.state.value.hostKeyPrompt)
    }

    @Test
    fun sharedPreferencesStorePersistsPublicKeyAcrossInstances() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SharedPreferencesDenHostKeyStore(context)
        val key = OpenSshPublicKey.parse("ssh-ed25519 AQID")
        val port = 22222
        store.remove(PROMPT_HOST, port)
        try {
            store.save(PROMPT_HOST, port, key)

            val reloaded = SharedPreferencesDenHostKeyStore(context).load(PROMPT_HOST, port)

            assertEquals(key, reloaded)
        } finally {
            store.remove(PROMPT_HOST, port)
        }
    }

    private fun awaitUntil(predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!predicate()) {
            if (System.currentTimeMillis() >= deadline) {
                throw AssertionError("host key prompt state did not settle")
            }
            Thread.sleep(50)
        }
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
