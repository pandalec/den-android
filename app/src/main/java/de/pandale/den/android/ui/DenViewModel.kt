package de.pandale.den.android.ui

import androidx.lifecycle.ViewModel
import de.pandale.den.android.client.DenClientSession
import de.pandale.den.android.client.DenClientSessionListener
import de.pandale.den.android.client.RouteBridgeTransport
import de.pandale.den.android.core.ControllerState
import de.pandale.den.android.core.OpenUrlValidator
import de.pandale.den.android.core.ViewerRoute
import de.pandale.den.android.core.WorkspaceAttach
import de.pandale.den.android.core.WorkspacePicker
import de.pandale.den.android.ssh.CbsshWorkspaceTransport
import de.pandale.den.android.ssh.DenHostKeyStore
import de.pandale.den.android.ssh.DenSshConfig
import de.pandale.den.android.ssh.InMemoryDenHostKeyStore
import de.pandale.den.android.ssh.SshKeyAgent
import de.pandale.den.android.ssh.SshKeyEntry
import de.pandale.den.android.ssh.SshKeyStore
import de.pandale.den.android.ssh.SshKeyUserInteractionRequired
import de.pandale.den.android.ssh.OpenSshPublicKey
import de.pandale.den.android.ssh.ProviderChoiceRequired
import de.pandale.den.android.ssh.SshHostKeyUnknownException
import de.pandale.den.android.ssh.SshInstallCommand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.connectbot.sshlib.KeyFingerprint
import org.connectbot.sshlib.PublicKey
import org.connectbot.terminal.SelectionController
import org.connectbot.terminal.SelectionMode
import org.connectbot.terminal.TerminalDimensions
import org.connectbot.terminal.TerminalEmulator
import org.connectbot.terminal.VTermKey

private const val LEG_BUFFER_BYTES = 256 * 1024
private const val PREVIEW_BYTES = 16 * 1024
private const val PREVIEW_CHARS = 2_000
private const val PREVIEW_LINES = 8

private data class PendingHostKey(
    val config: DenSshConfig,
    val key: PublicKey,
    val restore: ReconnectRequest? = null,
)

private enum class SshKeyInteractionPurpose {
    SELECT_KEY,
    AUTHENTICATE,
}

private data class PendingSshKeyAuth(
    val config: DenSshConfig,
    val acknowledgedKey: PublicKey?,
    val restore: ReconnectRequest?,
)

private sealed interface TerminalEvent {
    val session: DenClientSession
    val routePath: String
    val sessionName: String

    data class Input(
        override val session: DenClientSession,
        override val routePath: String,
        override val sessionName: String,
        val data: ByteArray,
    ) : TerminalEvent

    data class MouseWheel(
        override val session: DenClientSession,
        override val routePath: String,
        override val sessionName: String,
        val column: Int,
        val row: Int,
        val up: Boolean,
    ) : TerminalEvent

    data class MouseClick(
        override val session: DenClientSession,
        override val routePath: String,
        override val sessionName: String,
        val column: Int,
        val row: Int,
    ) : TerminalEvent

    data class Resize(
        override val session: DenClientSession,
        override val routePath: String,
        override val sessionName: String,
        val dimensions: TerminalDimensions,
    ) : TerminalEvent
}

internal class OrderedEventPump<T>(
    scope: CoroutineScope,
    private val beforeHandle: suspend () -> Unit = {},
    private val handler: suspend (T) -> Unit,
) {
    private val events = Channel<T>(Channel.UNLIMITED)

    init {
        scope.launch {
            for (event in events) {
                try {
                    beforeHandle()
                    handler(event)
                } catch (_: CancellationException) {
                    coroutineContext.ensureActive()
                }
            }
        }
    }

    fun send(event: T) {
        events.trySend(event)
    }

    fun close() {
        events.close()
    }
}

private val CSI_COLOR_SCHEME_QUERY = byteArrayOf(0x1b, 0x5b, 0x3f, 0x39, 0x39, 0x36, 0x6e)
private val CSI_COLOR_SCHEME_DARK = byteArrayOf(0x1b, 0x5b, 0x3f, 0x39, 0x39, 0x37, 0x3b, 0x31, 0x6e)
private val CSI_COLOR_SCHEME_LIGHT = byteArrayOf(0x1b, 0x5b, 0x3f, 0x39, 0x39, 0x37, 0x3b, 0x32, 0x6e)

private fun ByteArray.indexOf(pattern: ByteArray, start: Int = 0): Int {
    if (pattern.isEmpty()) return start
    if (start > size - pattern.size) return -1
    for (index in start..size - pattern.size) {
        var matched = true
        for (offset in pattern.indices) {
            if (this[index + offset] != pattern[offset]) {
                matched = false
                break
            }
        }
        if (matched) return index
    }
    return -1
}

