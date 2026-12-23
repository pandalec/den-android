package de.pandale.den.android.ui

import androidx.lifecycle.ViewModel
import de.pandale.den.android.client.DenClientSession
import de.pandale.den.android.client.DenClientSessionListener
import de.pandale.den.android.client.RouteBridgeTransport
import de.pandale.den.android.core.ControllerState
import de.pandale.den.android.core.ViewerRoute
import de.pandale.den.android.core.WorkspaceAttach
import de.pandale.den.android.ssh.CbsshWorkspaceTransport
import de.pandale.den.android.ssh.DenSshConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.connectbot.terminal.TerminalDimensions
import org.connectbot.terminal.TerminalEmulator

private const val LEG_BUFFER_BYTES = 256 * 1024
private const val PREVIEW_BYTES = 16 * 1024

class DenViewModel(
    private val terminalFactory: DenTerminalFactory = TermlibTerminalFactory(),
    private val transportFactory: suspend (DenSshConfig) -> RouteBridgeTransport = {
        CbsshWorkspaceTransport.connect(it)
    },
) : ViewModel() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val operationMutex = Mutex()
    private val lifecycleLock = Any()
    private val buffers = LegOutputBuffers(LEG_BUFFER_BYTES)
    private val terminals = DenTerminalRegistry(
        terminalFactory,
        ::onTerminalKeyboardInput,
        ::onTerminalResize,
    )
    private val mutableState = MutableStateFlow(DenUiState())

    val state: StateFlow<DenUiState> = mutableState

    @Volatile
    private var session: DenClientSession? = null

    @Volatile
    private var retainedConfig: DenSshConfig? = null

    @Volatile
    private var cleared = false

    @Volatile
    private var activeGeneration = 0L

    @Volatile
    private var currentRoutePath: String? = null

    private var generationCounter = 0L

    private fun nextGeneration(): Long = synchronized(lifecycleLock) { ++generationCounter }

    private fun createListener(generation: Long): DenClientSessionListener =
        object : DenClientSessionListener {
            private fun isStale(): Boolean = cleared || generation != activeGeneration

            override fun onLegsReady(state: ControllerState) {
                if (isStale()) {
                    return
                }
                terminals.sync(state.legs)
            }

            override fun onLegOutput(session: String, data: ByteArray) {
                if (isStale()) {
                    return
                }
                try {
                    if (!terminals.append(session, data)) {
                        mutableState.update {
                            it.copy(errorText = "Terminal leg is not ready: $session")
                        }
                    }
                } catch (error: Exception) {
                    mutableState.update {
                        it.copy(errorText = "Terminal output failed for $session: ${error.describe()}")
                    }
                }
                buffers.append(session, data)
                val current = mutableState.value
                if (current.page == DenPage.ATTACHED && current.selectedTab == session) {
                    mutableState.update {
                        it.copy(outputText = buffers.snapshotText(session, PREVIEW_BYTES))
                    }
                }
            }

            override fun onStatus(session: String, status: String) {
                if (isStale()) {
                    return
                }
                mutableState.update { it.copy(statusText = "$session: $status") }
            }

            override fun onNotify(session: String, body: String) {
                if (isStale()) {
                    return
                }
                mutableState.update { it.copy(notifyText = "$session: $body") }
            }

            override fun onClipboard(mime: String, data: String) {
                if (isStale()) {
                    return
                }
                mutableState.update { it.copy(clipboardMime = mime) }
            }

            override fun onCloseRequested(workspace: String) {
                if (isStale()) {
                    return
                }
                scope.launch {
                    operationMutex.withLock {
                        mutableState.update { it.copy(busy = true) }
                        try {
                            performDetach(workspace)
                        } finally {
                            mutableState.update { it.copy(busy = false) }
                        }
                    }
                }
            }

            override fun onRouteClosed(route: ViewerRoute, error: Throwable?) {
                if (isStale() || route.path != currentRoutePath) {
                    return
                }
                val detail = error?.message ?: error?.javaClass?.simpleName ?: "no detail"
                mutableState.update { it.copy(errorText = "Route ${route.path} closed: $detail") }
            }

            override fun onLegClosed(session: String, error: Throwable) {
                if (isStale()) {
                    return
                }
                mutableState.update {
                    it.copy(errorText = "Leg $session closed: ${error.describe()}")
                }
            }

            override fun onStateChanged(state: ControllerState) {
                if (isStale() || state.route.path != currentRoutePath) {
                    return
                }
                val selected = state.selected.identity.name
                mutableState.update { current ->
                    if (current.page != DenPage.ATTACHED) {
                        current
                    } else {
                        current.copy(
                            workspace = state.plan.workspace,
                            attachedCount = state.attachedCount,
                            tabs = state.plan.renderTabs.map {
                                TabRowState(it.identity.name, it.title)
                            },
                            selectedTab = selected,
                            outputText = buffers.snapshotText(selected, PREVIEW_BYTES),
                        )
                    }
                }
            }
        }

    fun onHostChange(value: String) = updateForm(ConnectField.HOST) { it.copy(host = value) }

    fun onPortChange(value: String) = updateForm(ConnectField.PORT) { it.copy(port = value) }

    fun onUsernameChange(value: String) = updateForm(ConnectField.USERNAME) { it.copy(username = value) }

    fun onPrivateKeyChange(value: String) = updateForm(ConnectField.PRIVATE_KEY) { it.copy(privateKey = value) }

    fun onHostKeyChange(value: String) = updateForm(ConnectField.HOST_KEY) { it.copy(hostKey = value) }

    fun onPassphraseChange(value: String) = updateForm(null) { it.copy(passphrase = value) }

    fun onInputLineChange(value: String) {
        mutableState.update { it.copy(inputLine = value) }
    }

    fun terminalFor(session: String?): TerminalEmulator? {
        return session?.let(terminals::terminal)
    }

    fun pasteTerminalInput(session: String?, text: String) {
        if (session == null || text.isEmpty()) {
            return
        }
        if (!terminals.paste(session, text)) {
            mutableState.update { it.copy(errorText = "Terminal leg is not ready: $session") }
        }
    }

    fun connect() {
        if (cleared || session != null) {
            return
        }
        when (val result = ConnectFormValidator.validate(mutableState.value.form.toInput())) {
            is ConnectFormResult.Invalid -> mutableState.update {
                it.copy(form = it.form.copy(errors = result.errors))
            }
            is ConnectFormResult.Valid -> launchOperation {
                if (cleared || session != null || mutableState.value.page != DenPage.CONNECT) {
                    return@launchOperation
                }
                var created: DenClientSession? = null
                try {
                    val transport = transportFactory(result.config)
                    val generation = nextGeneration()
                    val newSession = DenClientSession(transport, scope, createListener(generation))
                    created = newSession
                    val workspaces = newSession.listWorkspaces()
                    val published = synchronized(lifecycleLock) {
                        if (cleared) {
                            false
                        } else {
                            session = newSession
                            retainedConfig = result.config
                            activeGeneration = generation
                            true
                        }
                    }
                    if (!published) {
                        return@launchOperation
                    }
                    created = null
                    currentRoutePath = null
                    buffers.clear()
                    mutableState.update {
                        it.copy(
                            page = DenPage.WORKSPACES,
                            form = it.form.copy(
                                privateKey = "",
                                passphrase = "",
                                errors = emptyMap(),
                            ),
                            connectError = null,
                            workspaces = workspaces.toRows(),
                            listError = null,
                            closeRequestedWorkspace = null,
                        )
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    mutableState.update { it.copy(connectError = error.describe()) }
                } finally {
                    val leaked = created
                    if (leaked != null) {
                        withContext(NonCancellable) {
                            try {
                                leaked.detach()
                            } catch (error: CancellationException) {
                                throw error
                            } catch (closeError: Throwable) {
                            }
                        }
                    }
                }
            }
        }
    }

    fun refresh() {
        val current = session ?: return
        launchOperation {
            if (cleared || session !== current || mutableState.value.page != DenPage.WORKSPACES) {
                return@launchOperation
            }
            try {
                val workspaces = current.listWorkspaces()
                mutableState.update {
                    it.copy(workspaces = workspaces.toRows(), listError = null)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                mutableState.update { it.copy(listError = error.describe()) }
            }
        }
    }

    fun takeover(workspace: String) {
        val current = session ?: return
        launchOperation {
            if (cleared || session !== current || mutableState.value.page != DenPage.WORKSPACES) {
                return@launchOperation
            }
            val route = try {
                current.createRoute()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                mutableState.update { it.copy(listError = error.describe()) }
                return@launchOperation
            }
            buffers.clear()
            try {
                val attached = current.takeover(workspace, route)
                mutableState.update { it.withAttached(attached) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                try {
                    current.detach()
                } catch (closeError: CancellationException) {
                    throw closeError
                } catch (closeError: Throwable) {
                    error.addSuppressed(closeError)
                }
                synchronized(lifecycleLock) {
                    if (session === current) {
                        session = null
                        retainedConfig = null
                        activeGeneration = 0L
                    }
                }
                currentRoutePath = null
                buffers.clear()
                mutableState.update {
                    it.copy(
                        page = DenPage.CONNECT,
                        workspaces = emptyList(),
                        connectError = "Takeover failed: ${error.describe()}",
                    )
                }
                terminals.clear()
            }
        }
    }

    fun selectTab(sessionName: String) {
        val current = session ?: return
        if (mutableState.value.selectedTab == sessionName) {
            return
        }
        launchOperation {
            if (cleared || session !== current || mutableState.value.page != DenPage.ATTACHED) {
                return@launchOperation
            }
            try {
                val tab = current.select(sessionName)
                mutableState.update {
                    it.copy(
                        selectedTab = tab.identity.name,
                        outputText = buffers.snapshotText(tab.identity.name, PREVIEW_BYTES),
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                mutableState.update { it.copy(errorText = error.describe()) }
            }
        }
    }

    fun sendInput() {
        val current = session ?: return
        val snapshot = mutableState.value
        val target = snapshot.selectedTab ?: return
        val line = snapshot.inputLine
        if (line.isEmpty()) {
            return
        }
        launchOperation {
            if (cleared || session !== current || mutableState.value.page != DenPage.ATTACHED) {
                return@launchOperation
            }
            try {
                current.writeInput(target, (line + "\n").toByteArray(Charsets.UTF_8))
                mutableState.update { it.copy(inputLine = "") }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                mutableState.update { it.copy(errorText = error.describe()) }
            }
        }
    }

    fun reconnect() {
        val current = session ?: return
        val config = retainedConfig ?: return
        launchOperation {
            if (cleared || session !== current || mutableState.value.page != DenPage.ATTACHED) {
                return@launchOperation
            }
            var freshTransport: RouteBridgeTransport? = null
            var handedOff = false
            try {
                val transport = transportFactory(config)
                freshTransport = transport
                val attached = current.reconnect(transport)
                handedOff = true
                mutableState.update { it.withAttached(attached) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                val dead = try {
                    current.state() == null
                } catch (stateError: CancellationException) {
                    throw stateError
                } catch (stateError: Throwable) {
                    true
                }
                if (dead) {
                    synchronized(lifecycleLock) {
                        if (session === current) {
                            session = null
                            retainedConfig = null
                            activeGeneration = 0L
                        }
                    }
                    currentRoutePath = null
                    buffers.clear()
                    mutableState.update {
                        it.copy(
                            page = DenPage.CONNECT,
                            workspaces = emptyList(),
                            workspace = null,
                            attachedCount = 0,
                            tabs = emptyList(),
                            selectedTab = null,
                            outputText = "",
                            connectError = "Reconnect failed and the session closed: ${error.describe()}",
                        )
                    }
                    terminals.clear()
                } else {
                    mutableState.update {
                        it.copy(errorText = "Reconnect failed: ${error.describe()}")
                    }
                }
            } finally {
                val unhanded = freshTransport
                if (unhanded != null && !handedOff) {
                    withContext(NonCancellable) {
                        try {
                            unhanded.close()
                        } catch (error: CancellationException) {
                            throw error
                        } catch (closeError: Throwable) {
                        }
                    }
                }
            }
        }
    }

    fun detach() = requestDetach()

    fun disconnect() = requestDetach()

    private fun requestDetach() {
        if (session == null) {
            return
        }
        launchOperation { performDetach(null) }
    }

    private suspend fun performDetach(closeRequestedWorkspace: String?) {
        val current = session
        var failure: String? = null
        if (current != null) {
            try {
                current.detach()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                failure = error.describe()
            }
        }
        synchronized(lifecycleLock) {
            if (session === current) {
                session = null
                retainedConfig = null
                activeGeneration = 0L
            }
        }
        currentRoutePath = null
        buffers.clear()
        mutableState.update {
            it.copy(
                page = DenPage.CONNECT,
                workspaces = emptyList(),
                listError = null,
                workspace = null,
                attachedCount = 0,
                tabs = emptyList(),
                selectedTab = null,
                statusText = null,
                notifyText = null,
                errorText = null,
                clipboardMime = null,
                closeRequestedWorkspace = if (failure == null) closeRequestedWorkspace else null,
                connectError = failure?.let { "Detach failed: $it" },
                outputText = "",
                inputLine = "",
            )
        }
        terminals.clear()
    }

    private fun onTerminalKeyboardInput(sessionName: String, data: ByteArray) {
        scope.launch {
            val current = session ?: return@launch
            try {
                current.writeInput(sessionName, data)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (session === current) {
                    mutableState.update {
                        it.copy(errorText = "Terminal input failed for $sessionName: ${error.describe()}")
                    }
                }
            }
        }
    }

    private fun onTerminalResize(sessionName: String, dimensions: TerminalDimensions) {
        scope.launch {
            val current = session ?: return@launch
            try {
                current.resize(
                    sessionName,
                    dimensions.columns,
                    dimensions.rows,
                    dimensions.widthPixels,
                    dimensions.heightPixels,
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (session === current) {
                    mutableState.update {
                        it.copy(errorText = "Terminal resize failed for $sessionName: ${error.describe()}")
                    }
                }
            }
        }
    }

    private fun updateForm(
        field: ConnectField?,
        block: (ConnectFormState) -> ConnectFormState,
    ) {
        mutableState.update { current ->
            val changed = block(current.form)
            current.copy(
                form = changed.copy(
                    errors = if (field == null) changed.errors else changed.errors - field,
                ),
                connectError = null,
                closeRequestedWorkspace = null,
            )
        }
    }

    private fun launchOperation(block: suspend () -> Unit) {
        scope.launch {
            operationMutex.withLock {
                mutableState.update { it.copy(busy = true) }
                try {
                    block()
                } finally {
                    mutableState.update { it.copy(busy = false) }
                }
            }
        }
    }

    private fun DenUiState.withAttached(attached: ControllerState): DenUiState {
        terminals.sync(attached.legs)
        val selected = attached.selected.identity.name
        currentRoutePath = attached.route.path
        return copy(
            page = DenPage.ATTACHED,
            workspace = attached.plan.workspace,
            attachedCount = attached.attachedCount,
            tabs = attached.plan.renderTabs.map { TabRowState(it.identity.name, it.title) },
            selectedTab = selected,
            statusText = null,
            notifyText = null,
            errorText = null,
            clipboardMime = null,
            outputText = buffers.snapshotText(selected, PREVIEW_BYTES),
            inputLine = "",
            listError = null,
        )
    }

    private fun List<WorkspaceAttach>.toRows(): List<WorkspaceRowState> = map { attach ->
        WorkspaceRowState(
            name = attach.workspace,
            tabTitles = attach.renderTabs.map { it.title },
        )
    }

    private fun Throwable.describe(): String = message ?: javaClass.simpleName

    override fun onCleared() {
        val current = synchronized(lifecycleLock) {
            cleared = true
            activeGeneration = 0L
            val existing = session
            session = null
            retainedConfig = null
            existing
        }
        currentRoutePath = null
        terminals.clear()
        if (current == null) {
            scope.cancel()
        } else {
            scope.launch {
                try {
                    current.detach()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                } finally {
                    scope.cancel()
                }
            }
        }
    }
}
