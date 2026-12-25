package de.pandale.den.android.ui

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalMouseWheelTest {
    @Test
    fun reportsSgrWheelAtOneBasedCell() {
        assertArrayEquals(
            "\u001b[<64;7;13M".encodeToByteArray(),
            sgrWheelReport(7, 13, true),
        )
        assertArrayEquals(
            "\u001b[<65;7;13M".encodeToByteArray(),
            sgrWheelReport(7, 13, false),
        )
    }

    @Test
    fun reportsSgrLeftButtonPressAndReleaseAtOneBasedCell() {
        assertArrayEquals(
            "\u001b[<0;7;13M\u001b[<0;7;13m".encodeToByteArray(),
            sgrMouseClickReport(7, 13),
        )
    }

    @Test
    fun accumulatesWholeRowsInBothDirections() {
        val accumulator = WheelStepAccumulator(10f)
        assertEquals(0, accumulator.advance(9f))
        assertEquals(1, accumulator.advance(1f))
        assertEquals(2, accumulator.advance(25f))
        assertEquals(-2, accumulator.advance(-25f))
        assertEquals(0, accumulator.advance(0f))
    }

    @Test
    fun reversingTravelCancelsPendingRows() {
        val accumulator = WheelStepAccumulator(10f)
        assertEquals(1, accumulator.advance(15f))
        assertEquals(-1, accumulator.advance(-15f))
        assertEquals(0, accumulator.advance(0f))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidCell() {
        sgrWheelReport(0, 1, true)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidRowHeight() {
        WheelStepAccumulator(0f)
    }
}
