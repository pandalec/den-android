package de.pandale.den.android.ui

import org.connectbot.terminal.SelectionController
import org.connectbot.terminal.SelectionMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DenViewModelSelectionTest {
    private class FakeSelectionController : SelectionController {
        var active = false
        val calls = mutableListOf<String>()

        override val isSelectionActive: Boolean
            get() = active

        override fun startSelection(mode: SelectionMode) {
            calls += "start:$mode"
            active = true
        }

        override fun toggleSelection() {
            calls += "toggle"
        }

        override fun moveSelectionUp() {
            calls += "up"
        }

        override fun moveSelectionDown() {
            calls += "down"
        }

        override fun moveSelectionLeft() {
            calls += "left"
        }

        override fun moveSelectionRight() {
            calls += "right"
        }

        override fun toggleSelectionMode() {
            calls += "toggleMode"
        }

        override fun setSelectionMode(mode: SelectionMode) {
            calls += "setMode:$mode"
        }

        override fun selectAll() {
            calls += "selectAll"
        }

        override fun finishSelection() {
            calls += "finish"
        }

        override fun copySelection(): String {
            calls += "copy"
            active = false
            return "selected text"
        }

        override fun clearSelection() {
            calls += "clear"
            active = false
        }
    }

    @Test
    fun selectStartsCharacterSelection() {
        val target = DenViewModel()
        val controller = FakeSelectionController()
        target.onSelectionControllerAvailable(controller)

        target.onExtraKeyPress(ExtraKey.SELECT)

        assertEquals(listOf("start:CHARACTER"), controller.calls)
        assertTrue(target.selectionActive())
    }

    @Test
    fun selectAgainClearsTheSelection() {
        val target = DenViewModel()
        val controller = FakeSelectionController()
        target.onSelectionControllerAvailable(controller)
        target.onExtraKeyPress(ExtraKey.SELECT)

        target.onExtraKeyPress(ExtraKey.SELECT)

        assertEquals(listOf("start:CHARACTER", "clear"), controller.calls)
        assertFalse(target.selectionActive())
    }

    @Test
    fun arrowsMoveTheSelectionWhenActive() {
        val target = DenViewModel()
        val controller = FakeSelectionController()
        target.onSelectionControllerAvailable(controller)
        target.onExtraKeyPress(ExtraKey.SELECT)

        target.onExtraKeyPress(ExtraKey.UP)
        target.onExtraKeyPress(ExtraKey.DOWN)
        target.onExtraKeyPress(ExtraKey.LEFT)
        target.onExtraKeyPress(ExtraKey.RIGHT)

        assertEquals(
            listOf("start:CHARACTER", "up", "down", "left", "right"),
            controller.calls,
        )
    }

    @Test
    fun arrowsDoNotTouchTheControllerWhenInactive() {
        val target = DenViewModel()
        val controller = FakeSelectionController()
        target.onSelectionControllerAvailable(controller)

        target.onExtraKeyPress(ExtraKey.UP)
        target.onExtraKeyPress(ExtraKey.LEFT)

        assertTrue(controller.calls.isEmpty())
    }

    @Test
    fun copyCopiesAndClearsWhenActive() {
        val target = DenViewModel()
        val controller = FakeSelectionController()
        target.onSelectionControllerAvailable(controller)
        target.onExtraKeyPress(ExtraKey.SELECT)

        target.onExtraKeyPress(ExtraKey.COPY)

        assertEquals(listOf("start:CHARACTER", "copy"), controller.calls)
        assertFalse(target.selectionActive())
    }

    @Test
    fun copyWithoutSelectionShowsHint() {
        val target = DenViewModel()
        val controller = FakeSelectionController()
        target.onSelectionControllerAvailable(controller)

        target.onExtraKeyPress(ExtraKey.COPY)

        assertTrue(controller.calls.isEmpty())
        assertEquals("No selection active - press SEL first", target.state.value.errorText)
    }

    @Test
    fun selectWithoutControllerShowsHint() {
        val target = DenViewModel()

        target.onExtraKeyPress(ExtraKey.SELECT)

        assertEquals("Terminal is not ready", target.state.value.errorText)
    }

    @Test
    fun escClearsSelectionWhenActive() {
        val target = DenViewModel()
        val controller = FakeSelectionController()
        target.onSelectionControllerAvailable(controller)
        target.onExtraKeyPress(ExtraKey.SELECT)

        target.onExtraKeyPress(ExtraKey.ESC)

        assertEquals(listOf("start:CHARACTER", "clear"), controller.calls)
        assertFalse(target.selectionActive())
    }

    @Test
    fun escDoesNotTouchControllerWhenInactive() {
        val target = DenViewModel()
        val controller = FakeSelectionController()
        target.onSelectionControllerAvailable(controller)

        target.onExtraKeyPress(ExtraKey.ESC)

        assertTrue(controller.calls.isEmpty())
    }
}
