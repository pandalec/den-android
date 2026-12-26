package de.pandale.den.android

import android.content.ClipData
import android.content.ClipboardManager
import android.util.Base64
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.pandale.den.android.ui.AndroidClipboardPort
import de.pandale.den.android.ui.ClipboardContent
import java.io.File
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DenClipboardAcceptanceTest {
    @get:Rule
    val activityRule = ActivityScenarioRule(DenEmulatorTestActivity::class.java)

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val clipboard = context.getSystemService(ClipboardManager::class.java)
    private val port = AndroidClipboardPort(context)

    @Before
    fun clearClipboard() {
        clipboard.setPrimaryClip(ClipData.newPlainText("test", ""))
    }

    @After
    fun cleanClipboardFiles() {
        clipboard.setPrimaryClip(ClipData.newPlainText("test", ""))
        File(context.cacheDir, "clipboard").deleteRecursively()
    }

    @Test
    fun textRoundTripUsesAndroidClipboard() {
        port.copyText("copied from den")

        val content = port.read()

        assertEquals(ClipboardContent.Text("copied from den"), content)
        assertEquals("copied from den", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
    }

    @Test
    fun imageRoundTripUsesReadableFileProviderUriAndExactBytes() {
        val bytes = byteArrayOf(
            0x89.toByte(),
            0x50,
            0x4e,
            0x47,
            0x0d,
            0x0a,
            0x1a,
            0x0a,
            0x01,
            0x02,
            0x03,
        )
        val encoded = Base64.encodeToString(bytes, Base64.NO_WRAP)

        port.copyImage("image/png", encoded)

        val clip = clipboard.primaryClip
        assertNotNull(clip)
        assertEquals("image/png", clip?.description?.getMimeType(0))
        val uri = clip?.getItemAt(0)?.uri
        assertNotNull(uri)
        assertEquals("${context.packageName}.clipboard", uri?.authority)
        val decoded = context.contentResolver.openInputStream(uri!!).use { input ->
            input?.readBytes()
        }
        assertArrayEquals(bytes, decoded)
        assertEquals(ClipboardContent.Image("image/png", encoded), port.read())
        assertTrue(File(context.cacheDir, "clipboard").listFiles()?.isNotEmpty() == true)
    }

    @Test
    fun hasImageReflectsClipboardContentWithoutReadingBytes() {
        port.copyText("plain text")
        assertFalse(port.hasImage())

        val encoded = Base64.encodeToString(byteArrayOf(0x89.toByte(), 0x50), Base64.NO_WRAP)
        port.copyImage("image/png", encoded)
        assertTrue(port.hasImage())
    }
}
