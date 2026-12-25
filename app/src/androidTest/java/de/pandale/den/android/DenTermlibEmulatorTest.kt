package de.pandale.den.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.pandale.den.android.ui.TermlibTerminalFactory
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import org.connectbot.terminal.TerminalDimensions
import org.connectbot.terminal.TerminalEmulator
import org.connectbot.terminal.UrlScanScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

// Values mirror libvterm vterm_keycodes.h; wrong values dispatch the wrong key or modifier.
private const val MOD_CTRL = 4
private const val KEY_ENTER = 1
private const val KEY_UP = 5

@RunWith(AndroidJUnit4::class)
class DenTermlibEmulatorTest {

    private class Capture {
        val input = ConcurrentLinkedQueue<ByteArray>()
        val inputBytes = AtomicInteger()
        val resizes = ConcurrentLinkedQueue<TerminalDimensions>()
        val clipboardCopies = ConcurrentLinkedQueue<String>()

        fun inputText(): String {
            val chunks = input.toList()
            val total = chunks.sumOf { it.size }
            val joined = ByteArray(total)
            var offset = 0
            for (chunk in chunks) {
                chunk.copyInto(joined, offset)
                offset += chunk.size
            }
            return String(joined, Charsets.UTF_8)
        }
    }

    private fun newEmulator(capture: Capture): TerminalEmulator {
        val terminal = TermlibTerminalFactory().create(
            session = "termlib-test",
            onKeyboardInput = { data ->
                capture.input.add(data)
                capture.inputBytes.addAndGet(data.size)
            },
            onResize = { dimensions -> capture.resizes.add(dimensions) },
            onClipboardCopy = { text -> capture.clipboardCopies.add(text) },
        )
        return terminal.emulator ?: throw AssertionError("termlib emulator unavailable")
    }

    private fun awaitInputText(capture: Capture, minimumBytes: Int, timeoutMs: Long = 15_000): String {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (capture.inputBytes.get() >= minimumBytes) {
                Thread.sleep(150)
                return capture.inputText()
            }
            Thread.sleep(25)
        }
        return capture.inputText()
    }

    private fun awaitUrls(
        emulator: TerminalEmulator,
        timeoutMs: Long = 30_000,
        predicate: (List<String>) -> Boolean,
    ): List<String> {
        val deadline = System.currentTimeMillis() + timeoutMs
        var urls = emptyList<String>()
        while (System.currentTimeMillis() < deadline) {
            urls = emulator.getUrls(UrlScanScope.ScreenAndScrollback).map { it.url }
            if (predicate(urls)) {
                return urls
            }
            Thread.sleep(100)
        }
        return urls
    }

    @Test
    fun vtOutputIsParsedAndUrlsAreFound() {
        val capture = Capture()
        val emulator = newEmulator(capture)
        try {
            emulator.writeInput(
                "\u001b[31mred\u001b[0m see https://example.com/den\u001b[K\r\nsecond line\r\n".toByteArray(),
            )
            val urls = awaitUrls(emulator) { found -> found.any { it.startsWith("https://example.com/den") } }
            assertTrue("urls=$urls", urls.any { it.startsWith("https://example.com/den") })
        } finally {
            emulator.close()
        }
    }

    @Test
    fun specialKeysProduceExpectedInputBytes() {
        val capture = Capture()
        val emulator = newEmulator(capture)
        try {
            emulator.dispatchKey(0, KEY_UP)
            emulator.dispatchKey(0, KEY_ENTER)
            emulator.dispatchCharacter(MOD_CTRL, 'c'.code)
            emulator.dispatchCharacter(0, 'a'.code)
            val expected = byteArrayOf(0x1b, '['.code.toByte(), 'A'.code.toByte(), 0x0d, 0x03, 'a'.code.toByte())
            val actual = awaitInputText(capture, expected.size)
            assertEquals(String(expected, Charsets.UTF_8), actual)
        } finally {
            emulator.close()
        }
    }

    @Test
    fun bracketedPasteWrapsOnlyWhenModeEnabled() {
        val plain = Capture()
        val plainEmulator = newEmulator(plain)
        try {
            plainEmulator.pasteText("echo hi")
            assertEquals("echo hi", awaitInputText(plain, "echo hi".length))
        } finally {
            plainEmulator.close()
        }

        val wrapped = Capture()
        val wrappedEmulator = newEmulator(wrapped)
        try {
            wrappedEmulator.writeInput("\u001b[?2004h".toByteArray())
            wrappedEmulator.pasteText("echo hi")
            val expected = "\u001b[200~echo hi\u001b[201~"
            assertEquals(expected, awaitInputText(wrapped, expected.length))
        } finally {
            wrappedEmulator.close()
        }
    }

    @Test
    fun resizeCallbackReportsRowsColumnsAndPixels() {
        val capture = Capture()
        val emulator = newEmulator(capture)
        try {
            emulator.setCellPixelSize(8, 16)
            emulator.resize(33, 101)
            val deadline = System.currentTimeMillis() + 15_000
            var matched: TerminalDimensions? = null
            while (System.currentTimeMillis() < deadline) {
                matched = capture.resizes.firstOrNull { it.rows == 33 }
                if (matched != null) {
                    break
                }
                Thread.sleep(25)
            }
            val dimensions = matched ?: throw AssertionError("no resize callback with rows=33: ${capture.resizes.toList()}")
            assertEquals(33, dimensions.rows)
            assertEquals(101, dimensions.columns)
            assertEquals(101 * 8, dimensions.widthPixels)
            assertEquals(33 * 16, dimensions.heightPixels)
        } finally {
            emulator.close()
        }
    }

    @Test
    fun osc52CopyIsDecodedAndForwarded() {
        val capture = Capture()
        val emulator = newEmulator(capture)
        try {
            emulator.writeInput("\u001b]52;c;aGVsbG8gZnJvbSByZW1vdGU=\u0007".toByteArray())
            val deadline = System.currentTimeMillis() + 15_000
            while (capture.clipboardCopies.isEmpty() && System.currentTimeMillis() < deadline) {
                Thread.sleep(25)
            }
            assertEquals(listOf("hello from remote"), capture.clipboardCopies.toList())
        } finally {
            emulator.close()
        }
    }

    @Test
    fun scrollbackIsCappedAt1000Lines() {
        val capture = Capture()
        val emulator = newEmulator(capture)
        try {
            val text = buildString {
                for (index in 1..1500) {
                    if (index > 1) {
                        append("\r\n")
                    }
                    val padded = index.toString().padStart(4, '0')
                    append("line")
                    append(padded)
                    append(" https://example.com/")
                    append(padded)
                }
            }
            emulator.writeInput(text.toByteArray())
            val urls = awaitUrls(emulator) { found -> found.any { it.endsWith("/1500") } }
            assertTrue("newest line missing, retained=${urls.size}", urls.any { it.endsWith("/1500") })
            assertFalse("oldest line was not evicted", urls.any { it.endsWith("/0001") })
            assertTrue("retained=${urls.size} exceeds screen plus 1000 scrollback lines", urls.size <= 1024)
            assertTrue("retained=${urls.size} below the 1000 line scrollback cap", urls.size >= 1000)
        } finally {
            emulator.close()
        }
    }
}
