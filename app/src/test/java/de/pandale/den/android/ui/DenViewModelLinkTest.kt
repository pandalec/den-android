package de.pandale.den.android.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DenViewModelLinkTest {
    @Test
    fun validLinkTapEmitsALinkEvent() = runBlocking {
        val viewModel = DenViewModel()
        val events = mutableListOf<String>()
        val collector = launch(Dispatchers.Unconfined) {
            viewModel.linkEvents.take(1).toList(events)
        }
        viewModel.onLinkTapped("https://github.com/pandalec/den")
        withTimeout(2000) { collector.join() }
        assertEquals(listOf("https://github.com/pandalec/den"), events)
        assertNull(viewModel.state.value.errorText)
    }

    @Test
    fun invalidLinkTapShowsAnErrorAndEmitsNothing() = runBlocking {
        val viewModel = DenViewModel()
        val events = mutableListOf<String>()
        val collector = launch(Dispatchers.Unconfined) {
            viewModel.linkEvents.take(1).toList(events)
        }
        viewModel.onLinkTapped("javascript:alert(1)")
        assertEquals("Refusing to open an unsupported link", viewModel.state.value.errorText)
        try {
            withTimeout(300) { collector.join() }
        } catch (expected: kotlinx.coroutines.TimeoutCancellationException) {
            // no event may arrive for an invalid URL
        }
        assertTrue(events.isEmpty())
        collector.cancel()
    }

    @Test
    fun mailtoAndHttpLinksAreAccepted() = runBlocking {
        val viewModel = DenViewModel()
        val events = mutableListOf<String>()
        val collector = launch(Dispatchers.Unconfined) {
            viewModel.linkEvents.take(2).toList(events)
        }
        viewModel.onLinkTapped("mailto:panda@example.com")
        viewModel.onLinkTapped("http://example.com/plain")
        withTimeout(2000) { collector.join() }
        assertEquals(
            listOf("mailto:panda@example.com", "http://example.com/plain"),
            events,
        )
    }

    @Test
    fun linkOpenFailureSurfacesAnError() = runBlocking {
        val viewModel = DenViewModel()
        viewModel.onLinkOpenFailed("https://example.com/x")
        assertEquals(
            "No app on this device can open: https://example.com/x",
            viewModel.state.value.errorText,
        )
    }

    @Test
    fun pasteWithoutAnAttachedSessionDoesNothing() = runBlocking {
        val viewModel = DenViewModel()
        viewModel.pasteTerminalClipboard(null)
        viewModel.pasteTerminalClipboard("ws-one")
        assertNull(viewModel.state.value.errorText)
        assertEquals(DenPage.CONNECT, viewModel.state.value.page)
    }
}
