package de.pandale.den.android.ui

import android.app.PendingIntent
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import de.pandale.den.android.client.RouteBridge
import de.pandale.den.android.client.RouteBridgeTransport
import de.pandale.den.android.core.AttachLeg
import de.pandale.den.android.core.CommandResult
import de.pandale.den.android.core.DenCommand
import de.pandale.den.android.core.Frame
import de.pandale.den.android.core.RouteBridgeCodec
import de.pandale.den.android.core.SessionIdentity
import de.pandale.den.android.core.StdinWorkspaceTransport
import de.pandale.den.android.core.WorkspacePicker
import de.pandale.den.android.ssh.DenSshConfig
import de.pandale.den.android.ssh.InMemoryDenHostKeyStore
import de.pandale.den.android.ssh.OpenSshPublicKey
import de.pandale.den.android.ssh.SshKeyEntry
import de.pandale.den.android.ssh.SshKeyUserInteractionRequired
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.connectbot.terminal.TerminalDimensions
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

private const val HOST = "10.10.10.12"
private const val PORT = 22
private const val KEY_LINE =
    "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIMuE/9Eu5hFyPfJKfZmcV2TdbgDvDcKrw9HkVEFRwZ8h"
private const val WORKSPACE = "ws-one"
private const val PING =
    """{"protocol_version":2,"protocol_min":2,"version":"0.10.9","backend":"niri","compositor":true,"capabilities":48}"""
private const val ROWS =
    """[{"name":"ws-one","kind":"workspace","display":"one","workspace":null,"created":40,"pid":1000,"cwd":"file://den-d/work/one"}]"""
private const val TWO_WORKSPACES =
    """[{"name":"ws-one","kind":"workspace","display":"one","workspace":null,"created":40,"pid":1000,"cwd":"file://den-d/work/one"},""" +
    """{"name":"ws-two","kind":"workspace","display":"two","workspace":null,"created":41,"pid":1001,"cwd":"file://den-d/work/two"}]"""
private const val TWO_ZMX = "ws-one\nws-two\n"
private const val ZMX = "ws-one\n"

private class NavLeg(
    override val identity: SessionIdentity,
    override val modeHistory: ByteArray = byteArrayOf(),
) : AttachLeg {
    override val output = Channel<ByteArray>(Channel.UNLIMITED)
    val inputs = mutableListOf<ByteArray>()
    var closed = false
    var resizeFailure: Exception? = null

    override suspend fun writeInput(data: ByteArray) {
        inputs += data.copyOf()
    }

    override suspend fun resize(
        widthChars: Int,
        heightRows: Int,
        widthPixels: Int,
        heightPixels: Int,
    ): Boolean {
        resizeFailure?.let { throw it }
        return true
    }

    override suspend fun close() {
        closed = true
        output.close()
    }
}

private class NavBridge : RouteBridge {
    private val endpointInput = PipedInputStream(65_536)
    private val hostOutput = PipedOutputStream(endpointInput)
    private val hostInput = PipedInputStream(65_536)
    private val endpointOutput = PipedOutputStream(hostInput)

    override val input: InputStream = endpointInput
    override val output: OutputStream = endpointOutput
    val hostWrites: OutputStream = hostOutput
    val hostReads: InputStream = hostInput
    private val exit = CompletableDeferred<Int>()
    var closed = false

    override suspend fun awaitExit(): Int = exit.await()

    fun finish(exitCode: Int = 0) {
        closeQuietly(hostOutput)
        exit.complete(exitCode)
    }

    override fun close() {
        if (closed) return
        closed = true
        closeQuietly(hostOutput)
        closeQuietly(hostInput)
        closeQuietly(endpointOutput)
        closeQuietly(endpointInput)
    }
}

private fun closeQuietly(resource: Closeable) {
    try {
        resource.close()
    } catch (_: Throwable) {
    }
}

private class NavTransport : RouteBridgeTransport, StdinWorkspaceTransport {
    val legs = mutableListOf<NavLeg>()
    val bridges = mutableListOf<NavBridge>()
    val stdinCommands = mutableListOf<String>()
    val stdinPayloads = mutableListOf<ByteArray>()
    val execCommands = mutableListOf<String>()
    var toolsText: String = "[\"lazygit\",\"yazi\"]"
    var closeCount = 0
    var failDetachViewer = false
    var failList = false
    var failRoute = false
    var failClipboardBridge = false
    var modeHistory: ByteArray = byteArrayOf()
    var eagerOutput: ByteArray? = null
    var routeStarted: CompletableDeferred<Unit>? = null
    var routeGate: CompletableDeferred<Unit>? = null
    var rowsText = ROWS
    var zmxText = ZMX

    override suspend fun exec(command: String): CommandResult {
        execCommands += command
        if (failList && command == DenCommand.list()) {
            throw IllegalStateException("list failure")
        }
        if (failDetachViewer && command.startsWith("'den' 'detach-viewer'")) {
            throw IllegalStateException("detach-viewer failure")
        }
        val stdout = when {
            command == DenCommand.ping() -> PING
            command == DenCommand.list() -> rowsText
            command == DenCommand.tools() -> toolsText
            command == DenCommand.hostname() -> "den-d"
            command == DenCommand.zmxList() -> zmxText
            command.startsWith("'sh' '-c'") -> "/run/user/1000/den"
            else -> ""
        }
        return CommandResult(command, 0, stdout, "")
    }

    override suspend fun exec(command: String, stdin: ByteArray): CommandResult {
        stdinCommands += command
        stdinPayloads += stdin.copyOf()
        if (failClipboardBridge && command.startsWith("'den' 'clipboard'")) {
            throw IllegalStateException("clipboard bridge failure")
        }
        return exec(command)
    }

    override suspend fun attach(command: String, identity: SessionIdentity): AttachLeg {
        return NavLeg(identity, modeHistory).also { leg ->
            legs += leg
            eagerOutput?.let { leg.output.trySend(it) }
        }
    }

    override suspend fun attachSession(command: String, identity: SessionIdentity): AttachLeg {
        if (WorkspacePicker.isPicker(identity.name) && !rowsText.contains(identity.name)) {
            val row = """{"name":"${identity.name}","kind":"ssh","display":"picker","workspace":null,"created":1,"pid":1}"""
            rowsText = rowsText.trimEnd().dropLast(1) + ",\n  $row\n]"
            zmxText += identity.name + "\n"
        }
        return attach(command, identity)
    }

    override suspend fun openRouteBridge(command: String): RouteBridge {
        if (failRoute) {
            throw IllegalStateException("route failure")
        }
        routeStarted?.complete(Unit)
        routeGate?.await()
        return NavBridge().also { bridges += it }
    }

    override suspend fun close() {
        closeCount += 1
    }
}

private class NavTerminalFactory : DenTerminalFactory {
    val writes = Collections.synchronizedList(mutableListOf<Pair<String, ByteArray>>())
    val keyboardInputs = Collections.synchronizedMap(mutableMapOf<String, (ByteArray) -> Unit>())
    val clipboardCopies = Collections.synchronizedMap(mutableMapOf<String, (String) -> Unit>())
    val resizes = Collections.synchronizedMap(mutableMapOf<String, (TerminalDimensions) -> Unit>())
    val pastes = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
    val characterDispatches = Collections.synchronizedList(mutableListOf<Pair<String, Pair<Int, Int>>>())
    private val creationCounts = mutableMapOf<String, Int>()

    override fun create(
        session: String,
        onKeyboardInput: (ByteArray) -> Unit,
        onResize: (TerminalDimensions) -> Unit,
        onClipboardCopy: (String) -> Unit,
    ): DenTerminal {
        val count = (creationCounts[session] ?: 0) + 1
        creationCounts[session] = count
        val isPreview = count % 2 == 0
        if (!isPreview) {
            keyboardInputs[session] = onKeyboardInput
            clipboardCopies[session] = onClipboardCopy
            resizes[session] = onResize
        }
        return object : DenTerminal {
            override val emulator = null
            override fun writeInput(data: ByteArray) {
                if (!isPreview) writes += session to data.copyOf()
            }
            override fun pasteText(text: String) {
                if (!isPreview) pastes += session to text
            }
            override fun dispatchCharacter(modifierMask: Int, codePoint: Int) {
                if (!isPreview) characterDispatches += session to (modifierMask to codePoint)
            }
            override fun resize(dimensions: TerminalDimensions) = Unit
            override fun close() = Unit
        }
    }
}

private class NavClipboard(
    var content: ClipboardContent? = null,
) : ClipboardPort {
    val textCopies = mutableListOf<String>()
    val imageCopies = mutableListOf<Pair<String, String>>()

    override fun read(): ClipboardContent? = content

    override fun hasImage(): Boolean = content is ClipboardContent.Image

    override fun copyText(text: String) {
        textCopies += text
    }

    override fun copyImage(mime: String, data: String) {
        imageCopies += mime to data
    }
}

