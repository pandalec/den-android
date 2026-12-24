package de.pandale.den.android.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import de.pandale.den.android.client.RouteBridge
import de.pandale.den.android.client.RouteBridgeTransport
import de.pandale.den.android.core.AttachLeg
import de.pandale.den.android.core.CommandResult
import de.pandale.den.android.core.DenCommand
import de.pandale.den.android.core.SessionIdentity
import de.pandale.den.android.ssh.InMemoryDenHostKeyStore
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.connectbot.terminal.TerminalDimensions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val HOST = "10.10.10.12"
private const val PORT = 22
private const val KEY_LINE =
    "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIMuE/9Eu5hFyPfJKfZmcV2TdbgDvDcKrw9HkVEFRwZ8h"
private const val WORKSPACE = "ws-one"
private const val PING =
    """{"protocol_version":2,"protocol_min":2,"version":"0.10.9","backend":"niri","compositor":true,"capabilities":48}"""
private const val ROWS =
    """[{"name":"ws-one","kind":"workspace","display":"one","workspace":null,"created":40,"pid":1000}]"""
private const val ZMX = "ws-one\n"

private class NavLeg(override val identity: SessionIdentity) : AttachLeg {
    override val output = Channel<ByteArray>(Channel.UNLIMITED)
    var closed = false

    override suspend fun writeInput(data: ByteArray) = Unit

    override suspend fun resize(
        widthChars: Int,
        heightRows: Int,
        widthPixels: Int,
        heightPixels: Int,
    ): Boolean = true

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
    var closed = false

    override suspend fun awaitExit(): Int = 0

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

private class NavTransport : RouteBridgeTransport {
    val legs = mutableListOf<NavLeg>()
    val bridges = mutableListOf<NavBridge>()
    var closeCount = 0
    var failDetachViewer = false
    var failList = false
    var failRoute = false

    override suspend fun exec(command: String): CommandResult {
        if (failList && command == DenCommand.list()) {
            throw IllegalStateException("list failure")
        }
        if (failDetachViewer && command.startsWith("'den' 'detach-viewer'")) {
            throw IllegalStateException("detach-viewer failure")
        }
        val stdout = when {
            command == DenCommand.ping() -> PING
            command == DenCommand.list() -> ROWS
            command == DenCommand.zmxList() -> ZMX
            command.startsWith("'sh' '-c'") -> "/run/user/1000/den"
            else -> ""
        }
        return CommandResult(command, 0, stdout, "")
    }

    override suspend fun attach(command: String, identity: SessionIdentity): AttachLeg {
        return NavLeg(identity).also { legs += it }
    }

    override suspend fun openRouteBridge(command: String): RouteBridge {
        if (failRoute) {
            throw IllegalStateException("route failure")
        }
        return NavBridge().also { bridges += it }
    }

    override suspend fun close() {
        closeCount += 1
    }
}

private class NavTerminalFactory : DenTerminalFactory {
    override fun create(
        session: String,
        onKeyboardInput: (ByteArray) -> Unit,
        onResize: (TerminalDimensions) -> Unit,
    ): DenTerminal {
        return object : DenTerminal {
            override val emulator = null
            override fun writeInput(data: ByteArray) = Unit
            override fun pasteText(text: String) = Unit
            override fun close() = Unit
        }
    }
}

class DenViewModelNavigationTest {
    @Test
    fun backToWorkspacesListsAgainAndAllowsNewTakeover() = runBlocking {
        val transport = NavTransport()
        val reconnectStore = InMemoryReconnectStore()
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, transport, reconnectStore)
        try {
            connect(target)
            awaitUntil(target) { it.page == DenPage.WORKSPACES && !it.busy }

            target.takeover(WORKSPACE)
            val attached = awaitUntil(target) { it.page == DenPage.ATTACHED && !it.busy }
            assertEquals(WORKSPACE, attached.selectedTab)
            assertEquals(1, transport.bridges.size)

            target.backToWorkspaces()
            val listed = awaitUntil(target) { it.page == DenPage.WORKSPACES && !it.busy }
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
            awaitUntil(target) { it.page == DenPage.WORKSPACES && !it.busy }
            target.takeover(WORKSPACE)
            awaitUntil(target) { it.page == DenPage.ATTACHED && !it.busy }

            transport.failDetachViewer = true
            target.backToWorkspaces()

            val listed = awaitUntil(target) { it.page == DenPage.WORKSPACES && !it.busy }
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
            awaitUntil(target) { it.page == DenPage.WORKSPACES && !it.busy }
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
            awaitUntil(first) { it.page == DenPage.WORKSPACES && !it.busy }
            first.takeover(WORKSPACE)
            awaitUntil(first) { it.page == DenPage.ATTACHED && !it.busy }
            assertEquals(WORKSPACE, reconnectStore.load()?.workspace)

            firstStore.clear()
            second.restoreReconnect()

            val restored = awaitUntil(second) { it.page == DenPage.ATTACHED && !it.busy }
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

            awaitUntil(second) { it.page == DenPage.WORKSPACES && !it.busy }
            assertNull(reconnectStore.load())
            assertFalse(reconnectStore.hasSavedRequest())
        } finally {
            firstStore.clear()
            secondStore.clear()
        }
    }

    private fun viewModel(
        store: ViewModelStore,
        transport: NavTransport,
        reconnectStore: ReconnectStore = InMemoryReconnectStore(),
    ): DenViewModel {
        val factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return modelClass.cast(
                    DenViewModel(
                        terminalFactory = NavTerminalFactory(),
                        hostKeyStore = InMemoryDenHostKeyStore(),
                        reconnectStore = reconnectStore,
                        transportFactory = { transport },
                    ),
                )!!
            }
        }
        return ViewModelProvider(store, factory)[DenViewModel::class.java]
    }

    private suspend fun attachWorkspace(target: DenViewModel) {
        connect(target)
        awaitUntil(target) { it.page == DenPage.WORKSPACES && !it.busy }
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
