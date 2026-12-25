package de.pandale.den.android.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalMouseModeTrackerTest {
    private val esc = 27.toChar()
    private val bel = 7.toChar()

    private fun bytes(value: String): ByteArray = value.toByteArray(Charsets.US_ASCII)

    private fun escape(value: String): ByteArray = bytes("$esc$value")

    @Test
    fun sgrAndTrackingModeAreBothRequired() {
        val tracker = TerminalMouseModeTracker()

        assertFalse(tracker.accept("s", escape("[?1006h")))
        assertFalse(tracker.enabled("s"))
        assertTrue(tracker.accept("s", escape("[?1000h")))
        assertTrue(tracker.enabled("s"))
        assertFalse(tracker.accept("s", escape("[?1006l")))
        assertFalse(tracker.enabled("s"))
        assertTrue(tracker.accept("s", escape("[?1006h")))
        assertFalse(tracker.accept("s", escape("[?1000l")))
        assertFalse(tracker.enabled("s"))
    }

    @Test
    fun everyTrackingModeQualifies() {
        val tracker = TerminalMouseModeTracker()

        for (mode in listOf(1000, 1002, 1003)) {
            val session = "s$mode"
            assertFalse(tracker.accept(session, escape("[?${mode}h")))
            assertTrue(tracker.accept(session, escape("[?1006h")))
            assertTrue(tracker.enabled(session))
        }
    }

    @Test
    fun disablesAffectOnlyNamedModes() {
        val tracker = TerminalMouseModeTracker()

        assertTrue(tracker.accept("s", escape("[?1000;1002;1006h")))
        assertTrue(tracker.accept("s", escape("[?1000l")))
        assertTrue(tracker.enabled("s"))
        assertFalse(tracker.accept("s", escape("[?1002l")))
        assertFalse(tracker.enabled("s"))
        assertTrue(tracker.accept("s", escape("[?1003h")))
        assertFalse(tracker.accept("s", escape("[?1006l")))
        assertFalse(tracker.enabled("s"))
        assertTrue(tracker.accept("s", escape("[?1006h")))
        assertFalse(tracker.accept("s", escape("[?1003l")))
    }

    @Test
    fun combinedParameterListsSetAndResetTogether() {
        val tracker = TerminalMouseModeTracker()

        assertFalse(tracker.accept("s", escape("[?1000;1002h")))
        assertTrue(tracker.accept("s", escape("[?1006;1003h")))
        assertFalse(tracker.accept("s", escape("[?1000;1002;1003;1006l")))
        assertFalse(tracker.enabled("s"))
        assertTrue(tracker.accept("s", escape("[?9999;1006;1000h")))
        assertTrue(tracker.enabled("s"))
    }

    @Test
    fun sequencesCanSplitAcrossSingleByteChunks() {
        val tracker = TerminalMouseModeTracker()
        val enable = escape("[?1000;1006h")
        val disable = escape("[?1006l")

        enable.forEachIndexed { index, byte ->
            val result = tracker.accept("s", byteArrayOf(byte))
            if (index == enable.lastIndex) {
                assertTrue(result)
            } else {
                assertFalse(result)
            }
        }
        assertTrue(tracker.enabled("s"))

        disable.forEachIndexed { index, byte ->
            val result = tracker.accept("s", byteArrayOf(byte))
            if (index == disable.lastIndex) {
                assertFalse(result)
            } else {
                assertTrue(result)
            }
        }
        assertFalse(tracker.enabled("s"))
    }

    @Test
    fun sequencesCanSplitAtAnyTwoChunkBoundary() {
        val sequence = escape("[?1002;1006h")

        for (split in 0..sequence.size) {
            val tracker = TerminalMouseModeTracker()
            tracker.accept("s", sequence.copyOfRange(0, split))
            assertTrue(tracker.accept("s", sequence.copyOfRange(split, sequence.size)))
            assertTrue(tracker.enabled("s"))
        }
    }

    @Test
    fun emptyChunksPreserveCurrentState() {
        val tracker = TerminalMouseModeTracker()

        assertFalse(tracker.accept("s", ByteArray(0)))
        assertFalse(tracker.accept("s", escape("[?1000;")))
        assertFalse(tracker.accept("s", ByteArray(0)))
        assertTrue(tracker.accept("s", bytes("1006h")))
        assertTrue(tracker.accept("s", ByteArray(0)))
    }

    @Test
    fun escapeCResetsModesEvenWhenSplit() {
        val tracker = TerminalMouseModeTracker()

        assertTrue(tracker.accept("s", escape("[?1000;1006h")))
        assertTrue(tracker.accept("s", escape("")))
        assertFalse(tracker.accept("s", bytes("c")))
        assertFalse(tracker.enabled("s"))
        assertTrue(tracker.accept("s", escape("[?1002;1006h")))
        assertFalse(tracker.accept("s", escape("c")))
    }

    @Test
    fun resetDropsPartialSequence() {
        val tracker = TerminalMouseModeTracker()

        assertFalse(tracker.accept("s", escape("[?1000;")))
        assertFalse(tracker.accept("s", escape("c")))
        assertFalse(tracker.accept("s", bytes("1006h")))
        assertFalse(tracker.enabled("s"))
    }

    @Test
    fun oscContentsCannotChangeModes() {
        val tracker = TerminalMouseModeTracker()
        val fakeEnable = bytes("$esc]0;${esc}[?1000;1006h${esc}c$bel")
        val fakeDisable = bytes("$esc]0;${esc}[?1000;1006l${esc}c$bel")

        assertFalse(tracker.accept("s", fakeEnable))
        assertFalse(tracker.enabled("s"))
        assertTrue(tracker.accept("s", escape("[?1000;1006h")))
        assertTrue(tracker.accept("s", fakeDisable))
        assertTrue(tracker.enabled("s"))
    }

    @Test
    fun oscStringTerminatorCanSplitAcrossChunks() {
        val tracker = TerminalMouseModeTracker()

        assertFalse(tracker.accept("s", bytes("$esc]0;${esc}[?1000;1006h$esc")))
        assertFalse(tracker.accept("s", bytes("\\")))
        assertFalse(tracker.enabled("s"))
        assertTrue(tracker.accept("s", escape("[?1002;1006h")))
    }

    @Test
    fun dcsContentsCannotChangeModes() {
        val tracker = TerminalMouseModeTracker()
        val fakeEnable = bytes("${esc}P${esc}[?1000;1006h${esc}c${esc}\\")
        val fakeDisable = bytes("${esc}P${esc}[?1000;1006l${esc}\\")

        assertFalse(tracker.accept("s", fakeEnable))
        assertFalse(tracker.enabled("s"))
        assertTrue(tracker.accept("s", escape("[?1000;1006h")))
        assertTrue(tracker.accept("s", fakeDisable))
        assertTrue(tracker.enabled("s"))
    }

    @Test
    fun dcsStringTerminatorCanSplitAcrossChunks() {
        val tracker = TerminalMouseModeTracker()

        assertFalse(tracker.accept("s", bytes("${esc}P${esc}[?1000;1006h$esc")))
        assertFalse(tracker.accept("s", bytes("\\")))
        assertFalse(tracker.enabled("s"))
        assertTrue(tracker.accept("s", escape("[?1003;1006h")))
    }

    @Test
    fun sessionsHaveIndependentModesAndPartialSequences() {
        val tracker = TerminalMouseModeTracker()

        assertFalse(tracker.accept("a", escape("[?1000;")))
        assertFalse(tracker.accept("b", escape("[?1006h")))
        assertTrue(tracker.accept("a", bytes("1006h")))
        assertFalse(tracker.enabled("b"))
        assertTrue(tracker.accept("b", escape("[?1002h")))
        assertTrue(tracker.enabled("a"))
        assertFalse(tracker.accept("a", escape("[?1000;1006l")))
        assertTrue(tracker.enabled("b"))
    }

    @Test
    fun retainRemovesUnlistedSessionsAndTheirPartialParsers() {
        val tracker = TerminalMouseModeTracker()

        assertFalse(tracker.accept("keep", escape("[?1000;")))
        assertTrue(tracker.accept("drop", escape("[?1000;1006h")))
        assertFalse(tracker.accept("partial", escape("[?1000;")))

        tracker.retain(setOf("keep"))

        assertFalse(tracker.enabled("drop"))
        assertFalse(tracker.enabled("partial"))
        assertTrue(tracker.accept("keep", bytes("1006h")))
        assertFalse(tracker.accept("partial", bytes("1006h")))
        assertTrue(tracker.enabled("keep"))
    }

    @Test
    fun resetClearsOnlyTheNamedSession() {
        val tracker = TerminalMouseModeTracker()
        assertTrue(tracker.accept("a", escape("[?1000;1006h")))
        assertTrue(tracker.accept("b", escape("[?1002;1006h")))
        assertTrue(tracker.accept("a", escape("[?1000;")))

        tracker.reset("a")

        assertFalse(tracker.enabled("a"))
        assertTrue(tracker.enabled("b"))
        assertFalse(tracker.accept("a", bytes("1006h")))
        assertTrue(tracker.accept("a", escape("[?1000;1006h")))
    }

    @Test
    fun clearRemovesModesAndPartialParsers() {
        val tracker = TerminalMouseModeTracker()

        assertTrue(tracker.accept("a", escape("[?1000;1006h")))
        assertFalse(tracker.accept("b", escape("[?1000;")))

        tracker.clear()

        assertFalse(tracker.enabled("a"))
        assertFalse(tracker.enabled("b"))
        assertFalse(tracker.accept("b", bytes("1006h")))
        assertFalse(tracker.accept("a", ByteArray(0)))
        assertTrue(tracker.accept("a", escape("[?1000;1006h")))
    }

    @Test
    fun nonPrivateMalformedAndOversizedSequencesAreIgnored() {
        val tracker = TerminalMouseModeTracker()
        val oversized = escape("[?") + bytes("9".repeat(4096)) + bytes("h")

        assertFalse(tracker.accept("s", escape("[1000;1006h")))
        assertFalse(tracker.accept("s", escape("[?1000;1006X")))
        assertFalse(tracker.accept("s", oversized))
        assertTrue(tracker.accept("s", escape("[?1000;1006h")))
        assertTrue(tracker.accept("s", escape("[1000;1006l")))
        assertTrue(tracker.enabled("s"))
    }

    @Test
    fun longStringContentsAreNotParsedAsCsi() {
        val tracker = TerminalMouseModeTracker()
        val content = ByteArray(8192) { 'x'.code.toByte() }
        val fake = bytes("$esc]") + content + bytes("${esc}[?1000;1006h$bel")

        assertFalse(tracker.accept("s", fake))
        assertTrue(tracker.accept("s", escape("[?1000;1006h")))
    }
}
