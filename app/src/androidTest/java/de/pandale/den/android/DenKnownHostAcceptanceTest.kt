package de.pandale.den.android

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.pandale.den.android.ui.ConnectAuthMethod
import de.pandale.den.android.ui.DenPage
import de.pandale.den.android.ui.KnownHost
import de.pandale.den.android.ui.SharedPreferencesKnownHostStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val KNOWN_HOST = "10.10.10.12"
private const val KNOWN_PORT = 22
private const val KNOWN_USERNAME = "panda"
private const val KNOWN_KEY =
    "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIMuE/9Eu5hFyPfJKfZmcV2TdbgDvDcKrw9HkVEFRwZ8h"

@RunWith(AndroidJUnit4::class)
class DenKnownHostAcceptanceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<DenKnownHostTestActivity>()

    companion object {
        @JvmStatic
        @BeforeClass
        fun resetStore() {
            val store = SharedPreferencesKnownHostStore(
                InstrumentationRegistry.getInstrumentation().targetContext,
            )
            store.loadAll().forEach { entry -> store.remove(entry.host, entry.port) }
        }
    }

    @Test
    fun successfulConnectPersistsSelectsAndDeletesKnownHostWithoutCredentials() {
        val activity = composeRule.activity
        val target = activity.viewModel
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SharedPreferencesKnownHostStore(context)
        try {
            target.onHostChange(KNOWN_HOST)
            target.onPortChange(KNOWN_PORT.toString())
            target.onUsernameChange(KNOWN_USERNAME)
            target.onAuthMethodChange(ConnectAuthMethod.PASSWORD)
            target.onHostKeyChange(KNOWN_KEY)
            target.onPasswordChange("synthetic-password")
            composeRule.waitForIdle()

            composeRule.onNodeWithText("Connect", useUnmergedTree = true)
                .performScrollTo()
                .performClick()
            awaitUntil { target.state.value.page == DenPage.WORKSPACES && !target.state.value.busy }

            val expected = KnownHost(
                KNOWN_HOST,
                KNOWN_PORT,
                KNOWN_USERNAME,
                ConnectAuthMethod.PASSWORD,
                KNOWN_KEY,
            )
            assertEquals(listOf(expected), target.state.value.knownHosts)
            assertEquals(listOf(expected), SharedPreferencesKnownHostStore(context).loadAll())
            assertEquals("", target.state.value.form.password)

            composeRule.onNodeWithText("Disconnect", useUnmergedTree = true)
                .performClick()
            awaitUntil { target.state.value.page == DenPage.CONNECT && !target.state.value.busy }
            composeRule.onNodeWithText("Known hosts", useUnmergedTree = true).assertIsDisplayed()
            composeRule.onNodeWithText("$KNOWN_HOST:$KNOWN_PORT", useUnmergedTree = true)
                .performScrollTo()
                .assertIsDisplayed()
            captureScreenshot("shot-known-host.png")

            target.onPasswordChange("synthetic-password-two")
            target.onPrivateKeyChange("synthetic-private-key")
            target.onPassphraseChange("synthetic-passphrase")
            composeRule.waitForIdle()
            composeRule.onNode(
                hasAnyDescendant(hasText("$KNOWN_HOST:$KNOWN_PORT")) and hasClickAction(),
                useUnmergedTree = true,
            ).performScrollTo().performClick()
            composeRule.waitForIdle()

            val selected = target.state.value.form
            assertEquals(KNOWN_HOST, selected.host)
            assertEquals(KNOWN_PORT.toString(), selected.port)
            assertEquals(KNOWN_USERNAME, selected.username)
            assertEquals(ConnectAuthMethod.PASSWORD, selected.authMethod)
            assertEquals(KNOWN_KEY, selected.hostKey)
            assertEquals("", selected.password)
            assertEquals("", selected.privateKey)
            assertEquals("", selected.passphrase)
            assertTrue(selected.errors.isEmpty())
            assertNull(target.state.value.connectError)

            composeRule.onNodeWithText("Remove", useUnmergedTree = true)
                .performScrollTo()
                .performClick()
            composeRule.waitForIdle()
            assertTrue(target.state.value.knownHosts.isEmpty())
            assertTrue(SharedPreferencesKnownHostStore(context).loadAll().isEmpty())
        } finally {
            target.onPasswordChange("")
            target.onPrivateKeyChange("")
            target.onPassphraseChange("")
            store.loadAll().forEach { entry -> store.remove(entry.host, entry.port) }
        }
    }

    private fun awaitUntil(predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 15_000
        while (!predicate()) {
            if (System.currentTimeMillis() >= deadline) {
                throw AssertionError("known host state did not settle")
            }
            Thread.sleep(50)
        }
        composeRule.waitForIdle()
    }

    private fun captureScreenshot(name: String) {
        composeRule.waitForIdle()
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
