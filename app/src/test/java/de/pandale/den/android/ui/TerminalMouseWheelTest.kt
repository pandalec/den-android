package de.pandale.den.android.ui

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test
    fun verticalDragBeyondSlopStartsWheelWithoutSelection() {
        val gate = WheelGestureGate(touchSlopSquared = 100f)
        gate.onDown()

        assertEquals(WheelDecision.Track, gate.onMove(0f, 5f, selectionActive = false))
        val decision = gate.onMove(0f, 20f, selectionActive = false)

        assertEquals(WheelDecision.StartWheel(25f), decision)
        assertTrue(gate.dragging)
        assertEquals(WheelDecision.WheelDelta, gate.onMove(0f, 3f, selectionActive = false))
    }

    @Test
    fun horizontalDragBeyondSlopBailsToTerminal() {
        val gate = WheelGestureGate(touchSlopSquared = 100f)
        gate.onDown()

        assertEquals(WheelDecision.Bail, gate.onMove(50f, 2f, selectionActive = false))
        assertFalse(gate.dragging)
    }

    @Test
    fun activeSelectionBailsBeforeAnyInterception() {
        val gate = WheelGestureGate(touchSlopSquared = 100f)
        gate.onDown()

        assertEquals(WheelDecision.Bail, gate.onMove(0f, 50f, selectionActive = true))
        assertFalse(gate.dragging)
    }

    @Test
    fun selectionBecomingActiveMidDragStopsInterception() {
        val gate = WheelGestureGate(touchSlopSquared = 100f)
        gate.onDown()
        assertEquals(WheelDecision.StartWheel(25f), gate.onMove(0f, 25f, selectionActive = false))

        assertEquals(WheelDecision.Bail, gate.onMove(0f, 5f, selectionActive = true))
    }

    @Test
    fun tapUpReportsClickOnlyWithoutSelectionOrDrag() {
        val gate = WheelGestureGate(touchSlopSquared = 100f)
        gate.onDown()
        gate.onMove(0f, 2f, selectionActive = false)

        assertTrue(gate.onUp(selectionActive = false, clickAvailable = true))
        assertFalse(gate.onUp(selectionActive = true, clickAvailable = true))
        assertFalse(gate.onUp(selectionActive = false, clickAvailable = false))
    }

    @Test
    fun dragUpNeverReportsClick() {
        val gate = WheelGestureGate(touchSlopSquared = 100f)
        gate.onDown()
        gate.onMove(0f, 25f, selectionActive = false)

        assertFalse(gate.onUp(selectionActive = false, clickAvailable = true))
    }
}