class DenViewModelNavigationTest {
    @Test
    fun workspaceDisplayNameStripsOnlyLeadingShaPrefix() {
        assertEquals("den-android", workspaceDisplayName("eb72ee6a-den-android"))
        assertEquals("den-android", workspaceDisplayName("EB72EE6A-den-android"))
        assertEquals(".dotfiles", workspaceDisplayName("54ad306d-.dotfiles"))
        assertEquals("den-android", workspaceDisplayName("den-android"))
        assertEquals("1234567-den", workspaceDisplayName("1234567-den"))
        assertEquals("123456789-den", workspaceDisplayName("123456789-den"))
        assertEquals("zzzzzzzz-den", workspaceDisplayName("zzzzzzzz-den"))
        assertEquals("12345678-", workspaceDisplayName("12345678-"))
    }

    @Test
    fun backToWorkspacesListsAgainAndAllowsNewTakeover() = runBlocking {
        val transport = NavTransport()
        val reconnectStore = InMemoryReconnectStore()
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, transport, reconnectStore)
        try {
            connect(target)
            awaitUntil(target) { it.page == DenPage.HOME && !it.busy }

            target.takeover(WORKSPACE)
            val attached = awaitUntil(target) { it.page == DenPage.ATTACHED && !it.busy }
            assertEquals(WORKSPACE, attached.selectedTab)
            assertEquals(1, transport.bridges.size)

            target.openHome()
            awaitUntil(target) { it.page == DenPage.HOME }
            target.backToWorkspaces()
            val listed = awaitUntil(target) {
                it.page == DenPage.HOME && !it.busy && it.workspace == null &&
                    it.selectedTab == null && it.tabs.isEmpty()
            }
            assertEquals(listOf(WORKSPACE), listed.workspaces.map { it.name })
            assertNull(listed.listError)
            assertNull(listed.selectedTab)
            assertTrue(listed.tabs.isEmpty())
            assertEquals(0, transport.closeCount)
            assertTrue(transport.legs.all { it.closed })
            assertTrue(transport.bridges.all { it.closed })
            assertEquals(WORKSPACE, reconnectStore.load()?.workspace)

            target.takeover(WORKSPACE)
            val reattached = awaitUntil(target) { it.page == DenPage.ATTACHED && !it.busy }
            assertEquals(WORKSPACE, reattached.selectedTab)
            assertEquals(2, transport.bridges.size)
            assertEquals(0, transport.closeCount)
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun releaseFailureStillListsWithError() = runBlocking {
        val transport = NavTransport()
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, transport)
        try {
            connect(target)
            awaitUntil(target) { it.page == DenPage.HOME && !it.busy }
            target.takeover(WORKSPACE)
            awaitUntil(target) { it.page == DenPage.ATTACHED && !it.busy }

            transport.failDetachViewer = true
            target.backToWorkspaces()

            val listed = awaitUntil(target) { it.page == DenPage.HOME && !it.busy }
            assertEquals("detach-viewer failure", listed.listError)
            assertEquals(0, transport.closeCount)
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun listFailureAfterReleaseFallsBackToConnect() = runBlocking {
        val transport = NavTransport()
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, transport)
        try {
            connect(target)
            awaitUntil(target) { it.page == DenPage.HOME && !it.busy }
            target.takeover(WORKSPACE)
            awaitUntil(target) { it.page == DenPage.ATTACHED && !it.busy }

            transport.failList = true
            target.backToWorkspaces()

            val connected = awaitUntil(target) { it.page == DenPage.CONNECT && !it.busy }
            assertEquals("Could not return to workspaces: list failure", connected.connectError)
            assertEquals(1, transport.closeCount)
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun savedWorkspaceRestoresInFreshViewModelAndDisconnectClears() = runBlocking {
        val transport = NavTransport()
        val reconnectStore = InMemoryReconnectStore()
        val firstStore = ViewModelStore()
        val secondStore = ViewModelStore()
        val first = viewModel(firstStore, transport, reconnectStore)
        val second = viewModel(secondStore, transport, reconnectStore)
        try {
            connect(first)
            awaitUntil(first) { it.page == DenPage.HOME && !it.busy }
            first.takeover(WORKSPACE)
            awaitUntil(first) { it.page == DenPage.ATTACHED && !it.busy }
            assertEquals(WORKSPACE, reconnectStore.load()?.workspace)

            firstStore.clear()
            second.restoreReconnect()

            val restored = awaitUntil(second) { it.page == DenPage.HOME && !it.busy }
            assertEquals(WORKSPACE, restored.workspace)
            assertEquals(WORKSPACE, restored.selectedTab)
            assertEquals(2, transport.bridges.size)
            assertNull(restored.connectError)

            second.disconnect()
            awaitUntil(second) { it.page == DenPage.CONNECT && !it.busy }
            assertNull(reconnectStore.load())
        } finally {
            firstStore.clear()
            secondStore.clear()
        }
    }

    @Test
    fun leavingTabsDisablesFreshRestoreWithoutDeletingLogin() = runBlocking {
        val transport = NavTransport()
        val reconnectStore = InMemoryReconnectStore()
        val firstStore = ViewModelStore()
        val secondStore = ViewModelStore()
        val first = viewModel(firstStore, transport, reconnectStore)
        val second = viewModel(secondStore, transport, reconnectStore)
        try {
            attachWorkspace(first)
            first.backToWorkspaces()
            awaitUntil(first) { it.page == DenPage.HOME && !it.busy }

            val saved = reconnectStore.load()
            requireNotNull(saved)
            assertFalse(saved.restoreOnLaunch)
            assertEquals(WORKSPACE, saved.workspace)
            firstStore.clear()

            second.restoreReconnect(saved)

            assertEquals(DenPage.CONNECT, second.state.value.page)
            assertEquals(1, transport.bridges.size)
            assertEquals(WORKSPACE, reconnectStore.load()?.workspace)
        } finally {
            firstStore.clear()
            secondStore.clear()
        }
    }

    @Test
    fun settingsStoreReadDoesNotBlockCaller() = runBlocking {
        val transport = NavTransport()
        val delegate = InMemoryReconnectStore()
        val blockReads = AtomicBoolean(false)
        val readStarted = CountDownLatch(1)
        val releaseRead = CountDownLatch(1)
        val reconnectStore = object : ReconnectStore {
            override fun hasSavedRequest(): Boolean = delegate.hasSavedRequest()

            override fun load(): ReconnectRequest? {
                if (blockReads.get()) {
                    readStarted.countDown()
                    releaseRead.await(5, TimeUnit.SECONDS)
                }
                return delegate.load()
            }

            override fun save(request: ReconnectRequest) = delegate.save(request)

            override fun clear() = delegate.clear()
        }
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, transport, reconnectStore)
        try {
            attachWorkspace(target)
            blockReads.set(true)

            target.openSettings()

            assertTrue(readStarted.await(5, TimeUnit.SECONDS))
            assertEquals(DenPage.ATTACHED, target.state.value.page)
            releaseRead.countDown()
            val settings = awaitUntil(target) { it.page == DenPage.SETTINGS && !it.busy }
            assertEquals(DenPage.SETTINGS, settings.page)
        } finally {
            releaseRead.countDown()
            viewModelStore.clear()
        }
    }

    @Test
    fun settingsDisablesFreshRestoreUntilReturningToTabs() = runBlocking {
        val transport = NavTransport()
        val reconnectStore = InMemoryReconnectStore()
        val firstStore = ViewModelStore()
        val secondStore = ViewModelStore()
        val first = viewModel(firstStore, transport, reconnectStore)
        val second = viewModel(secondStore, transport, reconnectStore)
        try {
            attachWorkspace(first)
            first.openSettings()
            awaitUntil(first) { it.page == DenPage.SETTINGS && !it.busy }
            assertFalse(reconnectStore.load()?.restoreOnLaunch == true)

            first.closeSettings()
            awaitUntil(first) { it.page == DenPage.ATTACHED && !it.busy }
            assertTrue(reconnectStore.load()?.restoreOnLaunch == true)

            first.openSettings()
            awaitUntil(first) { it.page == DenPage.SETTINGS && !it.busy }
            val saved = reconnectStore.load()
            requireNotNull(saved)
            assertFalse(saved.restoreOnLaunch)
            firstStore.clear()

            second.restoreReconnect(saved)

            assertEquals(DenPage.CONNECT, second.state.value.page)
            assertEquals(1, transport.bridges.size)
        } finally {
            firstStore.clear()
            secondStore.clear()
        }
    }

    @Test
    fun transientRestoreFailureKeepsSavedLogin() = runBlocking {
        val transport = NavTransport()
        val reconnectStore = InMemoryReconnectStore()
        val firstStore = ViewModelStore()
        val secondStore = ViewModelStore()
        val first = viewModel(firstStore, transport, reconnectStore)
        val second = viewModel(secondStore, transport, reconnectStore)
        try {
            attachWorkspace(first)
            firstStore.clear()
            transport.failRoute = true

            second.restoreReconnect()

            val failed = awaitUntil(second) {
                it.page == DenPage.CONNECT && !it.busy && it.connectError != null
            }
            assertTrue(failed.connectError.orEmpty().contains("saved login kept"))
            assertEquals(WORKSPACE, reconnectStore.load()?.workspace)
            assertTrue(reconnectStore.hasSavedRequest())
        } finally {
            firstStore.clear()
            secondStore.clear()
        }
    }

    @Test
    fun failedManualConnectKeepsPreviousLogin() = runBlocking {
        val transport = NavTransport()
        val reconnectStore = InMemoryReconnectStore()
        val firstStore = ViewModelStore()
        val secondStore = ViewModelStore()
        val first = viewModel(firstStore, transport, reconnectStore)
        val second = viewModel(secondStore, transport, reconnectStore)
        try {
            attachWorkspace(first)
            firstStore.clear()
            transport.failList = true

            connect(second)

            val failed = awaitUntil(second) {
                it.page == DenPage.CONNECT && !it.busy && it.connectError != null
            }
            assertEquals("list failure", failed.connectError)
            assertEquals(WORKSPACE, reconnectStore.load()?.workspace)
        } finally {
            firstStore.clear()
            secondStore.clear()
        }
    }

    @Test
    fun successfulManualConnectClearsPreviousLoginAfterPublishing() = runBlocking {
        val transport = NavTransport()
        val reconnectStore = InMemoryReconnectStore()
        val firstStore = ViewModelStore()
        val secondStore = ViewModelStore()
        val first = viewModel(firstStore, transport, reconnectStore)
        val second = viewModel(secondStore, transport, reconnectStore)
        try {
            attachWorkspace(first)
            firstStore.clear()

            connect(second)

            awaitUntil(second) { it.page == DenPage.HOME && !it.busy }
            assertNull(reconnectStore.load())
            assertFalse(reconnectStore.hasSavedRequest())
        } finally {
            firstStore.clear()
            secondStore.clear()
        }
    }

    @Test
    fun modeHistoryEnablesWheelBeforeLiveOutput() = runBlocking {
        val transport = NavTransport()
        transport.modeHistory = "\u001b[?1002h\u001b[?1006h".encodeToByteArray()
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, transport)
        try {
            attachWorkspace(target)
            assertTrue(target.state.value.mouseWheel)
            val leg = transport.legs.single()
            val report = sgrWheelReport(4, 6, true)

            target.dispatchMouseWheel(4, 6, true)

            awaitUntil(target) { leg.inputs.any { input -> input.contentEquals(report) } }
            assertArrayEquals(report, leg.inputs.single())
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun mouseClickWritesSgrPressAndReleaseOnlyInMouseMode() = runBlocking {
        val transport = NavTransport()
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, transport)
        try {
            attachWorkspace(target)
            val leg = transport.legs.single()
            target.dispatchMouseClick(7, 13)
            assertTrue(leg.inputs.isEmpty())

            leg.output.send("\u001b[?1002;1006h".encodeToByteArray())
            awaitUntil(target) { it.mouseWheel }
            val report = sgrMouseClickReport(7, 13)
            target.dispatchMouseClick(7, 13)
            awaitUntil(target) { leg.inputs.isNotEmpty() }
            assertArrayEquals(report, leg.inputs.single())

            leg.output.send("\u001b[?1006l".encodeToByteArray())
            awaitUntil(target) { !it.mouseWheel }
            target.dispatchMouseClick(9, 10)
            assertEquals(1, leg.inputs.size)
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun mouseWheelFollowsModeAndDisabledReportsAreNotWritten() = runBlocking {
        val transport = NavTransport()
        val eventStarted = CompletableDeferred<Unit>()
        val releaseEvents = CompletableDeferred<Unit>()
        val viewModelStore = ViewModelStore()
        val target = viewModel(
            viewModelStore,
            transport,
            terminalEventGate = {
                eventStarted.complete(Unit)
                releaseEvents.await()
            },
        )
        try {
            attachWorkspace(target)
            val leg = transport.legs.single()
            assertFalse(target.state.value.mouseWheel)

            leg.output.send("\u001b[?1002".encodeToByteArray())
            leg.output.send("h\u001b[?1006h".encodeToByteArray())
            awaitUntil(target) { it.mouseWheel }

            val firstReport = sgrWheelReport(7, 13, true)
            target.dispatchMouseWheel(7, 13, true)
            withTimeout(5_000) { eventStarted.await() }
            assertTrue(leg.inputs.isEmpty())

            leg.output.send("\u001b[?1006l".encodeToByteArray())
            awaitUntil(target) { !it.mouseWheel }
            target.dispatchMouseWheel(9, 9, false)

            leg.output.send("\u001b[?1000;1006h".encodeToByteArray())
            awaitUntil(target) { it.mouseWheel }
            val secondReport = sgrWheelReport(2, 3, false)
            target.dispatchMouseWheel(2, 3, false)
            releaseEvents.complete(Unit)
            awaitUntil(target) { leg.inputs.any { input -> input.contentEquals(secondReport) } }

            assertEquals(2, leg.inputs.size)
            assertArrayEquals(firstReport, leg.inputs[0])
            assertArrayEquals(secondReport, leg.inputs[1])
        } finally {
            releaseEvents.complete(Unit)
            viewModelStore.clear()
        }
    }

    @Test
    fun colorSchemeQueryRespondsWithDarkForDefaultTheme() = runBlocking {
        val transport = NavTransport()
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, transport)
        try {
            attachWorkspace(target)
            val leg = transport.legs.single()

            leg.output.send("\u001b[?996n".encodeToByteArray())

            val expected = "\u001b[?997;1n".encodeToByteArray()
            awaitUntil(target) { leg.inputs.any { it.contentEquals(expected) } }
            assertArrayEquals(expected, leg.inputs.single())
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun colorSchemeQuerySplitAcrossChunksStillResponds() = runBlocking {
        val transport = NavTransport()
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, transport)
        try {
            attachWorkspace(target)
            val leg = transport.legs.single()

            leg.output.send("\u001b[?99".encodeToByteArray())
            leg.output.send("6n".encodeToByteArray())

            val expected = "\u001b[?997;1n".encodeToByteArray()
            awaitUntil(target) { leg.inputs.any { it.contentEquals(expected) } }
            assertArrayEquals(expected, leg.inputs.single())
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun colorSchemeQueryRespondsWithLightForLatteTheme() = runBlocking {
        val transport = NavTransport()
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, transport)
        try {
            attachWorkspace(target)
            target.onTerminalThemeChange(TerminalTheme.CATPPUCCIN_LATTE)
            awaitUntil(target) { it.resolvedTerminalTheme == TerminalTheme.CATPPUCCIN_LATTE }
            val leg = transport.legs.single()
            val expected = "\u001b[?997;2n".encodeToByteArray()
            awaitUntil(target) { leg.inputs.any { it.contentEquals(expected) } }
            leg.inputs.clear()

            leg.output.send("\u001b[?996n".encodeToByteArray())

            awaitUntil(target) { leg.inputs.any { it.contentEquals(expected) } }
            assertTrue(leg.inputs.all { it.contentEquals(expected) })
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun terminalThemeChangeSendsProactiveColorSchemeReport() = runBlocking {
        val transport = NavTransport()
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, transport)
        try {
            attachWorkspace(target)
            val leg = transport.legs.single()
            leg.inputs.clear()

            target.onTerminalThemeChange(TerminalTheme.CATPPUCCIN_LATTE)

            val expected = "\u001b[?997;2n".encodeToByteArray()
            awaitUntil(target) { leg.inputs.any { it.contentEquals(expected) } }
            assertTrue(leg.inputs.any { it.contentEquals(expected) })
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun mouseWheelEnabledAtDispatchIsRevalidatedBeforeWrite() = runBlocking {
        val transport = NavTransport()
        val terminalFactory = NavTerminalFactory()
        val eventStarted = CompletableDeferred<Unit>()
        val releaseEvents = CompletableDeferred<Unit>()
        val viewModelStore = ViewModelStore()
        val target = viewModel(
            viewModelStore,
            transport,
            terminalFactory = terminalFactory,
            terminalEventGate = {
                eventStarted.complete(Unit)
                releaseEvents.await()
            },
        )
        try {
            attachWorkspace(target)
            val leg = transport.legs.single()
            leg.output.send("\u001b[?1002;1006h".encodeToByteArray())
            awaitUntil(target) { it.mouseWheel }

            val report = sgrWheelReport(7, 13, true)
            target.dispatchMouseWheel(7, 13, true)
            withTimeout(5_000) { eventStarted.await() }
            leg.output.send("\u001b[?1006l".encodeToByteArray())
            awaitUntil(target) { !it.mouseWheel }
            releaseEvents.complete(Unit)

            val keyboardInput = byteArrayOf(65)
            terminalFactory.keyboardInputs.getValue(leg.identity.name).invoke(keyboardInput)
            awaitUntil(target) { leg.inputs.any { input -> input.contentEquals(keyboardInput) } }

            assertEquals(1, leg.inputs.size)
            assertArrayEquals(keyboardInput, leg.inputs.single())
        } finally {
            releaseEvents.complete(Unit)
            viewModelStore.clear()
        }
    }

    @Test
    fun eagerOutputOverridesPrefetchedModeHistoryBeforePublication() = runBlocking {
        val transport = NavTransport()
        transport.modeHistory = "\u001b[?1002h\u001b[?1006h".encodeToByteArray()
        val eagerOutput = "\u001b[?1006l".encodeToByteArray()
        transport.eagerOutput = eagerOutput
        val terminalFactory = NavTerminalFactory()
        val publicationStarted = CompletableDeferred<Unit>()
        val releasePublication = CompletableDeferred<Unit>()
        val viewModelStore = ViewModelStore()
        val target = viewModel(
            viewModelStore,
            transport,
            terminalFactory = terminalFactory,
            attachPublicationGate = {
                publicationStarted.complete(Unit)
                releasePublication.await()
            },
        )
        try {
            val attach = launch { attachWorkspace(target) }
            withTimeout(5_000) { publicationStarted.await() }
            withTimeout(5_000) {
                while (synchronized(terminalFactory.writes) { terminalFactory.writes.isEmpty() }) {
                    delay(10)
                }
            }

            assertFalse(target.state.value.page == DenPage.ATTACHED)
            val write = synchronized(terminalFactory.writes) { terminalFactory.writes.single() }
            assertEquals(transport.legs.single().identity.name, write.first)
            assertArrayEquals(eagerOutput, write.second)
            releasePublication.complete(Unit)
            attach.join()

            assertFalse(target.state.value.mouseWheel)
            assertEquals(1, terminalFactory.writes.size)
        } finally {
            releasePublication.complete(Unit)
            viewModelStore.clear()
        }
    }

    @Test
    fun reconnectWithEmptyHistoryClearsPreviousMouseMode() = runBlocking {
        val first = NavTransport()
        first.modeHistory = "\u001b[?1002h\u001b[?1006h".encodeToByteArray()
        val second = NavTransport()
        var transportCount = 0
        val terminalFactory = NavTerminalFactory()
        val viewModelStore = ViewModelStore()
        val target = viewModel(
            viewModelStore,
            first,
            transportFactory = { if (transportCount++ == 0) first else second },
            terminalFactory = terminalFactory,
        )
        try {
            attachWorkspace(target)
            assertTrue(target.state.value.mouseWheel)

            target.reconnect()

            awaitUntil(target) { state ->
                second.legs.isNotEmpty() && !state.busy && !state.mouseWheel
            }
            target.dispatchMouseWheel(4, 6, true)
            val leg = second.legs.single()
            val keyboardInput = byteArrayOf(66)
            terminalFactory.keyboardInputs.getValue(leg.identity.name).invoke(keyboardInput)
            awaitUntil(target) { leg.inputs.any { input -> input.contentEquals(keyboardInput) } }
            assertEquals(1, leg.inputs.size)
            assertArrayEquals(keyboardInput, leg.inputs.single())
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun healthyHostResumeKeepsCurrentRoute() = runBlocking {
        val first = NavTransport()
        val second = NavTransport()
        var transportCount = 0
        val viewModelStore = ViewModelStore()
        val target = viewModel(
            viewModelStore,
            first,
            transportFactory = { if (transportCount++ == 0) first else second },
        )
        try {
            attachWorkspace(target)

            target.onHostPause()
            val resume = target.onHostResume()

            assertNotNull(resume)
            resume!!.join()
            assertEquals(1, transportCount)
            assertEquals(1, first.bridges.size)
            assertTrue(second.bridges.isEmpty())
            assertFalse(target.state.value.busy)
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun staleRouteReconnectsOnceOnHostResume() = runBlocking {
        val first = NavTransport()
        val second = NavTransport()
        var transportCount = 0
        val viewModelStore = ViewModelStore()
        val target = viewModel(
            viewModelStore,
            first,
            transportFactory = {
                when (transportCount++) {
                    0 -> first
                    else -> second
                }
            },
        )
        try {
            attachWorkspace(target)
            first.bridges.single().finish()
            awaitUntil(target) { it.errorText?.startsWith("Route ") == true }

            target.onHostPause()
            val resume = target.onHostResume()

            assertNotNull(resume)
            resume!!.join()
            val restored = awaitUntil(target) {
                second.legs.isNotEmpty() && it.page == DenPage.ATTACHED && !it.busy
            }
            assertEquals(2, transportCount)
            assertEquals(1, second.bridges.size)
            assertNull(restored.errorText)
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun manualReconnectQueuedBehindResumeDoesNotCreateThirdTransport() = runBlocking {
        val first = NavTransport()
        val second = NavTransport()
        val third = NavTransport()
        val routeStarted = CompletableDeferred<Unit>()
        val routeGate = CompletableDeferred<Unit>()
        var transportCount = 0
        val viewModelStore = ViewModelStore()
        val target = viewModel(
            viewModelStore,
            first,
            transportFactory = {
                when (transportCount++) {
                    0 -> first
                    1 -> second
                    else -> third
                }
            },
        )
        try {
            attachWorkspace(target)
            first.bridges.single().finish()
            awaitUntil(target) { it.errorText?.startsWith("Route ") == true }
            second.routeStarted = routeStarted
            second.routeGate = routeGate

            target.onHostPause()
            val automatic = target.onHostResume()
            assertNotNull(automatic)
            withTimeout(5_000) { routeStarted.await() }
            val manual = target.reconnect()
            assertNotNull(manual)
            routeGate.complete(Unit)
            automatic!!.join()
            manual!!.join()

            awaitUntil(target) { second.legs.isNotEmpty() && !it.busy }
            assertEquals(2, transportCount)
            assertEquals(1, second.bridges.size)
            assertTrue(third.bridges.isEmpty())
            assertTrue(third.legs.isEmpty())
        } finally {
            routeGate.complete(Unit)
            viewModelStore.clear()
        }
    }

    @Test
    fun reconnectIdentityChangeClearsDeadRouteAndSavedSession() = runBlocking {
        val first = NavTransport()
        val second = NavTransport().apply {
            rowsText = ROWS.replace("\"pid\":1000", "\"pid\":9999")
        }
        val reconnectStore = InMemoryReconnectStore()
        var transportCount = 0
        val viewModelStore = ViewModelStore()
        val target = viewModel(
            viewModelStore,
            first,
            reconnectStore,
            transportFactory = { if (transportCount++ == 0) first else second },
        )
        try {
            attachWorkspace(target)
            val session = target.state.value.selectedTab
            requireNotNull(session)
            first.bridges.single().finish()
            awaitUntil(target) { it.errorText?.startsWith("Route ") == true }

            target.reconnect()

            val state = awaitUntil(target) {
                it.page == DenPage.CONNECT && !it.busy && it.connectError != null
            }
            assertTrue(state.connectError.orEmpty().contains("workspace identity changed"))
            assertNull(state.errorText)
            assertTrue(state.tabs.isEmpty())
            assertNull(reconnectStore.load())
            assertNull(target.terminalFor(session))
            assertTrue(first.closeCount >= 1)
            assertTrue(first.legs.all { leg -> leg.closed })
            assertTrue(first.bridges.all { bridge -> bridge.closed })
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun reconnectIdentityChangePreservesLiveRoute() = runBlocking {
        val first = NavTransport()
        val second = NavTransport().apply {
            rowsText = ROWS.replace("\"pid\":1000", "\"pid\":9999")
        }
        val reconnectStore = InMemoryReconnectStore()
        var transportCount = 0
        val viewModelStore = ViewModelStore()
        val target = viewModel(
            viewModelStore,
            first,
            reconnectStore,
            transportFactory = { if (transportCount++ == 0) first else second },
        )
        try {
            attachWorkspace(target)
            val session = target.state.value.selectedTab
            requireNotNull(session)
            val terminal = target.terminalFor(session)

            target.reconnect()

            val state = awaitUntil(target) {
                !it.busy && it.errorText?.startsWith("Reconnect failed: workspace identity changed") == true
            }
            assertEquals(DenPage.ATTACHED, state.page)
            assertEquals(session, state.selectedTab)
            assertSame(terminal, target.terminalFor(session))
            assertTrue(reconnectStore.hasSavedRequest())
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun reconnectRemovalPrunesBufferDimensionsAndTerminal() = runBlocking {
        val editor = "ws-one:editor"
        val first = NavTransport().apply {
            rowsText = ROWS.trimEnd().dropLast(1) +
                ",{\"name\":\"ws-one:editor\",\"kind\":\"tab\",\"display\":\"editor\"," +
                "\"workspace\":\"ws-one\",\"created\":41,\"pid\":1001," +
                "\"cwd\":\"file://den-d/work/one\"}]"
            zmxText = listOf(WORKSPACE, editor).joinToString("\n", postfix = "\n")
        }
        val second = NavTransport()
        val terminalFactory = NavTerminalFactory()
        var transportCount = 0
        val viewModelStore = ViewModelStore()
        val target = viewModel(
            viewModelStore,
            first,
            terminalFactory = terminalFactory,
            transportFactory = { if (transportCount++ == 0) first else second },
        )
        try {
            attachWorkspace(target)
            assertEquals(editor, target.state.value.selectedTab)
            val dimensions = TerminalDimensions(24, 80, 800, 600)
            terminalFactory.resizes.getValue(editor).invoke(dimensions)
            first.legs.single { leg -> leg.identity.name == editor }
                .output.trySend("old".encodeToByteArray())
            awaitUntil(target) {
                it.terminalDims.containsKey(editor) && it.outputText.contains("old")
            }

            target.reconnect()

            val state = awaitUntil(target) {
                it.page == DenPage.ATTACHED && !it.busy && it.selectedTab == WORKSPACE
            }
            assertEquals(listOf(WORKSPACE), state.tabs.map { tab -> tab.session })
            assertFalse(state.terminalDims.containsKey(editor))
            assertEquals("", target.previewTextFor(editor))
            assertNull(target.terminalFor(editor))
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun oldLegClosureDuringReconnectStaysSilentAndKeepsTabs() = runBlocking {
        val first = NavTransport()
        val second = NavTransport()
        val routeStarted = CompletableDeferred<Unit>()
        val routeGate = CompletableDeferred<Unit>()
        var transportCount = 0
        val viewModelStore = ViewModelStore()
        val target = viewModel(
            viewModelStore,
            first,
            transportFactory = { if (transportCount++ == 0) first else second },
        )
        try {
            attachWorkspace(target)
            val tabs = target.state.value.tabs
            second.routeStarted = routeStarted
            second.routeGate = routeGate

            val reconnect = target.reconnect()
            assertNotNull(reconnect)
            withTimeout(5_000) { routeStarted.await() }
            awaitUntil(target) { it.reloading }
            first.legs.single().output.close(IOException("old leg closed"))
            delay(300)

            assertNull(target.state.value.errorText)
            assertEquals(tabs, target.state.value.tabs)
            assertEquals(DenPage.ATTACHED, target.state.value.page)
            assertTrue(target.state.value.reloading)

            routeGate.complete(Unit)
            reconnect!!.join()
            val restored = awaitUntil(target) {
                second.legs.isNotEmpty() && !it.busy && !it.reloading
            }
            assertNull(restored.errorText)
            assertEquals(2, transportCount)
        } finally {
            routeGate.complete(Unit)
            viewModelStore.clear()
        }
    }

    @Test
    fun hostResumeDuringColdRestoreDoesNotDuplicateAttach() = runBlocking {
        val transport = NavTransport()
        val reconnectStore = InMemoryReconnectStore()
        val firstStore = ViewModelStore()
        val secondStore = ViewModelStore()
        val first = viewModel(firstStore, transport, reconnectStore)
        val publicationStarted = CompletableDeferred<Unit>()
        val releasePublication = CompletableDeferred<Unit>()
        val second = viewModel(
            secondStore,
            transport,
            reconnectStore,
            attachPublicationGate = {
                publicationStarted.complete(Unit)
                releasePublication.await()
            },
        )
        try {
            attachWorkspace(first)
            val request = reconnectStore.load()
            assertNotNull(request)
            firstStore.clear()

            second.restoreReconnect(requireNotNull(request))
            withTimeout(5_000) { publicationStarted.await() }
            assertNull(second.onHostResume())
            releasePublication.complete(Unit)

            val restored = awaitUntil(second) {
                it.page == DenPage.HOME && !it.busy
            }
            assertEquals(WORKSPACE, restored.workspace)
            assertEquals(2, transport.bridges.size)
        } finally {
            releasePublication.complete(Unit)
            firstStore.clear()
            secondStore.clear()
        }
    }

    @Test
    fun settingsPreservesAttachmentAndReturnsToOriginPage() = runBlocking {
        val transport = NavTransport()
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, transport)
        try {
            attachWorkspace(target)
            val attached = target.state.value
            val leg = transport.legs.single()
            val bridge = transport.bridges.single()

            target.openSettings()
            awaitUntil(target) { it.page == DenPage.SETTINGS && !it.busy }
            target.onTerminalThemeChange(TerminalTheme.CATPPUCCIN)
            target.onTerminalThemeModeChange(TerminalThemeMode.LIGHT)
            target.onFontSizeChange(14)
            target.closeSettings()

            val restored = awaitUntil(target) { it.page == DenPage.ATTACHED && !it.busy }
            assertEquals(DenPage.ATTACHED, restored.page)
            assertEquals(attached.selectedTab, restored.selectedTab)
            assertEquals(attached.tabs, restored.tabs)
            assertEquals(TerminalTheme.CATPPUCCIN, restored.terminalTheme)
            assertEquals(TerminalThemeMode.LIGHT, restored.terminalThemeMode)
            assertEquals(TerminalTheme.CATPPUCCIN_LATTE, restored.resolvedTerminalTheme)
            assertEquals(14, restored.fontSizeSp)
            assertEquals(leg, transport.legs.single())
            assertEquals(bridge, transport.bridges.single())
            assertFalse(leg.closed)
            assertFalse(bridge.closed)

            target.backToWorkspaces()
            awaitUntil(target) { it.page == DenPage.HOME && !it.busy }
            target.openSettings()
            awaitUntil(target) { it.page == DenPage.SETTINGS && !it.busy }
            target.closeSettings()
            awaitUntil(target) { it.page == DenPage.HOME && !it.busy }
            assertEquals(DenPage.HOME, target.state.value.page)
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun savedPickerRestoresSameFzfSessionInFreshViewModel() = runBlocking {
        val transport = NavTransport()
        val reconnectStore = InMemoryReconnectStore()
        val firstStore = ViewModelStore()
        val secondStore = ViewModelStore()
        val first = viewModel(firstStore, transport, reconnectStore)
        val second = viewModel(secondStore, transport, reconnectStore)
        try {
            connect(first)
            awaitUntil(first) { it.page == DenPage.HOME && !it.busy }

            first.openWorkspacePicker()
            val picker = awaitUntil(first) { it.page == DenPage.ATTACHED && !it.busy }
            assertTrue(WorkspacePicker.isPicker(picker.workspace.orEmpty()))
            assertEquals(picker.workspace, picker.selectedTab)
            val saved = reconnectStore.load()
            assertEquals(picker.workspace, saved?.workspace)
            assertEquals(picker.selectedTab, saved?.selectedTab)

            firstStore.clear()
            second.restoreReconnect()

            val restored = awaitUntil(second) { it.page == DenPage.HOME && !it.busy }
            assertEquals(saved?.workspace, restored.workspace)
            assertEquals(saved?.selectedTab, restored.selectedTab)
            assertNull(restored.connectError)
            assertEquals(2, transport.bridges.size)
        } finally {
            firstStore.clear()
            secondStore.clear()
        }
    }

    @Test
    fun pickerFromLiveOverviewReleasesCurrentWorkspace() = runBlocking {
        val transport = NavTransport()
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, transport)
        try {
            attachWorkspace(target)
            target.openHome()
            awaitUntil(target) { it.page == DenPage.HOME && !it.busy }
            val previousLegs = transport.legs.toList()
            val previousBridges = transport.bridges.toList()

            target.openWorkspacePicker()

            val picker = awaitUntil(target) {
                it.page == DenPage.ATTACHED && !it.busy &&
                    WorkspacePicker.isPicker(it.workspace.orEmpty())
            }
            assertEquals(picker.workspace, picker.selectedTab)
            assertTrue(previousLegs.isNotEmpty())
            assertTrue(previousLegs.all { it.closed })
            assertTrue(previousBridges.isNotEmpty())
            assertTrue(previousBridges.all { it.closed })
            assertEquals(0, transport.closeCount)
            assertNull(target.state.value.connectError)
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun pickerReleaseFailureStaysOnWorkspacesWithError() = runBlocking {
        val transport = NavTransport()
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, transport)
        try {
            attachWorkspace(target)
            target.openHome()
            awaitUntil(target) { it.page == DenPage.HOME && !it.busy }
            transport.failDetachViewer = true
            val bridgeCount = transport.bridges.size

            target.openWorkspacePicker()

            val listed = awaitUntil(target) {
                it.page == DenPage.HOME && !it.busy && it.listError == "detach-viewer failure"
            }
            assertNull(listed.workspace)
            assertNull(listed.selectedTab)
            assertTrue(listed.tabs.isEmpty())
            assertEquals(bridgeCount, transport.bridges.size)
            assertEquals(0, transport.closeCount)
            assertNull(listed.connectError)
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun pickerExitReturnsToWorkspacesAndClearsRestore() = runBlocking {
        val transport = NavTransport()
        val reconnectStore = InMemoryReconnectStore()
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, transport, reconnectStore)
        try {
            connect(target)
            awaitUntil(target) { it.page == DenPage.HOME && !it.busy }
            target.openWorkspacePicker()
            val attached = awaitUntil(target) { it.page == DenPage.ATTACHED && !it.busy }
            assertTrue(WorkspacePicker.isPicker(attached.workspace.orEmpty()))
            assertEquals(attached.workspace, reconnectStore.load()?.workspace)

            transport.legs.single().output.close(IOException("picker exited"))

            val listed = awaitUntil(target) { it.page == DenPage.HOME && !it.busy }
            assertNull(listed.workspace)
            assertNull(listed.selectedTab)
            assertNull(reconnectStore.load())
            assertTrue(transport.legs.single().closed)
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun toolRefreshAndOpenUseCurrentWorkspace() = runBlocking {
        val transport = NavTransport()
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, transport)
        try {
            attachWorkspace(target)
            target.refreshTools()
            awaitUntil(target) { !it.busy && it.toolsLoaded }
            assertEquals(listOf("lazygit", "yazi"), target.state.value.tools)

            val from = target.state.value.selectedTab
            requireNotNull(from)
            val command = DenCommand.toolTab("lazygit", "/work/one", WORKSPACE, from)
            target.openTool("lazygit")
            awaitUntil(target) { !it.busy && transport.execCommands.contains(command) }
            assertNull(target.state.value.errorText)

            transport.toolsText = "not json"
            target.refreshTools()
            awaitUntil(target) { !it.busy && it.toolError != null }
            assertFalse(target.state.value.toolsLoaded)
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun osc52CopyAndTextPasteUseAndroidClipboardPort() = runBlocking {
        val transport = NavTransport()
        val terminalFactory = NavTerminalFactory()
        val clipboard = NavClipboard(content = ClipboardContent.Text("pasted text"))
        val viewModelStore = ViewModelStore()
        val target = viewModel(
            viewModelStore,
            transport,
            clipboardPort = clipboard,
            terminalFactory = terminalFactory,
        )
        try {
            attachWorkspace(target)
            val session = target.state.value.selectedTab
            requireNotNull(session)

            terminalFactory.clipboardCopies.getValue(session).invoke("remote text")

            assertEquals(listOf("remote text"), clipboard.textCopies)
            assertEquals("text/plain", target.state.value.clipboardMime)
            target.pasteTerminalClipboard(session)
            awaitUntil(target) { !it.busy && terminalFactory.pastes.isNotEmpty() }
            assertEquals(listOf(session to "pasted text"), terminalFactory.pastes)
            assertTrue(transport.stdinCommands.isEmpty())
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun remoteImageRequestCopiesBytesToAndroidClipboard() = runBlocking {
        val transport = NavTransport()
        val clipboard = NavClipboard()
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, transport, clipboardPort = clipboard)
        try {
            attachWorkspace(target)
            val bridge = transport.bridges.single()
            withContext(Dispatchers.IO) {
                RouteBridgeCodec.writeMagic(bridge.hostWrites)
                assertTrue(RouteBridgeCodec.readMagic(bridge.hostReads))
                RouteBridgeCodec.writeFrame(bridge.hostWrites, Frame.open(91L))
                val line = """{"op":"clipboard","mime":"image/png","data":"aGVsbG8="}""" +
                    "\n"
                RouteBridgeCodec.writeFrame(
                    bridge.hostWrites,
                    Frame.data(91L, line.encodeToByteArray()),
                )
            }

            awaitUntil(target) { clipboard.imageCopies.isNotEmpty() }

            assertEquals(listOf("image/png" to "aGVsbG8="), clipboard.imageCopies)
            assertEquals("image/png", target.state.value.clipboardMime)
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun androidImagePasteWritesFileOnHostAndTypesPath() = runBlocking {
        val transport = NavTransport()
        val terminalFactory = NavTerminalFactory()
        val clipboard = NavClipboard(
            content = ClipboardContent.Image("image/png", "aGVsbG8="),
        )
        val viewModelStore = ViewModelStore()
        val target = viewModel(
            viewModelStore,
            transport,
            clipboardPort = clipboard,
            terminalFactory = terminalFactory,
        )
        try {
            attachWorkspace(target)
            val session = target.state.value.selectedTab
            requireNotNull(session)

            target.pasteTerminalClipboard(session)

            awaitUntil(target) {
                !it.busy && terminalFactory.pastes.isNotEmpty()
            }
            assertNull(target.state.value.errorText)
            val paste = terminalFactory.pastes.single()
            assertTrue(paste.second.startsWith("@/tmp/den-paste-"))
            assertTrue(paste.second.endsWith(".png "))
            val path = paste.second.removePrefix("@").trim()
            assertEquals(DenCommand.pasteImageFile(path), transport.stdinCommands.first())
            assertTrue(transport.stdinPayloads.first().contentEquals("hello".encodeToByteArray()))
            assertFalse(transport.stdinPayloads.first().contentEquals("aGVsbG8=".encodeToByteArray()))
            assertEquals(DenCommand.clipboard("image/png"), transport.stdinCommands[1])
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun pasteExtraKeyDeliversClipboardImageToHost() = runBlocking {
        val transport = NavTransport()
        val terminalFactory = NavTerminalFactory()
        val clipboard = NavClipboard(
            content = ClipboardContent.Image("image/png", "aGVsbG8="),
        )
        val viewModelStore = ViewModelStore()
        val target = viewModel(
            viewModelStore,
            transport,
            clipboardPort = clipboard,
            terminalFactory = terminalFactory,
        )
        try {
            attachWorkspace(target)
            requireNotNull(target.state.value.selectedTab)

            target.onExtraKeyPress(ExtraKey.PASTE)

            awaitUntil(target) {
                !it.busy && terminalFactory.pastes.isNotEmpty()
            }
            assertNull(target.state.value.errorText)
            val paste = terminalFactory.pastes.single()
            assertTrue(paste.second.startsWith("@/tmp/den-paste-"))
            val path = paste.second.removePrefix("@").trim()
            assertEquals(DenCommand.pasteImageFile(path), transport.stdinCommands.first())
            assertTrue(transport.stdinPayloads.first().contentEquals("hello".encodeToByteArray()))
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun ctrlVWithImageBridgesToHostClipboardAndForwardsKey() = runBlocking {
        val transport = NavTransport()
        val terminalFactory = NavTerminalFactory()
        val clipboard = NavClipboard(
            content = ClipboardContent.Image("image/png", "aGVsbG8="),
        )
        val viewModelStore = ViewModelStore()
        val target = viewModel(
            viewModelStore,
            transport,
            clipboardPort = clipboard,
            terminalFactory = terminalFactory,
        )
        try {
            attachWorkspace(target)
            val session = target.state.value.selectedTab
            requireNotNull(session)

            assertTrue(target.onInterceptCtrlV(session, keyDown = true))
            assertTrue(target.onInterceptCtrlV(session, keyDown = false))

            awaitUntil(target) { !it.busy && terminalFactory.characterDispatches.isNotEmpty() }
            assertEquals(listOf(DenCommand.clipboard("image/png")), transport.stdinCommands)
            assertEquals(
                listOf(session to (MOD_CTRL to 'v'.code)),
                terminalFactory.characterDispatches,
            )
            assertTrue(terminalFactory.pastes.isEmpty())
            assertNull(target.state.value.errorText)
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun ctrlVWithImageFallsBackToFilePathWhenHostClipboardRejects() = runBlocking {
        val transport = NavTransport()
        transport.failClipboardBridge = true
        val terminalFactory = NavTerminalFactory()
        val clipboard = NavClipboard(
            content = ClipboardContent.Image("image/png", "aGVsbG8="),
        )
        val viewModelStore = ViewModelStore()
        val target = viewModel(
            viewModelStore,
            transport,
            clipboardPort = clipboard,
            terminalFactory = terminalFactory,
        )
        try {
            attachWorkspace(target)
            val session = target.state.value.selectedTab
            requireNotNull(session)

            assertTrue(target.onInterceptCtrlV(session, keyDown = true))

            awaitUntil(target) {
                !it.busy && terminalFactory.pastes.isNotEmpty()
            }
            assertNull(target.state.value.errorText)
            val paste = terminalFactory.pastes.single()
            assertTrue(paste.second.startsWith("@/tmp/den-paste-"))
            val path = paste.second.removePrefix("@").trim()
            assertEquals(DenCommand.clipboard("image/png"), transport.stdinCommands.first())
            assertEquals(DenCommand.pasteImageFile(path), transport.stdinCommands[1])
            assertTrue(transport.stdinPayloads[1].contentEquals("hello".encodeToByteArray()))
            assertTrue(terminalFactory.characterDispatches.isEmpty())
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun ctrlVWithoutClipboardImageIsNotIntercepted() = runBlocking {
        val transport = NavTransport()
        val terminalFactory = NavTerminalFactory()
        val clipboard = NavClipboard(content = ClipboardContent.Text("hello"))
        val viewModelStore = ViewModelStore()
        val target = viewModel(
            viewModelStore,
            transport,
            clipboardPort = clipboard,
            terminalFactory = terminalFactory,
        )
        try {
            attachWorkspace(target)
            val session = target.state.value.selectedTab
            requireNotNull(session)

            assertFalse(target.onInterceptCtrlV(session, keyDown = true))
            assertFalse(target.onInterceptCtrlV(session, keyDown = false))
            assertFalse(target.onInterceptCtrlV(null, keyDown = true))
            assertTrue(transport.stdinCommands.isEmpty())
            assertTrue(terminalFactory.pastes.isEmpty())
            assertTrue(terminalFactory.characterDispatches.isEmpty())
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun ctrlVForwardsKeyWhenClipboardReadTurnsOutNotAnImage() = runBlocking {
        val transport = NavTransport()
        val terminalFactory = NavTerminalFactory()
        val clipboard = object : ClipboardPort {
            override fun read(): ClipboardContent? = ClipboardContent.Text("hello")
            override fun hasImage(): Boolean = true
            override fun copyText(text: String) = Unit
            override fun copyImage(mime: String, data: String) = Unit
        }
        val viewModelStore = ViewModelStore()
        val target = viewModel(
            viewModelStore,
            transport,
            clipboardPort = clipboard,
            terminalFactory = terminalFactory,
        )
        try {
            attachWorkspace(target)
            val session = target.state.value.selectedTab
            requireNotNull(session)

            assertTrue(target.onInterceptCtrlV(session, keyDown = true))

            awaitUntil(target) { !it.busy && terminalFactory.characterDispatches.isNotEmpty() }
            assertEquals(
                listOf(session to (MOD_CTRL to 'v'.code)),
                terminalFactory.characterDispatches,
            )
            assertTrue(transport.stdinCommands.isEmpty())
            assertTrue(terminalFactory.pastes.isEmpty())
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun homeShowsStrippedPreviewsAndWorkspaceList() = runBlocking {
        val transport = NavTransport()
        transport.rowsText = TWO_WORKSPACES
        transport.zmxText = TWO_ZMX
        val terminalFactory = NavTerminalFactory()
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, transport, terminalFactory = terminalFactory)
        try {
            attachWorkspace(target)
            val session = target.state.value.selectedTab
            requireNotNull(session)
            transport.legs.first().output.trySend(
                "\u001b[31mhello\u001b[0m\nworld\u001b]8;;https://example.com\u0007link\u001b]8;;\u0007"
                    .encodeToByteArray(),
            )
            awaitUntil(target) { it.outputText.contains("hello") }

            target.openHome()

            val state = awaitUntil(target) {
                it.page == DenPage.HOME && it.workspaces.size == 2
            }
            assertEquals("hello\nworldlink", target.previewTextFor(session))
            assertEquals(listOf("ws-one", "ws-two"), state.workspaces.map { it.name })
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun switchWorkspaceFromHomeShowsOtherWorkspace() = runBlocking {
        val transport = NavTransport()
        transport.rowsText = TWO_WORKSPACES
        transport.zmxText = TWO_ZMX
        val terminalFactory = NavTerminalFactory()
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, transport, terminalFactory = terminalFactory)
        try {
            attachWorkspace(target)
            target.openHome()
            awaitUntil(target) { it.page == DenPage.HOME && it.workspaces.size == 2 }

            target.switchWorkspace("ws-two")

            val state = awaitUntil(target) {
                it.page == DenPage.HOME && it.workspace == "ws-two" &&
                    !it.busy && !it.reloading
            }
            assertEquals("ws-two", state.selectedTab)
            assertEquals(listOf("ws-two"), state.tabs.map { it.session })
            assertTrue(terminalFactory.resizes.containsKey("ws-two"))
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun switchWorkspaceToCurrentWorkspaceIsNoOp() = runBlocking {
        val transport = NavTransport()
        transport.rowsText = TWO_WORKSPACES
        transport.zmxText = TWO_ZMX
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, transport)
        try {
            attachWorkspace(target)
            target.openHome()
            awaitUntil(target) { it.page == DenPage.HOME }

            target.switchWorkspace("ws-one")

            delay(100)
            val state = target.state.value
            assertEquals(DenPage.HOME, state.page)
            assertEquals("ws-one", state.workspace)
            assertFalse(state.busy)
            assertFalse(state.reloading)
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun resizeErrorShowsForDeadLegButNotForDetachedLeg() = runBlocking {
        val transport = NavTransport()
        transport.rowsText = TWO_WORKSPACES
        transport.zmxText = TWO_ZMX
        val terminalFactory = NavTerminalFactory()
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, transport, terminalFactory = terminalFactory)
        try {
            attachWorkspace(target)
            target.openHome()
            awaitUntil(target) { it.page == DenPage.HOME && it.workspaces.size == 2 }
            target.switchWorkspace("ws-two")
            awaitUntil(target) {
                it.page == DenPage.HOME && it.workspace == "ws-two" &&
                    !it.busy && !it.reloading
            }

            transport.legs.last().resizeFailure = IOException("channel is dead")
            terminalFactory.resizes.getValue("ws-two")
                .invoke(TerminalDimensions(24, 80, 800, 600))
            awaitUntil(target) { it.errorText?.startsWith("Terminal resize failed") == true }

            target.dismissError()
            terminalFactory.resizes.getValue("ws-one")
                .invoke(TerminalDimensions(24, 80, 800, 600))
            delay(300)
            assertNull(target.state.value.errorText)
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun resizeErrorSuppressedForAttachStateFailures() = runBlocking {
        val transport = NavTransport()
        val terminalFactory = NavTerminalFactory()
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, transport, terminalFactory = terminalFactory)
        try {
            attachWorkspace(target)
            val session = target.state.value.selectedTab!!
            val leg = transport.legs.last()
            val resize = terminalFactory.resizes.getValue(session)

            leg.resizeFailure =
                IllegalArgumentException("resize names an unattached session: $session")
            resize.invoke(TerminalDimensions(24, 80, 800, 600))
            delay(300)
            assertNull(target.state.value.errorText)

            leg.resizeFailure = IllegalStateException("no workspace attached")
            resize.invoke(TerminalDimensions(24, 80, 800, 600))
            delay(300)
            assertNull(target.state.value.errorText)

            leg.resizeFailure = IOException("channel is dead")
            resize.invoke(TerminalDimensions(24, 80, 800, 600))
            awaitUntil(target) { it.errorText?.startsWith("Terminal resize failed") == true }
            Unit
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun backgroundedRouteCloseStaysSilentAndResumeReconnects() = runBlocking {
        val created = Collections.synchronizedList(mutableListOf<NavTransport>())
        val viewModelStore = ViewModelStore()
        val target = viewModel(
            viewModelStore,
            NavTransport(),
            transportFactory = { NavTransport().also { created += it } },
        )
        try {
            attachWorkspace(target)
            val first = created.first()
            assertEquals(1, first.bridges.size)

            target.onHostPause()
            first.bridges.single().finish()
            delay(500)
            assertNull(target.state.value.errorText)
            assertEquals(DenPage.ATTACHED, target.state.value.page)

            target.onHostResume()

            val state = awaitUntil(target) {
                it.page == DenPage.ATTACHED && !it.reloading && !it.busy && created.size >= 2
            }
            assertEquals(WORKSPACE, state.workspace)
            assertEquals(WORKSPACE, state.selectedTab)
            assertNull(state.errorText)
            assertEquals(2, created.size)
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun workspaceCloseFromInsideReturnsToOverview() = runBlocking {
        val created = mutableListOf<NavTransport>()
        val viewModelStore = ViewModelStore()
        val target = viewModel(
            viewModelStore,
            NavTransport(),
            transportFactory = { NavTransport().also { created += it } },
        )
        try {
            attachWorkspace(target)
            assertEquals(1, created.size)
            val bridge = created.first().bridges.single()
            withContext(Dispatchers.IO) {
                RouteBridgeCodec.writeMagic(bridge.hostWrites)
                assertTrue(RouteBridgeCodec.readMagic(bridge.hostReads))
                RouteBridgeCodec.writeFrame(bridge.hostWrites, Frame.open(55L))
                val line = """{"op":"close","workspace":"$WORKSPACE"}""" + "\n"
                RouteBridgeCodec.writeFrame(
                    bridge.hostWrites,
                    Frame.data(55L, line.encodeToByteArray()),
                )
            }

            val state = awaitUntil(target) {
                it.page == DenPage.HOME && !it.busy
            }

            assertEquals(2, created.size)
            assertTrue(state.workspaces.isNotEmpty())
            assertNull(state.selectedTab)
            assertNull(state.connectError)
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun homeSwitchesWorkspaceOpensTabAndPreservesNavigationOrigin() = runBlocking {
        val transport = NavTransport()
        transport.rowsText = TWO_WORKSPACES
        transport.zmxText = TWO_ZMX
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, transport)
        try {
            attachWorkspace(target)
            target.openHome()
            val home = awaitUntil(target) {
                it.page == DenPage.HOME && it.workspaces.size == 2 && !it.busy
            }
            assertEquals("$HOST:$PORT", home.connectedHost)
            assertEquals(listOf(WORKSPACE), home.tabs.map { it.session })

            target.switchWorkspace("ws-two")
            val switched = awaitUntil(target) {
                it.page == DenPage.HOME && it.workspace == "ws-two" &&
                    !it.busy && !it.reloading
            }
            assertEquals(listOf("ws-two"), switched.tabs.map { it.session })
            assertEquals("ws-two", switched.selectedTab)

            target.selectTab("ws-two")
            awaitUntil(target) { it.page == DenPage.ATTACHED && !it.busy }
            target.openHome()
            awaitUntil(target) { it.page == DenPage.HOME }
            target.openSettings()
            awaitUntil(target) { it.page == DenPage.SETTINGS && !it.busy }
            target.closeSettings()
            awaitUntil(target) { it.page == DenPage.HOME && !it.busy }

            target.openInfo()
            assertEquals(DenPage.INFO, target.state.value.page)
            target.closeInfo()
            assertEquals(DenPage.HOME, target.state.value.page)

            target.disconnect()
            val disconnected = awaitUntil(target) {
                it.page == DenPage.CONNECT && !it.busy
            }
            assertNull(disconnected.connectedHost)
            assertTrue(disconnected.tabs.isEmpty())
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun savedSessionRestoresToHomeWhenHomeIsInitialPage() = runBlocking {
        val transport = NavTransport()
        val reconnectStore = InMemoryReconnectStore()
        val firstStore = ViewModelStore()
        val secondStore = ViewModelStore()
        val first = viewModel(firstStore, transport, reconnectStore)
        try {
            attachWorkspace(first)
            val request = requireNotNull(reconnectStore.load())
            firstStore.clear()

            val second = viewModel(
                secondStore,
                transport,
                reconnectStore,
                initialPage = DenPage.HOME,
            )
            second.restoreReconnect(request)

            val restored = awaitUntil(second) {
                it.page == DenPage.HOME && it.selectedTab == WORKSPACE &&
                    !it.busy && !it.reloading
            }
            assertEquals(WORKSPACE, restored.workspace)
            assertEquals("$HOST:$PORT", restored.connectedHost)
            assertEquals(listOf(WORKSPACE), restored.tabs.map { it.session })
            assertNull(restored.errorText)
        } finally {
            firstStore.clear()
            secondStore.clear()
        }
    }

    @Test
    fun sshKeySessionIsSavedAfterSuccessfulRestore() = runBlocking {
        val transport = NavTransport()
        val reconnectStore = InMemoryReconnectStore()
        val viewModelStore = ViewModelStore()
        val entry = SshKeyEntry(
            keyId = "6034023326628698905",
            description = "ssh-ed25519 via OpenKeychain",
            publicKeyType = "ssh-ed25519",
            publicKeyBlob = OpenSshPublicKey.parse(KEY_LINE).encoded,
            providerPackage = "org.sufficientlysecure.keychain",
            providerLabel = "OpenKeychain",
        )
        val request = ReconnectRequest(
            WORKSPACE,
            WORKSPACE,
            DenSshConfig(
                host = HOST,
                username = "panda",
                hostKey = OpenSshPublicKey.parse(KEY_LINE),
                port = PORT,
                sshKeyEntry = entry,
            ),
        )
        reconnectStore.save(request)
        val target = viewModel(viewModelStore, transport, reconnectStore)
        try {
            target.restoreReconnect(request)

            val attached = awaitUntil(target) {
                it.page == DenPage.HOME && !it.busy && !it.reloading
            }
            assertEquals(WORKSPACE, attached.selectedTab)
            val saved = requireNotNull(reconnectStore.load())
            val savedEntry = requireNotNull(saved.config.sshKeyEntry)
            assertEquals(entry.keyId, savedEntry.keyId)
            assertEquals(entry.providerPackage, savedEntry.providerPackage)
            assertEquals(entry.providerLabel, savedEntry.providerLabel)
            assertTrue(entry.publicKeyBlob.contentEquals(savedEntry.publicKeyBlob))
            assertNull(saved.config.password)
            assertEquals("", saved.config.privateKeyData)
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun infoPageOpensAndClosesBackToConnect() = runBlocking {
        val target = DenViewModel()
        assertEquals(DenPage.CONNECT, target.state.value.page)
        target.openInfo()
        assertEquals(DenPage.INFO, target.state.value.page)
        target.closeInfo()
        assertEquals(DenPage.CONNECT, target.state.value.page)
    }

    private fun viewModel(
        store: ViewModelStore,
        transport: NavTransport,
        reconnectStore: ReconnectStore = InMemoryReconnectStore(),
        clipboardPort: ClipboardPort = ClipboardPort.NO_OP,
        transportFactory: () -> NavTransport = { transport },
        terminalFactory: DenTerminalFactory = NavTerminalFactory(),
        terminalEventGate: suspend () -> Unit = {},
        attachPublicationGate: suspend () -> Unit = {},
        initialPage: DenPage = DenPage.CONNECT,
    ): DenViewModel {
        val factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return modelClass.cast(
                    DenViewModel(
                        terminalFactory = terminalFactory,
                        hostKeyStore = InMemoryDenHostKeyStore(),
                        reconnectStore = reconnectStore,
                        clipboardPort = clipboardPort,
                        transportFactory = { config -> transportFactory() },
                        terminalEventGate = terminalEventGate,
                        attachPublicationGate = attachPublicationGate,
                        initialPage = initialPage,
                    ),
                )!!
            }
        }
        return ViewModelProvider(store, factory)[DenViewModel::class.java]
    }

    private suspend fun attachWorkspace(target: DenViewModel) {
        connect(target)
        awaitUntil(target) { it.page == DenPage.HOME && !it.busy }
        target.takeover(WORKSPACE)
        awaitUntil(target) { it.page == DenPage.ATTACHED && !it.busy }
    }

    private fun connect(target: DenViewModel) {
        target.onHostChange(HOST)
        target.onPortChange(PORT.toString())
        target.onUsernameChange("panda")
        target.onAuthMethodChange(ConnectAuthMethod.PASSWORD)
        target.onHostKeyChange(KEY_LINE)
        target.onPasswordChange("secret")
        target.connect()
    }

    private suspend fun awaitUntil(target: DenViewModel, predicate: (DenUiState) -> Boolean): DenUiState {
        withTimeout(5_000) {
            while (!predicate(target.state.value)) {
                delay(10)
            }
        }
        return target.state.value
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DenViewModelSshKeyInteractionTest {
    @Test
    fun initialAuthenticationInteractionRetriesConnect() = runBlocking {
        val calls = AtomicInteger(0)
        val transport = NavTransport()
        val pendingIntent = pendingIntent()
        val viewModelStore = ViewModelStore()
        val target = newViewModel(viewModelStore) {
            if (calls.incrementAndGet() == 1) {
                throw SshKeyUserInteractionRequired(pendingIntent)
            }
            transport
        }
        val interactions = Collections.synchronizedList(mutableListOf<PendingIntent>())
        val collector = launch { target.sshKeyInteraction.collect { interactions += it } }
        try {
            awaitInteractionCollector(target)
            connectWithSshKey(target)
            awaitUntil(target) { interactions.isNotEmpty() && !it.busy }
            assertEquals(1, calls.get())
            assertEquals(listOf(pendingIntent), interactions)
            assertNull(target.state.value.connectError)

            target.onSshKeyActivityResult(true, null, "")

            val connected = awaitUntil(target) {
                it.page == DenPage.HOME && !it.busy
            }
            assertEquals(2, calls.get())
            assertEquals("$HOST:$PORT", connected.connectedHost)
            assertEquals(1, interactions.size)
            assertNull(connected.connectError)
        } finally {
            collector.cancel()
            viewModelStore.clear()
        }
    }

    @Test
    fun authenticationInteractionRetriesReconnectWithoutDuplicateTransport() = runBlocking {
        val calls = AtomicInteger(0)
        val first = NavTransport()
        val second = NavTransport()
        val pendingIntent = pendingIntent()
        val viewModelStore = ViewModelStore()
        val target = newViewModel(viewModelStore) {
            when (calls.incrementAndGet()) {
                1 -> first
                2 -> throw SshKeyUserInteractionRequired(pendingIntent)
                else -> second
            }
        }
        val interactions = Collections.synchronizedList(mutableListOf<PendingIntent>())
        val collector = launch { target.sshKeyInteraction.collect { interactions += it } }
        try {
            awaitInteractionCollector(target)
            connectWithSshKey(target)
            awaitUntil(target) { it.page == DenPage.HOME && !it.busy }
            target.takeover(WORKSPACE)
            awaitUntil(target) { it.page == DenPage.ATTACHED && !it.busy }
            assertEquals(1, calls.get())

            target.reconnect()
            awaitUntil(target) {
                interactions.isNotEmpty() && !it.busy && !it.reloading
            }
            assertEquals(2, calls.get())
            assertEquals(listOf(pendingIntent), interactions)
            assertNull(target.state.value.errorText)

            target.onSshKeyActivityResult(true, null, "")

            val restored = awaitUntil(target) {
                calls.get() == 3 && second.legs.isNotEmpty() && !it.busy && !it.reloading
            }
            assertEquals(WORKSPACE, restored.selectedTab)
            assertEquals(1, interactions.size)
            assertNull(restored.errorText)
        } finally {
            collector.cancel()
            viewModelStore.clear()
        }
    }

    private fun newViewModel(
        store: ViewModelStore,
        transportFactory: suspend (DenSshConfig) -> RouteBridgeTransport,
    ): DenViewModel = DenViewModel(
        terminalFactory = NavTerminalFactory(),
        hostKeyStore = InMemoryDenHostKeyStore(),
        transportFactory = transportFactory,
    ).also { store.put("vm", it) }

    private fun connectWithSshKey(target: DenViewModel) {
        target.onHostChange(HOST)
        target.onPortChange(PORT.toString())
        target.onUsernameChange("panda")
        target.onHostKeyChange(KEY_LINE)
        target.putSshKeyEntry(
            SshKeyEntry(
                keyId = "6034023326628698905",
                description = "ssh-ed25519 via OpenKeychain",
                publicKeyType = "ssh-ed25519",
                publicKeyBlob = OpenSshPublicKey.parse(KEY_LINE).encoded,
                providerPackage = "org.sufficientlysecure.keychain",
                providerLabel = "OpenKeychain",
            ),
        )
        target.connect()
    }

    private fun pendingIntent(): PendingIntent = PendingIntent.getActivity(
        RuntimeEnvironment.getApplication(),
        0,
        Intent("org.example.RETRY_SSH_KEY"),
        PendingIntent.FLAG_IMMUTABLE,
    )

    private suspend fun awaitInteractionCollector(target: DenViewModel) {
        withTimeout(5_000) {
            while (target.sshKeyInteractionCollectorCount.value == 0) {
                delay(10)
            }
        }
    }

    private suspend fun awaitUntil(
        target: DenViewModel,
        predicate: (DenUiState) -> Boolean,
    ): DenUiState {
        withTimeout(5_000) {
            while (!predicate(target.state.value)) {
                delay(10)
            }
        }
        return target.state.value
    }
}