class DenViewModel internal constructor(
    private val terminalFactory: DenTerminalFactory = TermlibTerminalFactory(),
    private val hostKeyStore: DenHostKeyStore = InMemoryDenHostKeyStore(),
    private val knownHostStore: KnownHostStore = InMemoryKnownHostStore(),
    private val themeStore: ThemeStore = InMemoryThemeStore(),
    private val reconnectStore: ReconnectStore = InMemoryReconnectStore(),
    private val clipboardPort: ClipboardPort = ClipboardPort.NO_OP,
    private val sshKeyAgent: SshKeyAgent? = null,
    private val sshKeyStore: SshKeyStore? = null,
    private val terminalEventGate: suspend () -> Unit = {},
    private val attachPublicationGate: suspend () -> Unit = {},
    initialPage: DenPage = DenPage.CONNECT,
    initialPtyWidthChars: Int = 0,
    initialPtyHeightRows: Int = 0,
    private val transportFactory: suspend (DenSshConfig) -> RouteBridgeTransport = {
        CbsshWorkspaceTransport.connect(it, sshKeyAgent)
    },
) : ViewModel() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val operationMutex = Mutex()
    private val lifecycleLock = Any()
    private var hostResumeGeneration = 0L

    @Volatile
    private var lastPtyWidthChars: Int = initialPtyWidthChars

    @Volatile
    private var lastPtyHeightRows: Int = initialPtyHeightRows

    private val mutableSshKeyInteraction = MutableSharedFlow<android.app.PendingIntent>(
        extraBufferCapacity = 1,
    )
    val sshKeyInteraction: SharedFlow<android.app.PendingIntent> = mutableSshKeyInteraction
    internal val sshKeyInteractionCollectorCount: StateFlow<Int>
        get() = mutableSshKeyInteraction.subscriptionCount

    private val mutableLinkEvents = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val linkEvents: SharedFlow<String> = mutableLinkEvents

    @Volatile
    private var hostResumed = true

    private val buffers = LegOutputBuffers(LEG_BUFFER_BYTES)
    private val mouseModes = TerminalMouseModeTracker()
    private val terminals = DenTerminalRegistry(
        terminalFactory,
        ::onTerminalKeyboardInput,
        ::onTerminalResize,
        { mutableState.value.resolvedTerminalTheme },
        ::onTerminalClipboardCopy,
    )
    private val mutableState = MutableStateFlow(DenUiState(page = initialPage))

    val state: StateFlow<DenUiState> = mutableState

    val modifiers = StickyModifierManager()

    init {
        mutableState.update {
            it.copy(
                knownHosts = knownHostStore.loadAll(),
                theme = themeStore.load(),
                terminalTheme = themeStore.loadTerminalTheme(),
                terminalThemeMode = themeStore.loadTerminalThemeMode(),
                fontSizeSp = themeStore.loadFontSizeSp(),
                terminalFont = themeStore.loadTerminalFont(),
                extraKeys = themeStore.loadExtraKeys(),
            )
        }
    }

    @Volatile
    private var session: DenClientSession? = null

    @Volatile
    private var retainedConfig: DenSshConfig? = null

    @Volatile
    private var pendingHostKey: PendingHostKey? = null

    private var settingsReturnPage: DenPage? = null
    private var infoReturnPage: DenPage? = null

    @Volatile
    private var sshKeyInteractionPurpose: SshKeyInteractionPurpose? = null

    @Volatile
    private var pendingSshKeyAuth: PendingSshKeyAuth? = null

    @Volatile
    private var cleared = false

    @Volatile
    private var activeGeneration = 0L

    @Volatile
    private var currentRoutePath: String? = null

    private var generationCounter = 0L

    private val colorSchemeQueryBuffers = mutableMapOf<String, ByteArray>()

    private val terminalEvents = OrderedEventPump(scope, terminalEventGate, ::handleTerminalEvent)

    private fun nextGeneration(): Long = synchronized(lifecycleLock) { ++generationCounter }

    private fun updateHostResume(resumed: Boolean): Long = synchronized(lifecycleLock) {
        hostResumed = resumed
        ++hostResumeGeneration
    }

    private fun isResumeTicketCurrent(
        ticket: Long,
        current: DenClientSession,
        routePath: String,
    ): Boolean = synchronized(lifecycleLock) {
        !cleared && hostResumed && hostResumeGeneration == ticket && session === current &&
            currentRoutePath == routePath
    }

    private fun createListener(generation: Long): DenClientSessionListener =
        object : DenClientSessionListener {
            private fun isStale(): Boolean = cleared || generation != activeGeneration

            override fun onLegsReady(state: ControllerState) {
                if (isStale()) {
                    return
                }
                mouseModes.retain(state.legs.map { it.identity.name }.toSet())
                retainColorSchemeBuffers(state.legs.map { it.identity.name }.toSet())
                terminals.sync(state.legs)
            }

            override fun onLegReset(session: String) {
                if (isStale()) {
                    return
                }
                mouseModes.reset(session)
                val current = mutableState.value
                if (current.page == DenPage.ATTACHED && current.selectedTab == session) {
                    mutableState.update { it.copy(mouseWheel = false) }
                }
            }

            override fun onLegModeHistory(session: String, data: ByteArray) {
                if (isStale()) {
                    return
                }
                val mouseWheel = mouseModes.accept(session, data)
                val current = mutableState.value
                if (current.page == DenPage.ATTACHED && current.selectedTab == session) {
                    mutableState.update { it.copy(mouseWheel = mouseWheel) }
                }
            }

            override fun onLegOutput(session: String, data: ByteArray) {
                if (isStale()) {
                    return
                }
                val mouseWheel = mouseModes.accept(session, data)
                interceptColorSchemeQuery(session, data)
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
                        it.copy(
                            outputText = buffers.snapshotText(session, PREVIEW_BYTES),
                            mouseWheel = mouseWheel,
                        )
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
                try {
                    clipboardPort.copyImage(mime, data)
                    mutableState.update { it.copy(clipboardMime = mime, errorText = null) }
                } catch (error: Exception) {
                    mutableState.update {
                        it.copy(errorText = "Clipboard copy failed: ${error.describe()}")
                    }
                }
            }

            override fun onOpenUrl(url: String) {
                if (isStale()) {
                    return
                }
                openUrl(url)
            }

            override fun onCloseRequested(workspace: String) {
                if (isStale()) {
                    return
                }
                scope.launch {
                    operationMutex.withLock {
                        mutableState.update { it.copy(busy = true) }
                        try {
                            returnToOverviewAfterClose(workspace)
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
                if (!hostResumed || mutableState.value.reloading) {
                    return
                }
                val detail = error?.message ?: error?.javaClass?.simpleName ?: "no detail"
                val routeFailure = "Route ${route.path} closed: $detail"
                mutableState.update { current ->
                    val message = listOfNotNull(current.errorText, routeFailure)
                        .joinToString("; ")
                    current.copy(errorText = message)
                }
            }

            override fun onLegClosed(session: String, error: Throwable?) {
                if (isStale()) {
                    return
                }
                if (!hostResumed || mutableState.value.reloading) {
                    return
                }
                val current = mutableState.value
                val attachedOrOverview = current.page == DenPage.HOME ||
                    current.page == DenPage.ATTACHED
                if (attachedOrOverview && current.workspace == session &&
                    WorkspacePicker.isPicker(session)
                ) {
                    backToWorkspaces()
                    return
                }
                if (!attachedOrOverview) {
                    if (error != null) {
                        mutableState.update {
                            it.copy(errorText = "Leg $session closed: ${error.describe()}")
                        }
                    }
                    return
                }
                val remainingTabs = current.tabs.filter { it.session != session }
                val newSelected = if (current.selectedTab == session) {
                    remainingTabs.firstOrNull()?.session
                } else {
                    current.selectedTab
                }
                terminals.remove(session)
                mouseModes.retain(remainingTabs.map { it.session }.toSet())
                retainColorSchemeBuffers(remainingTabs.map { it.session }.toSet())
                mutableState.update {
                    it.copy(
                        tabs = remainingTabs,
                        selectedTab = newSelected,
                        outputText = newSelected?.let { sel ->
                            buffers.snapshotText(sel, PREVIEW_BYTES)
                        }.orEmpty(),
                        mouseWheel = newSelected?.let { sel ->
                            mouseModes.enabled(sel)
                        } ?: false,
                        errorText = error?.let { e ->
                            "Leg $session closed: ${e.describe()}"
                        },
                    )
                }
            }

            override fun onStateChanged(state: ControllerState) {
                if (isStale() || state.route.path != currentRoutePath) {
                    return
                }
                val selected = state.selected.identity.name
                mutableState.update { current ->
                    if (current.page != DenPage.HOME && current.page != DenPage.ATTACHED) {
                        current
                    } else {
                        current.copy(
                            workspace = state.plan.workspace,
                            connectedHost = connectedHostLabel(),
                            attachedCount = state.attachedCount,
                            tabs = state.plan.renderTabs.map {
                                TabRowState(it.identity.name, it.title)
                            },
                            selectedTab = selected,
                            outputText = buffers.snapshotText(selected, PREVIEW_BYTES),
                            mouseWheel = mouseModes.enabled(selected),
                        )
                    }
                }
                if (mutableState.value.page == DenPage.HOME ||
                    mutableState.value.page == DenPage.ATTACHED
                ) {
                    val saveFailure = saveReconnectStore(state.plan.workspace, selected)
                    if (saveFailure != null) {
                        mutableState.update {
                            it.copy(errorText = "Could not save auto reconnect: $saveFailure")
                        }
                    }
                }
            }
        }

    private fun previewText(session: String): String {
        val stripped = AnsiText.strip(buffers.snapshotText(session, PREVIEW_BYTES))
        return stripped.takeLast(PREVIEW_CHARS).lines().takeLast(PREVIEW_LINES).joinToString("\n")
    }

    private fun refreshOverviewWorkspaces() {
        val current = session ?: return
        scope.launch {
            val workspaces = try {
                current.listWorkspaces()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                return@launch
            }
            mutableState.update { state ->
                if (state.page == DenPage.HOME && session === current) {
                    state.copy(workspaces = workspaces.toRows())
                } else {
                    state
                }
            }
        }
    }

    fun switchWorkspace(workspace: String) {
        val current = session ?: return
        if (cleared || mutableState.value.busy || workspace == mutableState.value.workspace) {
            return
        }
        launchOperation {
            val page = mutableState.value.page
            if (cleared || session !== current ||
                (page != DenPage.HOME && page != DenPage.ATTACHED)
            ) {
                return@launchOperation
            }
            mutableState.update { it.copy(reloading = true) }
            var released = false
            try {
                currentRoutePath = null
                try {
                    current.releaseWorkspace()
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Throwable) {
                }
                released = true
                buffers.clear()
                clearTerminals()
                val route = current.createRoute()
                val attached = current.takeover(workspace, route)
                attachPublicationGate()
                mutableState.update { state ->
                    state.withAttached(
                        attached,
                        if (page == DenPage.HOME) DenPage.HOME else DenPage.ATTACHED,
                    ).copy(
                        errorText = null,
                        closeRequestedWorkspace = null,
                    )
                }
                val saveFailure = saveReconnectStore(
                    attached.plan.workspace,
                    attached.selected.identity.name,
                )
                if (saveFailure != null) {
                    mutableState.update {
                        it.copy(errorText = "Could not save auto reconnect: $saveFailure")
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                if (released) {
                    performDetach(null, clearReconnect = false)
                    mutableState.update {
                        it.copy(connectError = "Workspace switch failed: ${error.describe()}")
                    }
                } else {
                    mutableState.update {
                        it.copy(errorText = "Workspace switch failed: ${error.describe()}")
                    }
                }
            } finally {
                mutableState.update { it.copy(reloading = false) }
            }
        }
    }

    fun dismissError() {
        mutableState.update { it.copy(errorText = null) }
    }

    fun dismissConnectError() {
        mutableState.update { it.copy(connectError = null) }
    }

    fun dismissGlobalError() {
        mutableState.update {
            it.copy(
                errorText = null,
                connectError = null,
                listError = null,
                settingsError = null,
            )
        }
    }

    fun onThemeChange(theme: DenTheme) {
        if (cleared) {
            return
        }
        try {
            themeStore.save(theme)
            mutableState.update { it.copy(theme = theme, settingsError = null) }
        } catch (error: Exception) {
            mutableState.update {
                it.copy(settingsError = "Could not save theme: ${error.describe()}")
            }
        }
    }

    fun onTerminalThemeChange(theme: TerminalTheme) {
        if (cleared) {
            return
        }
        try {
            themeStore.saveTerminalTheme(theme)
            val resolved = mutableState.value.copy(terminalTheme = theme).resolvedTerminalTheme
            terminals.applyTheme(resolved)
            mutableState.update { it.copy(terminalTheme = theme, settingsError = null) }
            sendColorSchemeReport()
        } catch (error: Exception) {
            mutableState.update {
                it.copy(settingsError = "Could not save terminal theme: ${error.describe()}")
            }
        }
    }

    fun onTerminalThemeModeChange(mode: TerminalThemeMode) {
        if (cleared) {
            return
        }
        try {
            themeStore.saveTerminalThemeMode(mode)
            val resolved = mutableState.value.copy(terminalThemeMode = mode).resolvedTerminalTheme
            terminals.applyTheme(resolved)
            mutableState.update { it.copy(terminalThemeMode = mode, settingsError = null) }
            sendColorSchemeReport()
        } catch (error: Exception) {
            mutableState.update {
                it.copy(settingsError = "Could not save terminal theme mode: ${error.describe()}")
            }
        }
    }

    fun onSystemDarkThemeChange(systemInDarkTheme: Boolean) {
        if (cleared || mutableState.value.systemInDarkTheme == systemInDarkTheme) {
            return
        }
        val resolved = mutableState.value.copy(
            systemInDarkTheme = systemInDarkTheme,
        ).resolvedTerminalTheme
        terminals.applyTheme(resolved)
        mutableState.update { it.copy(systemInDarkTheme = systemInDarkTheme) }
        sendColorSchemeReport()
    }

    fun onFontSizeChange(size: Int) {
        if (cleared || size !in 8..24) {
            return
        }
        try {
            themeStore.saveFontSizeSp(size)
            mutableState.update { it.copy(fontSizeSp = size, settingsError = null) }
        } catch (error: Exception) {
            mutableState.update {
                it.copy(settingsError = "Could not save font size: ${error.describe()}")
            }
        }
    }

    fun onTerminalFontChange(font: TerminalFont) {
        if (cleared) {
            return
        }
        try {
            themeStore.saveTerminalFont(font)
            mutableState.update { it.copy(terminalFont = font, settingsError = null) }
        } catch (error: Exception) {
            mutableState.update {
                it.copy(settingsError = "Could not save terminal font: ${error.describe()}")
            }
        }
    }

    fun onExtraKeysEnabledChange(enabled: Boolean) {
        updateExtraKeys { it.copy(enabled = enabled) }
    }

    fun onExtraKeyVisibilityChange(key: ExtraKey, shown: Boolean) {
        updateExtraKeys { it.withVisibility(key, shown) }
    }

    fun onExtraKeyMove(key: ExtraKey, targetIndex: Int) {
        updateExtraKeys { it.move(key, targetIndex) }
    }

    private fun updateExtraKeys(update: (ExtraKeysConfig) -> ExtraKeysConfig) {
        if (cleared) {
            return
        }
        try {
            val updated = update(mutableState.value.extraKeys)
            themeStore.saveExtraKeys(updated)
            mutableState.update { it.copy(extraKeys = updated, settingsError = null) }
        } catch (error: Exception) {
            mutableState.update {
                it.copy(settingsError = "Could not save extra keys: ${error.describe()}")
            }
        }
    }

    fun openHome() {
        val current = mutableState.value
        if (cleared || current.busy || current.page == DenPage.HOME) {
            return
        }
        if (current.page == DenPage.SETTINGS) {
            launchOperation {
                val failure = reconnectFailureForPage(DenPage.HOME, mutableState.value)
                if (failure != null) {
                    mutableState.update {
                        it.copy(settingsError = "Could not update auto reconnect: $failure")
                    }
                    return@launchOperation
                }
                settingsReturnPage = null
                mutableState.update { state ->
                    if (state.page == DenPage.SETTINGS) {
                        state.copy(page = DenPage.HOME, settingsError = null)
                    } else {
                        state
                    }
                }
                refreshOverviewWorkspaces()
            }
            return
        }
        mutableState.update {
            it.copy(page = DenPage.HOME, connectError = null, settingsError = null)
        }
        refreshOverviewWorkspaces()
    }

    fun openConnect() {
        val current = mutableState.value
        if (cleared || current.busy) {
            return
        }
        val hasSession = synchronized(lifecycleLock) { session != null }
        if (hasSession) {
            if (current.page != DenPage.HOME) {
                if (current.page == DenPage.SETTINGS) {
                    settingsReturnPage = null
                }
                backToWorkspaces()
            }
            return
        }
        if (current.page == DenPage.CONNECT) {
            return
        }
        if (current.page == DenPage.SETTINGS) {
            launchOperation {
                val failure = reconnectFailureForPage(DenPage.CONNECT, mutableState.value)
                if (failure != null) {
                    mutableState.update {
                        it.copy(settingsError = "Could not update auto reconnect: $failure")
                    }
                    return@launchOperation
                }
                settingsReturnPage = null
                mutableState.update { state ->
                    if (state.page == DenPage.SETTINGS) {
                        state.copy(page = DenPage.CONNECT, connectError = null, settingsError = null)
                    } else {
                        state
                    }
                }
            }
            return
        }
        mutableState.update {
            it.copy(page = DenPage.CONNECT, connectError = null, settingsError = null)
        }
    }

    fun openSettings() {
        val current = mutableState.value
        if (cleared || current.busy || current.page == DenPage.SETTINGS) {
            return
        }
        settingsReturnPage = current.page
        launchOperation {
            val failure = setReconnectRestoreOnLaunch(false)
            mutableState.update {
                it.copy(
                    page = DenPage.SETTINGS,
                    settingsError = failure?.let { error -> "Could not update auto reconnect: $error" },
                )
            }
        }
    }

    fun openInfo() {
        val current = mutableState.value
        if (cleared || current.busy || current.page == DenPage.INFO) {
            return
        }
        infoReturnPage = current.page
        mutableState.update { it.copy(page = DenPage.INFO) }
    }

    fun closeInfo() {
        if (cleared || mutableState.value.page != DenPage.INFO) {
            return
        }
        val current = mutableState.value
        val returnPage = infoReturnPage ?: fallbackPage(current)
        infoReturnPage = null
        mutableState.update { state ->
            if (state.page == DenPage.INFO) state.copy(page = returnPage) else state
        }
    }

    fun closeSettings() {
        if (cleared || mutableState.value.page != DenPage.SETTINGS) {
            return
        }
        val returnPage = settingsReturnPage ?: fallbackPage(mutableState.value)
        launchOperation {
            val failure = reconnectFailureForPage(returnPage, mutableState.value)
            if (failure != null) {
                mutableState.update {
                    it.copy(settingsError = "Could not update auto reconnect: $failure")
                }
                return@launchOperation
            }
            settingsReturnPage = null
            mutableState.update { state ->
                if (state.page == DenPage.SETTINGS) {
                    state.copy(page = returnPage, settingsError = null)
                } else {
                    state
                }
            }
        }
    }

    private fun fallbackPage(current: DenUiState): DenPage = synchronized(lifecycleLock) {
        when {
            session == null -> DenPage.CONNECT
            currentRoutePath != null && current.workspace != null -> DenPage.ATTACHED
            else -> DenPage.HOME
        }
    }

    private fun reconnectFailureForPage(page: DenPage, current: DenUiState): String? {
        val workspace = current.workspace
        val selected = current.selectedTab
        return if ((page == DenPage.HOME || page == DenPage.ATTACHED) &&
            workspace != null && selected != null
        ) {
            saveReconnectStore(workspace, selected)
        } else {
            setReconnectRestoreOnLaunch(false)
        }
    }

    fun onHostChange(value: String) = updateForm(ConnectField.HOST) { it.copy(host = value) }

    fun onPortChange(value: String) = updateForm(ConnectField.PORT) { it.copy(port = value) }

    fun onUsernameChange(value: String) = updateForm(ConnectField.USERNAME) { it.copy(username = value) }

    fun onAuthMethodChange(value: ConnectAuthMethod) = updateForm(null) {
        it.copy(
            authMethod = value,
            errors = it.errors - ConnectField.PRIVATE_KEY - ConnectField.PASSWORD -
                ConnectField.SSH_KEY,
        )
    }

    fun onPrivateKeyChange(value: String) = updateForm(ConnectField.PRIVATE_KEY) { it.copy(privateKey = value) }

    fun onPasswordChange(value: String) = updateForm(ConnectField.PASSWORD) { it.copy(password = value) }

    fun selectSshKey(providerPackage: String? = null) {
        val agent = sshKeyAgent ?: run {
            mutableState.update {
                it.copy(connectError = "No SSH key app is available on this device")
            }
            return
        }
        val store = sshKeyStore ?: run {
            mutableState.update {
                it.copy(connectError = "SSH key store is not available")
            }
            return
        }
        if (cleared || session != null || mutableState.value.busy) {
            return
        }
        launchOperation {
            try {
                agent.bind(providerPackage)
                val (keyId, description) = agent.selectKey()
                completeSshKeySelection(agent, store, keyId, description)
            } catch (error: ProviderChoiceRequired) {
                mutableState.update { it.copy(sshKeyProviders = error.providers) }
            } catch (error: SshKeyUserInteractionRequired) {
                pendingSshKeyAuth = null
                sshKeyInteractionPurpose = SshKeyInteractionPurpose.SELECT_KEY
                mutableSshKeyInteraction.emit(error.pendingIntent)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutableState.update {
                    it.copy(connectError = "SSH key selection failed: ${error.message}")
                }
            }
        }
    }

    fun onSshProviderChosen(packageName: String) {
        mutableState.update { it.copy(sshKeyProviders = emptyList()) }
        selectSshKey(packageName)
    }

    fun cancelProviderChoice() {
        mutableState.update { it.copy(sshKeyProviders = emptyList()) }
    }

    fun onSshKeySelected(keyId: String, description: String) {
        val agent = sshKeyAgent ?: return
        val store = sshKeyStore ?: return
        if (cleared || session != null || mutableState.value.busy) {
            return
        }
        sshKeyInteractionPurpose = null
        pendingSshKeyAuth = null
        launchOperation {
            try {
                completeSshKeySelection(agent, store, keyId, description)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutableState.update {
                    it.copy(connectError = "SSH key selection failed: ${error.message}")
                }
            }
        }
    }

    private suspend fun completeSshKeySelection(
        agent: SshKeyAgent,
        store: SshKeyStore,
        keyId: String,
        description: String,
    ) {
        val sshPublicKey = agent.getSshPublicKey(keyId)
        val parsed = OpenSshPublicKey.parse(sshPublicKey)
        val provider = agent.boundProvider
        val entry = SshKeyEntry(
            keyId = keyId,
            description = description,
            publicKeyType = parsed.type,
            publicKeyBlob = parsed.encoded,
            providerPackage = provider?.packageName ?: "",
            providerLabel = provider?.label ?: "",
        )
        val host = mutableState.value.form.host.trim()
        val port = mutableState.value.form.port.trim().toIntOrNull() ?: 22
        store.save(host, port, entry)
        mutableState.update { current ->
            current.copy(
                form = current.form.copy(
                    sshKeyEntry = entry,
                    errors = current.form.errors - ConnectField.SSH_KEY,
                ),
                connectError = null,
                sshKeyProviders = emptyList(),
            )
        }
    }

    fun clearSshKey() = updateForm(ConnectField.SSH_KEY) {
        it.copy(sshKeyEntry = null)
    }

    internal fun putSshKeyEntry(entry: SshKeyEntry) {
        mutableState.update {
            it.copy(
                form = it.form.copy(
                    sshKeyEntry = entry,
                    authMethod = ConnectAuthMethod.SSH_KEY_APP,
                ),
            )
        }
    }

    fun onSshKeyActivityResult(success: Boolean, keyId: String?, description: String) {
        val purpose = sshKeyInteractionPurpose
        if (purpose == null) {
            if (success && keyId != null) {
                onSshKeySelected(keyId, description)
            }
            return
        }
        sshKeyInteractionPurpose = null
        if (!success) {
            pendingSshKeyAuth = null
            return
        }
        when (purpose) {
            SshKeyInteractionPurpose.SELECT_KEY -> {
                if (keyId != null) {
                    onSshKeySelected(keyId, description)
                } else {
                    selectSshKey()
                }
            }
            SshKeyInteractionPurpose.AUTHENTICATE -> {
                val pending = pendingSshKeyAuth
                pendingSshKeyAuth = null
                if (pending != null) {
                    launchConnect(pending.config, pending.acknowledgedKey, pending.restore)
                } else if (session != null) {
                    reconnect()
                } else {
                    connect()
                }
            }
        }
    }

    fun onSshKeyResultUnreadable(message: String) {
        sshKeyInteractionPurpose = null
        pendingSshKeyAuth = null
        mutableState.update {
            it.copy(connectError = "SSH key app result could not be read: $message")
        }
    }

    fun onLinkTapped(url: String) {
        if (cleared) {
            return
        }
        openUrl(url)
    }

    fun onLinkOpenFailed(url: String) {
        mutableState.update { it.copy(errorText = "No app on this device can open: $url") }
    }

    private fun openUrl(url: String) {
        if (!OpenUrlValidator.isValid(url)) {
            mutableState.update {
                it.copy(errorText = "Refusing to open an unsupported link")
            }
            return
        }
        mutableLinkEvents.tryEmit(url)
    }

    fun copySshKeyPublicKey() {
        val entry = mutableState.value.form.sshKeyEntry ?: return
        try {
            clipboardPort.copyText(sshPublicKeyLine(entry))
            mutableState.update { it.copy(clipboardMime = "text/plain", errorText = null) }
        } catch (error: Exception) {
            mutableState.update {
                it.copy(errorText = "Clipboard copy failed: ${error.describe()}")
            }
        }
    }

    fun copySshInstallCommand() {
        val state = mutableState.value
        val entry = state.form.sshKeyEntry ?: return
        try {
            val command = SshInstallCommand.build(
                publicKeyLine = sshPublicKeyLine(entry),
                username = state.form.username.trim(),
                host = state.form.host.trim(),
                port = state.form.port.trim(),
            )
            clipboardPort.copyText(command)
            mutableState.update {
                it.copy(
                    clipboardMime = "text/plain",
                    errorText = "Install command copied. Run it on a machine that can reach the host.",
                )
            }
        } catch (error: Exception) {
            mutableState.update {
                it.copy(errorText = "Could not build the install command: ${error.describe()}")
            }
        }
    }

    internal fun sshPublicKeyLine(entry: SshKeyEntry): String {
        val publicKey = org.connectbot.sshlib.PublicKey(entry.publicKeyType, entry.publicKeyBlob)
        val openSshFormat = OpenSshPublicKey.format(publicKey)
        val comment = entry.description.ifEmpty { entry.keyId }
        return "$openSshFormat $comment"
    }

    fun onHostKeyChange(value: String) = updateForm(ConnectField.HOST_KEY) { it.copy(hostKey = value) }

    fun onPassphraseChange(value: String) = updateForm(null) { it.copy(passphrase = value) }

    fun dispatchSpecialKey(keyCode: Int) {
        val session = mutableState.value.selectedTab ?: return
        val emulator = terminals.terminal(session) ?: return
        emulator.dispatchKey(modifiers.modifierMask(), keyCode)
        modifiers.clearTransients()
    }

    private var selectionController: SelectionController? = null

    fun onSelectionControllerAvailable(controller: SelectionController?) {
        selectionController = controller
    }

    fun selectionActive(): Boolean = selectionController?.isSelectionActive == true

    fun onExtraKeyPress(key: ExtraKey) {
        if (cleared) {
            return
        }
        val controller = selectionController
        val active = controller?.isSelectionActive == true
        when (key) {
            ExtraKey.SELECT -> {
                if (controller == null) {
                    mutableState.update { it.copy(errorText = "Terminal is not ready") }
                } else if (active) {
                    controller.clearSelection()
                } else {
                    controller.startSelection(SelectionMode.CHARACTER)
                }
            }
            ExtraKey.COPY -> {
                if (active) {
                    controller?.copySelection()
                } else {
                    mutableState.update { it.copy(errorText = "No selection active - press SEL first") }
                }
            }
            ExtraKey.PASTE -> pasteTerminalClipboard(mutableState.value.selectedTab)
            ExtraKey.ESC -> {
                if (active) {
                    controller?.clearSelection()
                } else {
                    dispatchSpecialKey(VTermKey.ESCAPE)
                }
            }
            ExtraKey.UP -> if (active) controller?.moveSelectionUp() else dispatchSpecialKey(VTermKey.UP)
            ExtraKey.DOWN -> if (active) controller?.moveSelectionDown() else dispatchSpecialKey(VTermKey.DOWN)
            ExtraKey.LEFT -> if (active) controller?.moveSelectionLeft() else dispatchSpecialKey(VTermKey.LEFT)
            ExtraKey.RIGHT -> if (active) controller?.moveSelectionRight() else dispatchSpecialKey(VTermKey.RIGHT)
            else -> {
                val keyCode = key.keyCode() ?: return
                dispatchSpecialKey(keyCode)
            }
        }
    }

    fun dispatchMouseWheel(column: Int, row: Int, up: Boolean) {
        val sessionName = mutableState.value.selectedTab ?: return
        if (!mouseModes.enabled(sessionName)) {
            return
        }
        val (current, routePath) = terminalEventTarget() ?: return
        terminalEvents.send(
            TerminalEvent.MouseWheel(current, routePath, sessionName, column, row, up),
        )
    }

    fun dispatchMouseClick(column: Int, row: Int) {
        val sessionName = mutableState.value.selectedTab ?: return
        if (!mouseModes.enabled(sessionName)) {
            return
        }
        val (current, routePath) = terminalEventTarget() ?: return
        terminalEvents.send(
            TerminalEvent.MouseClick(current, routePath, sessionName, column, row),
        )
    }

    fun selectKnownHost(entry: KnownHost) {
        if (cleared || session != null || mutableState.value.busy) {
            return
        }
        pendingHostKey = null
        val sshKeyEntry = sshKeyStore?.load(entry.host, entry.port)
        mutableState.update { current ->
            current.copy(
                form = current.form.copy(
                    host = entry.host,
                    port = entry.port.toString(),
                    username = entry.username,
                    authMethod = if (sshKeyEntry != null) {
                        ConnectAuthMethod.SSH_KEY_APP
                    } else {
                        entry.authMethod
                    },
                    hostKey = entry.hostKey,
                    privateKey = "",
                    passphrase = "",
                    password = "",
                    sshKeyEntry = sshKeyEntry,
                    errors = emptyMap(),
                ),
                connectError = null,
                hostKeyPrompt = null,
                closeRequestedWorkspace = null,
            )
        }
    }

    fun deleteKnownHost(entry: KnownHost) {
        if (cleared || session != null || mutableState.value.busy) {
            return
        }
        knownHostStore.remove(entry.host, entry.port)
        mutableState.update { it.copy(knownHosts = knownHostStore.loadAll()) }
    }

    fun terminalFor(session: String?): TerminalEmulator? {
        return session?.let(terminals::terminal)
    }

    fun previewTerminalFor(session: String?): TerminalEmulator? {
        return session?.let(terminals::previewTerminal)
    }

    fun previewTextFor(session: String?): String = session?.let(::previewText).orEmpty()

    fun pasteTerminalInput(session: String?, text: String) {
        if (session == null || text.isEmpty()) {
            return
        }
        if (!terminals.paste(session, text)) {
            mutableState.update { it.copy(errorText = "Terminal leg is not ready: $session") }
        }
    }

    fun pasteTerminalClipboard(sessionName: String?) {
        if (sessionName == null) {
            return
        }
        launchOperation {
            if (cleared || mutableState.value.page != DenPage.ATTACHED ||
                mutableState.value.selectedTab != sessionName
            ) {
                return@launchOperation
            }
            val content = try {
                clipboardPort.read()
            } catch (error: Exception) {
                mutableState.update {
                    it.copy(errorText = "Clipboard paste failed: ${error.describe()}")
                }
                return@launchOperation
            }
            when (content) {
                is ClipboardContent.Text -> pasteTerminalInput(sessionName, content.text)
                is ClipboardContent.Image -> {
                    val current = session
                    if (current == null) {
                        mutableState.update { it.copy(errorText = "Terminal leg is not ready: $sessionName") }
                    } else {
                        pasteImageFileToTerminal(sessionName, current, content)
                    }
                }
                null -> Unit
            }
        }
    }

    private suspend fun pasteImageFileToTerminal(
        sessionName: String,
        current: DenClientSession,
        content: ClipboardContent.Image,
    ) {
        try {
            val path = current.pasteImageFile(content.mime, content.data)
            pasteTerminalInput(sessionName, "@$path ")
            try {
                current.putClipboard(content.mime, content.data)
            } catch (_: Exception) {
                // Host clipboard is best effort; the file path already works everywhere.
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            mutableState.update {
                it.copy(errorText = "Clipboard paste failed: ${error.describe()}")
            }
        }
    }

    fun onInterceptCtrlV(sessionName: String?, keyDown: Boolean): Boolean {
        if (sessionName == null || !clipboardPort.hasImage()) {
            return false
        }
        if (keyDown) {
            launchOperation { pasteImageOnCtrlV(sessionName) }
        }
        return true
    }

    private suspend fun pasteImageOnCtrlV(sessionName: String) {
        if (cleared || mutableState.value.page != DenPage.ATTACHED ||
            mutableState.value.selectedTab != sessionName
        ) {
            return
        }
        val content = try {
            clipboardPort.read()
        } catch (error: Exception) {
            mutableState.update {
                it.copy(errorText = "Clipboard paste failed: ${error.describe()}")
            }
            return
        }
        if (content !is ClipboardContent.Image) {
            forwardCtrlV(sessionName)
            return
        }
        val current = session
        if (current == null) {
            mutableState.update { it.copy(errorText = "Terminal leg is not ready: $sessionName") }
            return
        }
        try {
            current.putClipboard(content.mime, content.data)
            forwardCtrlV(sessionName)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            pasteImageFileToTerminal(sessionName, current, content)
        }
    }

    private fun forwardCtrlV(sessionName: String) {
        terminals.dispatchCharacter(sessionName, MOD_CTRL, 'v'.code)
    }

    fun connect() {
        if (cleared || session != null || pendingHostKey != null) {
            return
        }
        when (val result = ConnectFormValidator.validate(mutableState.value.form.toInput())) {
            is ConnectFormResult.Invalid -> mutableState.update {
                it.copy(form = it.form.copy(errors = result.errors))
            }
            is ConnectFormResult.Valid -> launchConnect(result.config)
        }
    }

    fun restoreReconnect() {
        if (!canRestoreReconnect()) {
            return
        }
        launchOperation {
            val request = try {
                reconnectStore.load()
            } catch (error: Exception) {
                mutableState.update {
                    it.copy(connectError = "Could not load auto reconnect: ${error.describe()}")
                }
                return@launchOperation
            }
            if (request?.restoreOnLaunch == true) {
                restoreReconnectLoaded(request)
            }
        }
    }

    fun restoreReconnect(request: ReconnectRequest) {
        if (!request.restoreOnLaunch || !canRestoreReconnect()) {
            return
        }
        launchOperation {
            mutableState.update { it.copy(reloading = true) }
            try {
                val failure = setReconnectRestoreOnLaunch(false)
                if (failure != null) {
                    mutableState.update {
                        it.copy(connectError = "Could not update auto reconnect: $failure")
                    }
                    return@launchOperation
                }
                performConnect(request.config, restore = request)
            } finally {
                mutableState.update { it.copy(reloading = false) }
            }
        }
    }

    private suspend fun restoreReconnectLoaded(request: ReconnectRequest) {
        mutableState.update { it.copy(reloading = true) }
        try {
            val failure = setReconnectRestoreOnLaunch(false)
            if (failure != null) {
                mutableState.update {
                    it.copy(connectError = "Could not update auto reconnect: $failure")
                }
                return
            }
            performConnect(request.config, restore = request)
        } finally {
            mutableState.update { it.copy(reloading = false) }
        }
    }

    fun onReconnectLoadFailure() {
        if (!canRestoreReconnect()) {
            return
        }
        mutableState.update {
            it.copy(connectError = "Could not read auto reconnect; saved data was kept.")
        }
    }

    private fun canRestoreReconnect(): Boolean =
        !cleared && session == null && pendingHostKey == null && !mutableState.value.busy &&
            (mutableState.value.page == DenPage.CONNECT || mutableState.value.page == DenPage.HOME)

    fun onLocalNetworkPermissionDenied() {
        if (cleared || session != null) {
            return
        }
        pendingHostKey = null
        mutableState.update {
            it.copy(
                connectError = "Local network permission is required to connect to a LAN host. " +
                    "Allow it in Android Settings and try again.",
            )
        }
    }

    fun acknowledgeHostKey() {
        val pending = pendingHostKey ?: return
        if (cleared || session != null || mutableState.value.busy) {
            return
        }
        pendingHostKey = null
        mutableState.update { it.copy(hostKeyPrompt = null, connectError = null) }
        launchConnect(pending.config, pending.key, pending.restore)
    }

    fun cancelHostKeyAcknowledgment() {
        val pending = pendingHostKey ?: return
        pendingHostKey = null
        val clearFailure = if (pending.restore != null) clearReconnectStore() else null
        mutableState.update {
            it.copy(
                hostKeyPrompt = null,
                connectError = clearFailure?.let { failure -> "Could not clear auto reconnect: $failure" },
            )
        }
    }

    private fun launchConnect(
        config: DenSshConfig,
        acknowledgedKey: PublicKey? = null,
        restore: ReconnectRequest? = null,
    ) {
        launchOperation {
            performConnect(config, acknowledgedKey, restore)
        }
    }

    private suspend fun performConnect(
        config: DenSshConfig,
        acknowledgedKey: PublicKey? = null,
        restore: ReconnectRequest? = null,
    ) {
        if (cleared || session != null ||
            (mutableState.value.page != DenPage.CONNECT && mutableState.value.page != DenPage.HOME)
        ) {
            return
        }
        var created: DenClientSession? = null
        try {
            val keyToPersist: PublicKey?
            val resolvedConfig = if (acknowledgedKey != null) {
                keyToPersist = acknowledgedKey
                config.withHostKey(acknowledgedKey)
            } else if (config.hostKey == null && config.password != null) {
                keyToPersist = null
                val remembered = hostKeyStore.load(config.host, config.port)
                if (remembered == null) config else config.withHostKey(remembered)
            } else {
                keyToPersist = if (config.password != null) config.hostKey else null
                config
            }
            val transport = transportFactory(resolvedConfig)
            transport.setPtyDimensions(lastPtyWidthChars, lastPtyHeightRows)
            val generation = nextGeneration()
            val newSession = DenClientSession(transport, scope, createListener(generation))
            created = newSession
            if (keyToPersist != null) {
                hostKeyStore.save(config.host, config.port, keyToPersist)
            }
            val workspaces = newSession.listWorkspaces()
            val published = synchronized(lifecycleLock) {
                if (cleared) {
                    false
                } else {
                    session = newSession
                    retainedConfig = resolvedConfig
                    activeGeneration = generation
                    true
                }
            }
            if (!published) {
                return
            }
            created = null
            mutableState.update { it.copy(connectedHost = connectedHostLabel()) }
            if (restore == null) {
                val clearFailure = clearReconnectStore()
                if (clearFailure != null) {
                    performDetach(null, clearReconnect = false)
                    mutableState.update {
                        it.copy(connectError = "Could not clear previous auto reconnect: $clearFailure")
                    }
                    return
                }
            }
            rememberKnownHost(resolvedConfig)
            currentRoutePath = null
            buffers.clear()
            if (restore == null) {
                mutableState.update {
                    it.copy(
                        page = DenPage.HOME,
                        form = it.form.copy(
                            privateKey = "",
                            passphrase = "",
                            password = "",
                            errors = emptyMap(),
                        ),
                        connectError = null,
                        hostKeyPrompt = null,
                        workspaces = workspaces.toRows(),
                        listError = null,
                        closeRequestedWorkspace = null,
                    )
                }
            } else {
                try {
                    val route = newSession.createRoute()
                    var attached = if (WorkspacePicker.isPicker(restore.workspace)) {
                        newSession.openWorkspacePicker(route, restore.workspace)
                    } else {
                        newSession.takeover(restore.workspace, route)
                    }
                    if (restore.selectedTab != attached.selected.identity.name &&
                        attached.plan.renderTabs.any { it.identity.name == restore.selectedTab }
                    ) {
                        newSession.select(restore.selectedTab)
                        attached = checkNotNull(newSession.state())
                    }
                    attachPublicationGate()
                    mutableState.update { current ->
                        current.withAttached(attached, DenPage.HOME).copy(
                            form = current.form.copy(
                                privateKey = "",
                                passphrase = "",
                                password = "",
                                errors = emptyMap(),
                            ),
                            connectError = null,
                            hostKeyPrompt = null,
                            closeRequestedWorkspace = null,
                        )
                    }
                    val saveFailure = saveReconnectStore(
                        attached.plan.workspace,
                        attached.selected.identity.name,
                    )
                    if (saveFailure != null) {
                        mutableState.update {
                            it.copy(errorText = "Could not save auto reconnect: $saveFailure")
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    performDetach(null, clearReconnect = false)
                    mutableState.update {
                        it.copy(
                            connectError = "Auto reconnect failed; saved login kept: ${error.describe()}",
                        )
                    }
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: SshKeyUserInteractionRequired) {
            pendingHostKey = null
            pendingSshKeyAuth = PendingSshKeyAuth(config, acknowledgedKey, restore)
            sshKeyInteractionPurpose = SshKeyInteractionPurpose.AUTHENTICATE
            mutableSshKeyInteraction.emit(error.pendingIntent)
        } catch (error: SshHostKeyUnknownException) {
            if (acknowledgedKey == null && config.hostKey == null) {
                pendingHostKey = PendingHostKey(config, error.key, restore)
                mutableState.update {
                    it.copy(
                        hostKeyPrompt = HostKeyPromptState(
                            host = config.host,
                            port = config.port,
                            keyType = error.key.type,
                            fingerprint = KeyFingerprint.sha256(error.key.encoded),
                        ),
                        connectError = null,
                    )
                }
            } else {
                pendingHostKey = null
                mutableState.update {
                    it.copy(hostKeyPrompt = null, connectError = error.describe())
                }
            }
        } catch (error: Throwable) {
            pendingHostKey = null
            mutableState.update {
                it.copy(hostKeyPrompt = null, connectError = error.describe())
            }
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

    fun refresh() {
        val current = session ?: return
        launchOperation {
            val page = mutableState.value.page
            if (cleared || session !== current ||
                page != DenPage.HOME
            ) {
                return@launchOperation
            }
            try {
                val workspaces = current.listWorkspaces()
                mutableState.update { state ->
                    if (session === current &&
                        state.page == DenPage.HOME
                    ) {
                        state.copy(workspaces = workspaces.toRows(), listError = null)
                    } else {
                        state
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                mutableState.update { it.copy(listError = error.describe()) }
            }
        }
    }

    fun takeover(workspace: String) {
        attachFromWorkspaceList("Takeover failed") { current, route ->
            current.takeover(workspace, route)
        }
    }

    fun openWorkspacePicker() {
        attachFromWorkspaceList("Workspace picker failed") { current, route ->
            current.openWorkspacePicker(route)
        }
    }

    private fun attachFromWorkspaceList(
        failurePrefix: String,
        attach: suspend (DenClientSession, ViewerRoute) -> ControllerState,
    ) {
        val current = session ?: return
        launchOperation {
            if (cleared || session !== current ||
                mutableState.value.page != DenPage.HOME
            ) {
                return@launchOperation
            }
            if (mutableState.value.workspace != null) {
                currentRoutePath = null
                val releaseFailure = try {
                    current.releaseWorkspace()
                    null
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    error.describe()
                }
                clearTerminals()
                mutableState.update {
                    it.copy(
                        workspace = null,
                        attachedCount = 0,
                        tabs = emptyList(),
                        selectedTab = null,
                        statusText = null,
                        notifyText = null,
                        errorText = null,
                        clipboardMime = null,
                        tools = emptyList(),
                        toolsLoaded = false,
                        toolError = null,
                        closeRequestedWorkspace = null,
                        outputText = "",
                        listError = releaseFailure ?: it.listError,
                    )
                }
                if (releaseFailure != null) {
                    return@launchOperation
                }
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
                val attached = attach(current, route)
                attachPublicationGate()
                mutableState.update { it.withAttached(attached) }
                val saveFailure = saveReconnectStore(
                    attached.plan.workspace,
                    attached.selected.identity.name,
                )
                if (saveFailure != null) {
                    mutableState.update {
                        it.copy(errorText = "Could not save auto reconnect: $saveFailure")
                    }
                }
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
                val clearFailure = clearReconnectStore()
                mutableState.update {
                    it.copy(
                        page = DenPage.CONNECT,
                        workspaces = emptyList(),
                        connectedHost = null,
                        workspace = null,
                        attachedCount = 0,
                        tabs = emptyList(),
                        selectedTab = null,
                        outputText = "",
                        connectError = "$failurePrefix: ${error.describe()}" +
                            clearFailure?.let { failure -> "; could not clear auto reconnect: $failure" }.orEmpty(),
                    )
                }
                clearTerminals()
            }
        }
    }

    fun refreshTools() {
        val current = session ?: return
        if (cleared || mutableState.value.busy || mutableState.value.page != DenPage.ATTACHED) {
            return
        }
        launchOperation {
            if (cleared || session !== current || mutableState.value.page != DenPage.ATTACHED) {
                return@launchOperation
            }
            mutableState.update { it.copy(toolsLoaded = false, toolError = null) }
            try {
                val tools = current.listTools()
                if (!cleared && session === current && mutableState.value.page == DenPage.ATTACHED) {
                    mutableState.update {
                        it.copy(tools = tools, toolsLoaded = true, toolError = null)
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutableState.update {
                    it.copy(toolsLoaded = false, toolError = error.describe())
                }
            }
        }
    }

    fun openTool(tool: String) {
        val current = session ?: return
        val workspace = mutableState.value.workspace
        val fromSession = mutableState.value.selectedTab
        if (cleared || mutableState.value.busy || tool.isBlank() ||
            mutableState.value.page != DenPage.ATTACHED || workspace == null || fromSession == null
        ) {
            return
        }
        launchOperation {
            if (cleared || session !== current || mutableState.value.page != DenPage.ATTACHED) {
                return@launchOperation
            }
            try {
                val attached = current.openTool(workspace, fromSession, tool)
                if (!cleared && session === current && mutableState.value.page == DenPage.ATTACHED) {
                    mutableState.update { it.withAttached(attached).copy(toolError = null) }
                    val saveFailure = saveReconnectStore(
                        attached.plan.workspace,
                        attached.selected.identity.name,
                    )
                    if (saveFailure != null) {
                        mutableState.update {
                            it.copy(errorText = "Could not save auto reconnect: $saveFailure")
                        }
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutableState.update {
                    it.copy(errorText = "Could not open $tool: ${error.describe()}")
                }
            }
        }
    }

    fun selectTab(sessionName: String) {
        val current = session ?: return
        if (mutableState.value.selectedTab == sessionName &&
            mutableState.value.page != DenPage.HOME
        ) {
            return
        }
        launchOperation {
            val page = mutableState.value.page
            if (cleared || session !== current ||
                (page != DenPage.HOME && page != DenPage.ATTACHED)
            ) {
                return@launchOperation
            }
            try {
                if (page == DenPage.HOME && mutableState.value.selectedTab == sessionName) {
                    mutableState.update { it.copy(page = DenPage.ATTACHED) }
                    return@launchOperation
                }
                val tab = current.select(sessionName)
                mutableState.update {
                    it.copy(
                        page = DenPage.ATTACHED,
                        selectedTab = tab.identity.name,
                        outputText = buffers.snapshotText(tab.identity.name, PREVIEW_BYTES),
                        mouseWheel = mouseModes.enabled(tab.identity.name),
                    )
                }
                val workspace = mutableState.value.workspace
                if (workspace != null) {
                    val saveFailure = saveReconnectStore(workspace, tab.identity.name)
                    if (saveFailure != null) {
                        mutableState.update {
                            it.copy(errorText = "Could not save auto reconnect: $saveFailure")
                        }
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                mutableState.update { it.copy(errorText = error.describe()) }
            }
        }
    }

    fun onHostPause() {
        updateHostResume(false)
    }

    internal fun onHostResume(): Job? {
        val current = session
        val routePath = currentRoutePath
        if (current == null || routePath == null || retainedConfig == null) {
            updateHostResume(true)
            return null
        }
        mutableState.update { it.copy(reloading = true) }
        val ticket = updateHostResume(true)
        return launchOperation {
            try {
                val page = mutableState.value.page
                if (!isResumeTicketCurrent(ticket, current, routePath) ||
                    (page != DenPage.HOME && page != DenPage.ATTACHED)
                ) {
                    return@launchOperation
                }
                val active = try {
                    current.isRouteActive(routePath)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    false
                }
                if (active || !isResumeTicketCurrent(ticket, current, routePath)) {
                    return@launchOperation
                }
                reconnectCurrent(current)
            } finally {
                mutableState.update { it.copy(reloading = false) }
            }
        }
    }

    fun reconnect(): Job? {
        val current = session ?: return null
        val routePath = currentRoutePath ?: return null
        if (retainedConfig == null) {
            return null
        }
        return launchOperation {
            val page = mutableState.value.page
            if (cleared || session !== current || currentRoutePath != routePath ||
                (page != DenPage.HOME && page != DenPage.ATTACHED)
            ) {
                return@launchOperation
            }
            reconnectCurrent(current)
        }
    }

    private suspend fun reconnectCurrent(current: DenClientSession) {
        val config = retainedConfig ?: return
        val originPage = mutableState.value.page
        mutableState.update { it.copy(reloading = true) }
        var freshTransport: RouteBridgeTransport? = null
        var handedOff = false
        try {
            val transport = transportFactory(config)
            transport.setPtyDimensions(lastPtyWidthChars, lastPtyHeightRows)
            freshTransport = transport
            val attached = current.reconnect(transport)
            handedOff = true
            attachPublicationGate()
            mutableState.update {
                it.withAttached(attached, originPage).copy(
                    terminalRefreshGeneration = it.terminalRefreshGeneration + 1,
                )
            }
            val saveFailure = saveReconnectStore(
                attached.plan.workspace,
                attached.selected.identity.name,
            )
            if (saveFailure != null) {
                mutableState.update {
                    it.copy(errorText = "Could not save auto reconnect: $saveFailure")
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: SshKeyUserInteractionRequired) {
            pendingSshKeyAuth = null
            sshKeyInteractionPurpose = SshKeyInteractionPurpose.AUTHENTICATE
            mutableSshKeyInteraction.emit(error.pendingIntent)
        } catch (error: Throwable) {
            val dead = try {
                val routePath = currentRoutePath
                current.state() == null || routePath == null || !current.isRouteActive(routePath)
            } catch (stateError: CancellationException) {
                throw stateError
            } catch (stateError: Throwable) {
                true
            }
            if (dead) {
                withContext(NonCancellable) {
                    try {
                        current.detach()
                    } catch (cleanupError: Throwable) {
                        error.addSuppressed(cleanupError)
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
                val clearFailure = clearReconnectStore()
                mutableState.update {
                    it.copy(
                        page = DenPage.CONNECT,
                        workspaces = emptyList(),
                        connectedHost = null,
                        workspace = null,
                        attachedCount = 0,
                        tabs = emptyList(),
                        selectedTab = null,
                        outputText = "",
                        errorText = null,
                        connectError = "Reconnect failed and the session closed: ${error.describe()}" +
                            clearFailure?.let { failure -> "; could not clear auto reconnect: $failure" }.orEmpty(),
                    )
                }
                clearTerminals()
            } else {
                mutableState.update {
                    it.copy(errorText = "Reconnect failed: ${error.describe()}")
                }
            }
        } finally {
            mutableState.update { it.copy(reloading = false) }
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

    fun detach() = requestDetach()

    fun disconnect() = requestDetach()

    fun backToWorkspaces() {
        val current = session ?: return
        launchOperation {
            val page = mutableState.value.page
            if (cleared || session !== current ||
                (page != DenPage.HOME && page != DenPage.ATTACHED &&
                    page != DenPage.CONNECT && page != DenPage.SETTINGS)
            ) {
                return@launchOperation
            }
            val picker = WorkspacePicker.isPicker(mutableState.value.workspace.orEmpty())
            currentRoutePath = null
            var releaseFailure: String? = null
            try {
                current.releaseWorkspace()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                releaseFailure = error.describe()
            }
            try {
                val workspaces = current.listWorkspaces()
                val restoreFailure = if (picker) {
                    clearReconnectStore()?.let { failure -> "Could not clear auto reconnect: $failure" }
                } else {
                    setReconnectRestoreOnLaunch(false)
                        ?.let { failure -> "Could not update auto reconnect: $failure" }
                }
                buffers.clear()
                clearTerminals()
                mutableState.update {
                    it.copy(
                        page = DenPage.HOME,
                        workspaces = workspaces.toRows(),
                        listError = listOfNotNull(releaseFailure, restoreFailure)
                            .joinToString("; ").ifEmpty { null },
                        workspace = null,
                        attachedCount = 0,
                        tabs = emptyList(),
                        selectedTab = null,
                        statusText = null,
                        notifyText = null,
                        errorText = null,
                        clipboardMime = null,
                        tools = emptyList(),
                        toolsLoaded = false,
                        toolError = null,
                        closeRequestedWorkspace = null,
                        outputText = "",
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                performDetach(null)
                mutableState.update {
                    it.copy(connectError = "Could not return to workspaces: ${error.describe()}")
                }
            }
        }
    }

    private fun requestDetach() {
        if (session == null) {
            return
        }
        launchOperation { performDetach(null) }
    }

    private suspend fun returnToOverviewAfterClose(workspace: String) {
        val config = retainedConfig
        // The workspace is gone on the host, so its session is dead by definition:
        // tear it down silently instead of surfacing the expected detach failure.
        clearDeadSession()
        if (config == null) {
            mutableState.update {
                it.copy(
                    page = DenPage.CONNECT,
                    connectError = "Workspace $workspace was closed. Connect to list workspaces.",
                )
            }
            return
        }
        mutableState.update { it.copy(page = DenPage.CONNECT, connectError = null) }
        performConnect(config)
    }

    private suspend fun clearDeadSession() {
        val current = session
        if (current != null) {
            try {
                current.detach()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
            }
        }
        synchronized(lifecycleLock) {
            if (session === current) {
                session = null
                activeGeneration = 0L
            }
        }
        currentRoutePath = null
        buffers.clear()
        pendingHostKey = null
        pendingSshKeyAuth = null
        sshKeyInteractionPurpose = null
        clearTerminals()
        mutableState.update {
            it.copy(
                workspaces = emptyList(),
                listError = null,
                connectedHost = null,
                workspace = null,
                attachedCount = 0,
                tabs = emptyList(),
                selectedTab = null,
                statusText = null,
                notifyText = null,
                errorText = null,
                clipboardMime = null,
                tools = emptyList(),
                toolsLoaded = false,
                toolError = null,
                closeRequestedWorkspace = null,
                outputText = "",
            )
        }
    }

    private suspend fun performDetach(
        closeRequestedWorkspace: String?,
        clearReconnect: Boolean = true,
    ) {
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
        pendingHostKey = null
        pendingSshKeyAuth = null
        sshKeyInteractionPurpose = null
        val clearFailure = if (clearReconnect) {
            clearReconnectStore()?.let { failure -> "Could not clear auto reconnect: $failure" }
        } else {
            null
        }
        mutableState.update {
            it.copy(
                page = DenPage.CONNECT,
                hostKeyPrompt = null,
                workspaces = emptyList(),
                listError = null,
                connectedHost = null,
                workspace = null,
                attachedCount = 0,
                tabs = emptyList(),
                selectedTab = null,
                statusText = null,
                notifyText = null,
                errorText = null,
                clipboardMime = null,
                tools = emptyList(),
                toolsLoaded = false,
                toolError = null,
                closeRequestedWorkspace = if (failure == null) closeRequestedWorkspace else null,
                connectError = listOfNotNull(
                    failure?.let { "Detach failed: $it" },
                    clearFailure,
                ).joinToString("; ").ifEmpty { null },
                outputText = "",
            )
        }
        clearTerminals()
    }

    private fun clearTerminals() {
        mouseModes.clear()
        terminals.clear()
        mutableState.update { it.copy(mouseWheel = false) }
    }

    private fun onTerminalClipboardCopy(sessionName: String, text: String) {
        if (cleared || mutableState.value.page != DenPage.ATTACHED ||
            mutableState.value.selectedTab != sessionName
        ) {
            return
        }
        try {
            clipboardPort.copyText(text)
            mutableState.update { it.copy(clipboardMime = "text/plain", errorText = null) }
        } catch (error: Exception) {
            mutableState.update {
                it.copy(errorText = "Clipboard copy failed: ${error.describe()}")
            }
        }
    }

    private fun onTerminalKeyboardInput(sessionName: String, data: ByteArray) {
        val (current, routePath) = terminalEventTarget() ?: return
        terminalEvents.send(TerminalEvent.Input(current, routePath, sessionName, data))
    }

    private fun retainColorSchemeBuffers(sessionNames: Set<String>) {
        colorSchemeQueryBuffers.keys.retainAll(sessionNames)
    }

    private fun interceptColorSchemeQuery(sessionName: String, data: ByteArray) {
        val client = session ?: return
        val previous = colorSchemeQueryBuffers[sessionName] ?: byteArrayOf()
        val combined = previous + data
        var searchFrom = 0
        while (true) {
            val index = combined.indexOf(CSI_COLOR_SCHEME_QUERY, searchFrom)
            if (index < 0) break
            val response = if (mutableState.value.resolvedTerminalTheme.isLight) {
                CSI_COLOR_SCHEME_LIGHT
            } else {
                CSI_COLOR_SCHEME_DARK
            }
            scope.launch {
                try {
                    client.writeInput(sessionName, response)
                } catch (_: Exception) {
                }
            }
            searchFrom = index + CSI_COLOR_SCHEME_QUERY.size
        }
        val keep = CSI_COLOR_SCHEME_QUERY.size - 1
        colorSchemeQueryBuffers[sessionName] = if (combined.size > keep) {
            combined.copyOfRange(combined.size - keep, combined.size)
        } else {
            combined
        }
    }

    private fun sendColorSchemeReport() {
        val client = session ?: return
        val state = mutableState.value
        if (state.page != DenPage.ATTACHED) return
        val response = if (state.resolvedTerminalTheme.isLight) {
            CSI_COLOR_SCHEME_LIGHT
        } else {
            CSI_COLOR_SCHEME_DARK
        }
        val sessionName = state.selectedTab ?: return
        scope.launch {
            try {
                client.writeInput(sessionName, response)
            } catch (_: Exception) {
            }
        }
    }

    private fun onTerminalResize(sessionName: String, dimensions: TerminalDimensions) {
        lastPtyWidthChars = dimensions.columns
        lastPtyHeightRows = dimensions.rows
        session?.setPtyDimensions(dimensions.columns, dimensions.rows)
        val (current, routePath) = terminalEventTarget() ?: return
        terminalEvents.send(TerminalEvent.Resize(current, routePath, sessionName, dimensions))
    }

    private fun terminalEventTarget(): Pair<DenClientSession, String>? {
        if (cleared) {
            return null
        }
        val current = session ?: return null
        val routePath = currentRoutePath ?: return null
        return current to routePath
    }

    private suspend fun handleTerminalEvent(event: TerminalEvent) {
        if (cleared || session !== event.session || currentRoutePath != event.routePath) {
            return
        }
        val current = event.session
        val operation = when (event) {
            is TerminalEvent.Input -> "input"
            is TerminalEvent.MouseWheel -> "input"
            is TerminalEvent.MouseClick -> "input"
            is TerminalEvent.Resize -> "resize"
        }
        try {
            when (event) {
                is TerminalEvent.Input -> current.writeInput(event.sessionName, event.data)
                is TerminalEvent.MouseWheel -> {
                    if (mouseModes.enabled(event.sessionName)) {
                        current.writeInput(
                            event.sessionName,
                            sgrWheelReport(event.column, event.row, event.up),
                        )
                    }
                }
                is TerminalEvent.MouseClick -> {
                    if (mouseModes.enabled(event.sessionName)) {
                        current.writeInput(
                            event.sessionName,
                            sgrMouseClickReport(event.column, event.row),
                        )
                    }
                }
                is TerminalEvent.Resize -> {
                    terminals.resizePreview(event.sessionName, event.dimensions)
                    mutableState.update { state ->
                        state.copy(
                            terminalDims = state.terminalDims +
                                (event.sessionName to event.dimensions),
                        )
                    }
                    current.resize(
                        event.sessionName,
                        event.dimensions.columns,
                        event.dimensions.rows,
                        event.dimensions.widthPixels,
                        event.dimensions.heightPixels,
                    )
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val attachState = error is IllegalArgumentException || error is IllegalStateException
            if (session === current && currentRoutePath == event.routePath &&
                !mutableState.value.reloading && !attachState
            ) {
                mutableState.update {
                    it.copy(
                        errorText = "Terminal $operation failed for ${event.sessionName}: ${error.describe()}",
                    )
                }
            }
        }
    }

    private fun saveReconnectStore(workspace: String, selectedTab: String): String? {
        val config = retainedConfig ?: return "No SSH configuration is available"
        return try {
            reconnectStore.save(ReconnectRequest(workspace, selectedTab, config))
            null
        } catch (error: Exception) {
            error.describe()
        }
    }

    private fun setReconnectRestoreOnLaunch(enabled: Boolean): String? {
        return try {
            val request = reconnectStore.load() ?: return null
            if (request.restoreOnLaunch != enabled) {
                reconnectStore.save(request.copy(restoreOnLaunch = enabled))
            }
            null
        } catch (error: Exception) {
            error.describe()
        }
    }

    private fun clearReconnectStore(): String? {
        return try {
            reconnectStore.clear()
            null
        } catch (error: Exception) {
            error.describe()
        }
    }

    private fun connectedHostLabel(): String? = retainedConfig?.let { "${it.host}:${it.port}" }

    private fun rememberKnownHost(config: DenSshConfig) {
        val hostKey = config.hostKey ?: return
        try {
            knownHostStore.save(
                KnownHost(
                    host = config.host,
                    port = config.port,
                    username = config.username,
                    authMethod = when {
                        config.sshKeyEntry != null -> ConnectAuthMethod.SSH_KEY_APP
                        config.password != null -> ConnectAuthMethod.PASSWORD
                        else -> ConnectAuthMethod.PRIVATE_KEY
                    },
                    hostKey = OpenSshPublicKey.format(hostKey),
                ),
            )
            mutableState.update { it.copy(knownHosts = knownHostStore.loadAll()) }
        } catch (error: Exception) {
        }
    }

    private fun updateForm(
        field: ConnectField?,
        block: (ConnectFormState) -> ConnectFormState,
    ) {
        pendingHostKey = null
        pendingSshKeyAuth = null
        sshKeyInteractionPurpose = null
        mutableState.update { current ->
            val changed = block(current.form)
            current.copy(
                form = changed.copy(
                    errors = if (field == null) changed.errors else changed.errors - field,
                ),
                connectError = null,
                hostKeyPrompt = null,
                closeRequestedWorkspace = null,
            )
        }
    }

    private fun launchOperation(block: suspend () -> Unit): Job =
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

    private fun DenUiState.withAttached(
        attached: ControllerState,
        page: DenPage = DenPage.ATTACHED,
    ): DenUiState {
        val sessionNames = attached.legs.mapTo(HashSet()) { it.identity.name }
        mouseModes.retain(sessionNames)
        retainColorSchemeBuffers(sessionNames)
        terminals.sync(attached.legs)
        buffers.retain(sessionNames)
        val selected = attached.selected.identity.name
        currentRoutePath = attached.route.path
        return copy(
            page = page,
            workspace = attached.plan.workspace,
            connectedHost = connectedHostLabel(),
            attachedCount = attached.attachedCount,
            tabs = attached.plan.renderTabs.map { TabRowState(it.identity.name, it.title) },
            selectedTab = selected,
            terminalDims = terminalDims.filterKeys { name -> name in sessionNames },
            statusText = null,
            notifyText = null,
            errorText = null,
            clipboardMime = null,
            outputText = buffers.snapshotText(selected, PREVIEW_BYTES),
            mouseWheel = mouseModes.enabled(selected),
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
            pendingHostKey = null
            pendingSshKeyAuth = null
            sshKeyInteractionPurpose = null
            existing
        }
        currentRoutePath = null
        clearTerminals()
        terminalEvents.close()
        sshKeyAgent?.unbind()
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
