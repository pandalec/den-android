package de.pandale.den.android.client

import de.pandale.den.android.core.AttachLeg
import de.pandale.den.android.core.ClaimedByOtherException
import de.pandale.den.android.core.ClientRequest
import de.pandale.den.android.core.ClientRequestParser
import de.pandale.den.android.core.ControllerState
import de.pandale.den.android.core.DenCommand
import de.pandale.den.android.core.DenListJson
import de.pandale.den.android.core.DenToolsJson
import de.pandale.den.android.core.RenderTab
import de.pandale.den.android.core.RouteClientEndpoint
import de.pandale.den.android.core.SessionIdentity
import de.pandale.den.android.core.ShellQuote
import de.pandale.den.android.core.StdinWorkspaceTransport
import de.pandale.den.android.core.ViewerRoute
import de.pandale.den.android.core.WorkspaceAttach
import de.pandale.den.android.core.WorkspaceController
import de.pandale.den.android.core.WorkspacePicker
import de.pandale.den.android.core.WorkspaceTransport
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

interface RouteBridge : Closeable {
    val input: InputStream
    val output: OutputStream
    suspend fun awaitExit(): Int
}

interface RouteBridgeTransport : WorkspaceTransport {
    suspend fun openRouteBridge(command: String): RouteBridge
    fun setPtyDimensions(widthChars: Int, heightRows: Int) {}
}

interface DenClientSessionListener {
    fun onLegsReady(state: ControllerState) {}

    fun onLegReset(session: String) {}

    fun onLegModeHistory(session: String, data: ByteArray) {}

    fun onLegOutput(session: String, data: ByteArray) {}

    fun onStatus(session: String, status: String) {}

    fun onNotify(session: String, body: String) {}

    fun onClipboard(mime: String, data: String) {}

    fun onOpenUrl(url: String) {}

    fun onCloseRequested(workspace: String) {}

    fun onRouteClosed(route: ViewerRoute, error: Throwable?) {}

    fun onLegClosed(session: String, error: Throwable?) {}

    fun onStateChanged(state: ControllerState) {}
}

class RouteStartException(message: String, cause: Throwable? = null) : IOException(message, cause)

internal val RUNTIME_DIR_COMMAND = ShellQuote.command(
    listOf("sh", "-c", "printf '%s' \"\${XDG_RUNTIME_DIR:-/tmp/den-\$(id -u)}\""),
)

internal const val ROUTE_CLIENT_NAME = "den-android"

internal const val ERROR_UNREACHABLE_HOST = "unreachable-host"

internal const val ERROR_INVALID_ARGUMENT = "invalid-argument"

internal const val ERROR_NOT_FOUND = "not-found"

internal const val ERROR_UNSUPPORTED = "unsupported"

internal const val ERROR_CLAIMED_BY_OTHER = "claimed-by-other"

internal const val ERROR_IO = "io"

private const val NONCE_BYTES = 16

private const val NONCE_HEX_CHARS = 32

private const val ROUTE_POLL_TIMEOUT_MS = 10_000L

private const val ROUTE_POLL_INTERVAL_MS = 50L

private const val ROUTE_EXIT_TIMEOUT_MS = 5_000L

internal class ClientRequestHandler(
    private val isActive: () -> Boolean,
    private val controller: WorkspaceController,
    private val listener: DenClientSessionListener,
    private val refreshTab: (suspend (String, String) -> ControllerState)? = null,
    private val openWorkspace: (suspend (ClientRequest.OpenWorkspace) -> ControllerState)? = null,
) {
    private val closeEmitted = AtomicBoolean(false)

    suspend fun handle(request: JsonObject): JsonObject {
        if (!isActive()) {
            return errorReply(ERROR_UNREACHABLE_HOST, "session route is no longer active")
        }
        val parsed = try {
            ClientRequestParser.parse(request)
        } catch (error: SerializationException) {
            return errorReply(ERROR_INVALID_ARGUMENT, error.message ?: "invalid client request")
        }
        val state = controller.state()
            ?: return errorReply(ERROR_NOT_FOUND, "no workspace is attached")
        return when (parsed) {
            is ClientRequest.FocusTab -> handleFocusTab(state, parsed)
            is ClientRequest.Status -> handleStatus(state, parsed)
            is ClientRequest.Notify -> handleNotify(state, parsed)
            is ClientRequest.Clipboard -> handleClipboard(parsed)
            is ClientRequest.OpenUrl -> handleOpenUrl(parsed)
            is ClientRequest.Close -> handleClose(state, parsed)
            is ClientRequest.OpenWorkspace -> handleOpenWorkspace(state, parsed)
            is ClientRequest.EnsureTab -> handleEnsureTab(state, parsed)
        }
    }

    private suspend fun handleFocusTab(
        state: ControllerState,
        request: ClientRequest.FocusTab,
    ): JsonObject {
        if (state.legs.none { leg -> leg.identity.name == request.session }) {
            return errorReply(ERROR_NOT_FOUND, "focus-tab names an unattached session: ${request.session}")
        }
        return selectLeg(request.session, "focus-tab")
    }

    private fun handleStatus(state: ControllerState, request: ClientRequest.Status): JsonObject {
        if (state.legs.none { leg -> leg.identity.name == request.session }) {
            return errorReply(ERROR_NOT_FOUND, "status names an unattached session: ${request.session}")
        }
        listener.onStatus(request.session, request.status)
        return okReply("status", "session" to request.session)
    }

    private fun handleNotify(state: ControllerState, request: ClientRequest.Notify): JsonObject {
        if (state.legs.none { leg -> leg.identity.name == request.session }) {
            return errorReply(ERROR_NOT_FOUND, "notify names an unattached session: ${request.session}")
        }
        listener.onNotify(request.session, request.body)
        return okReply("notify", "session" to request.session)
    }

    private fun handleClipboard(request: ClientRequest.Clipboard): JsonObject {
        listener.onClipboard(request.mime, request.data)
        return okReply("clipboard")
    }

    private fun handleOpenUrl(request: ClientRequest.OpenUrl): JsonObject {
        listener.onOpenUrl(request.url)
        return okReply("open-url")
    }

    private fun handleClose(state: ControllerState, request: ClientRequest.Close): JsonObject {
        if (request.workspace != state.plan.workspace) {
            return errorReply(
                ERROR_NOT_FOUND,
                "close names a workspace that is not attached: ${request.workspace}",
            )
        }
        return okReply("close", "workspace" to request.workspace)
    }

    internal suspend fun shouldClose(request: JsonObject, reply: JsonObject): Boolean {
        if (!isActive()) {
            return false
        }
        if (reply["ok"] == null || reply["err"] != null) {
            return false
        }
        val parsed = try {
            ClientRequestParser.parse(request)
        } catch (error: SerializationException) {
            return false
        }
        if (parsed !is ClientRequest.Close) {
            return false
        }
        val state = controller.state() ?: return false
        return parsed.workspace == state.plan.workspace
    }

    internal suspend fun closeCompleted() {
        if (!isActive()) {
            return
        }
        val state = controller.state() ?: return
        if (closeEmitted.compareAndSet(false, true)) {
            listener.onCloseRequested(state.plan.workspace)
        }
    }

    private suspend fun handleOpenWorkspace(
        state: ControllerState,
        request: ClientRequest.OpenWorkspace,
    ): JsonObject {
        if (WorkspacePicker.isPicker(state.plan.workspace)) {
            val open = openWorkspace
            if (open == null) {
                return errorReply(ERROR_UNSUPPORTED, "workspace creation is not available")
            }
            if (request.from == null) {
                return errorReply(ERROR_UNSUPPORTED, "multiple workspace picks are not supported")
            }
            if (request.from != state.plan.workspace) {
                return errorReply(ERROR_UNSUPPORTED, "open-workspace did not come from the active picker")
            }
            return try {
                val opened = open(request)
                if (isActive()) {
                    listener.onStateChanged(opened)
                }
                okReply("open-workspace", "workspace" to request.workspace)
            } catch (error: TimeoutCancellationException) {
                errorReply(ERROR_IO, "workspace open timed out: ${error.message}")
            } catch (error: CancellationException) {
                throw error
            } catch (error: ClaimedByOtherException) {
                errorReply(ERROR_CLAIMED_BY_OTHER, error.message ?: "workspace claimed by another client")
            } catch (error: IllegalArgumentException) {
                errorReply(ERROR_INVALID_ARGUMENT, error.message ?: "invalid workspace open request")
            } catch (error: Exception) {
                errorReply(ERROR_IO, error.message ?: error.javaClass.simpleName)
            }
        }
        if (request.workspace != state.plan.workspace) {
            return errorReply(
                ERROR_NOT_FOUND,
                "open-workspace names a workspace that is not attached: ${request.workspace}",
            )
        }
        val attached = state.legs.map { leg -> leg.identity.name }
        if (!attached.containsAll(request.members)) {
            return errorReply(
                ERROR_UNSUPPORTED,
                "open-workspace refuses creation; every member must already be attached",
            )
        }
        val from = request.from
        if (from != null && attached.contains(from)) {
            try {
                controller.select(from)
            } catch (error: IllegalArgumentException) {
                return errorReply(ERROR_NOT_FOUND, "open-workspace names an unattached session: $from")
            }
            emitStateChanged()
        }
        return okReply("open-workspace", "workspace" to request.workspace)
    }

    private suspend fun handleEnsureTab(state: ControllerState, request: ClientRequest.EnsureTab): JsonObject {
        if (request.workspace != state.plan.workspace) {
            return errorReply(
                ERROR_NOT_FOUND,
                "ensure-tab names a workspace that is not attached: ${request.workspace}",
            )
        }
        val refresh = refreshTab
        if (refresh != null) {
            val refreshed = try {
                refresh(request.workspace, request.session)
            } catch (error: CancellationException) {
                throw error
            } catch (error: IllegalArgumentException) {
                return errorReply(ERROR_NOT_FOUND, error.message ?: "unknown workspace leg")
            } catch (error: ClaimedByOtherException) {
                return errorReply(ERROR_CLAIMED_BY_OTHER, error.message ?: "workspace claimed by another client")
            } catch (error: Exception) {
                return errorReply(ERROR_IO, error.message ?: error.javaClass.simpleName)
            }
            if (isActive()) {
                listener.onStateChanged(refreshed)
            }
            return okReply("ensure-tab", "session" to refreshed.selected.identity.name)
        }
        if (state.legs.none { leg -> leg.identity.name == request.session }) {
            return errorReply(
                ERROR_UNSUPPORTED,
                "ensure-tab refuses creation; session is not attached: ${request.session}",
            )
        }
        return selectLeg(request.session, "ensure-tab")
    }

    private suspend fun selectLeg(session: String, op: String): JsonObject {
        try {
            controller.select(session)
        } catch (error: IllegalArgumentException) {
            return errorReply(ERROR_NOT_FOUND, "$op names an unattached session: $session")
        }
        emitStateChanged()
        return okReply(op, "session" to session)
    }

    private suspend fun emitStateChanged() {
        if (!isActive()) {
            return
        }
        val state = controller.state() ?: return
        listener.onStateChanged(state)
    }

    private fun okReply(op: String, vararg fields: Pair<String, String>): JsonObject {
        return buildJsonObject {
            put("ok", buildJsonObject {
                put("op", op)
                for ((key, value) in fields) {
                    put(key, value)
                }
            })
        }
    }

    private fun errorReply(code: String, message: String): JsonObject {
        return buildJsonObject {
            put("err", buildJsonObject {
                put("code", code)
                put("message", message.take(256))
            })
        }
    }
}

class DenClientSession internal constructor(
    initialTransport: RouteBridgeTransport,
    private val scope: CoroutineScope,
    private val listener: DenClientSessionListener,
    private val nonceSupplier: () -> String,
    private val routePollTimeoutMs: Long,
    private val routePollIntervalMs: Long,
) {
    constructor(
        transport: RouteBridgeTransport,
        scope: CoroutineScope,
        listener: DenClientSessionListener,
    ) : this(
        transport,
        scope,
        listener,
        DefaultNonceSupplier,
        ROUTE_POLL_TIMEOUT_MS,
        ROUTE_POLL_INTERVAL_MS,
    )

    private val mutex = Mutex()
    private val controller = WorkspaceController(initialTransport)

    private var transport: RouteBridgeTransport = initialTransport
    private var generationCounter = 0L
    private var currentRoute: RunningRoute? = null

    @Volatile
    private var closed = false

    @Volatile
    private var activeGeneration = 0L

    suspend fun listWorkspaces(): List<WorkspaceAttach> = withLock {
        checkOpen()
        controller.listWorkspaces()
    }

    suspend fun listTools(): List<String> = withLock {
        checkOpen()
        val result = transport.exec(DenCommand.tools()).requireSuccess()
        DenToolsJson.parse(result.stdout)
    }

    suspend fun createRoute(): ViewerRoute = withLock {
        checkOpen()
        createRouteLocked(transport)
    }

    suspend fun takeover(workspace: String, route: ViewerRoute): ControllerState = withLock {
        checkOpen()
        check(controller.state() == null) { "a workspace is already attached" }
        val running = startRouteLocked(transport, route)
        try {
            val state = controller.takeover(workspace, route)
            activateLocked(running, state, null, null)
            state
        } catch (error: Throwable) {
            stopRouteLocked(running)
            withContext(NonCancellable) {
                try {
                    controller.detach()
                } catch (cleanupError: Throwable) {
                    if (cleanupError !== error) {
                        error.addSuppressed(cleanupError)
                    }
                }
            }
            closed = true
            activeGeneration = 0L
            closeTransportQuietly(transport)
            throw error
        }
    }

    suspend fun openWorkspacePicker(
        route: ViewerRoute,
        workspace: String? = null,
    ): ControllerState = withLock {
        checkOpen()
        check(controller.state() == null) { "a workspace is already attached" }
        val picker = workspace ?: WorkspacePicker.fromRoute(route)
        val running = startRouteLocked(transport, route)
        try {
            val state = controller.openPicker(picker, route)
            activateLocked(running, state, null, null)
            state
        } catch (error: Throwable) {
            stopRouteLocked(running)
            withContext(NonCancellable) {
                try {
                    controller.detach()
                } catch (cleanupError: Throwable) {
                    if (cleanupError !== error) {
                        error.addSuppressed(cleanupError)
                    }
                }
            }
            closed = true
            activeGeneration = 0L
            closeTransportQuietly(transport)
            throw error
        }
    }

    suspend fun select(session: String): RenderTab = withLock {
        checkOpen()
        controller.select(session)
    }

    suspend fun ensureTab(workspace: String, session: String): ControllerState = withLock {
        checkOpen()
        val running = currentRoute ?: throw IllegalStateException("no workspace attached")
        val state = controller.ensureTab(workspace, session)
        listener.onLegsReady(state)
        startDrainsLocked(running, state)
        state
    }

    suspend fun openTool(
        workspace: String,
        fromSession: String,
        tool: String,
    ): ControllerState {
        val pending = withLock {
            checkOpen()
            val state = controller.state() ?: throw IllegalStateException("no workspace attached")
            check(state.plan.workspace == workspace) { "tool workspace is not attached" }
            check(state.legs.any { it.identity.name == fromSession }) {
                "tool origin is not attached: $fromSession"
            }
            val source = transport
            val rows = DenListJson.parse(source.exec(DenCommand.list()).requireSuccess().stdout)
            val cwd = rows.firstOrNull {
                !it.remote && it.name == workspace && !it.cwd.isNullOrBlank()
            }?.cwd ?: rows.firstOrNull {
                !it.remote && it.workspace == workspace && !it.cwd.isNullOrBlank()
            }?.cwd ?: throw IllegalStateException("No local directory is known for $workspace")
            val directory = resolveLocalDirectory(source, cwd, workspace)
            val command = DenCommand.toolTab(tool, directory, workspace, fromSession)
            Triple(source, state.route.path, command)
        }
        val (source, routePath, command) = pending
        source.exec(command).requireSuccess()
        return withLock {
            checkOpen()
            check(transport === source && currentRoute?.route?.path == routePath) {
                "workspace route changed while opening $tool"
            }
            controller.state() ?: throw IllegalStateException("no workspace attached")
        }
    }

    private suspend fun resolveLocalDirectory(
        source: RouteBridgeTransport,
        cwd: String,
        workspace: String,
    ): String {
        if (cwd.startsWith('/')) {
            return cwd
        }
        if (cwd.startsWith("file:///")) {
            return cwd.substring("file://".length)
        }
        if (!cwd.startsWith("file://")) {
            throw IllegalStateException("No local directory is known for $workspace")
        }
        val hostname = source.exec(DenCommand.hostname()).requireSuccess().stdout.trim()
        require(hostname.isNotBlank() && hostname.none { it.isISOControl() }) {
            "remote hostname is invalid"
        }
        return DenListJson.localDirectory(cwd, hostname)
            ?: throw IllegalStateException("No local directory is known for $workspace")
    }

    private suspend fun openWorkspaceFromPicker(
        request: ClientRequest.OpenWorkspace,
    ): ControllerState = withLock {
        checkOpen()
        val running = currentRoute ?: throw IllegalStateException("no workspace attached")
        val previous = controller.state() ?: throw IllegalStateException("no workspace attached")
        val previousIdentities = previous.legs.map { it.identity }
        retireLegsLocked(running, previousIdentities)
        try {
            val state = controller.openWorkspaceFromPicker(
                request.workspace,
                request.members,
                request.from,
            )
            listener.onLegsReady(state)
            startDrainsLocked(running, state)
            state
        } catch (error: Throwable) {
            val current = withContext(NonCancellable) { controller.state() }
            if (current?.plan?.workspace == previous.plan.workspace) {
                unretireLegsLocked(running, previousIdentities)
            }
            throw error
        }
    }

    suspend fun writeInput(data: ByteArray) = withLock {
        checkOpen()
        selectedLegLocked().writeInput(data)
    }

    suspend fun writeInput(session: String, data: ByteArray) = withLock {
        checkOpen()
        val state = controller.state() ?: throw IllegalStateException("no workspace attached")
        val leg = state.legs.singleOrNull { leg -> leg.identity.name == session }
            ?: throw IllegalArgumentException("input names an unattached session: $session")
        leg.writeInput(data)
    }

    suspend fun putClipboard(mime: String, data: String) {
        withLock {
            checkOpen()
            check(controller.state() != null) { "no workspace attached" }
            require(ClientRequestParser.decodeImageData(data).isNotEmpty())
            val source = transport as? StdinWorkspaceTransport
                ?: throw IllegalStateException("SSH transport does not support clipboard input")
            source.exec(DenCommand.clipboard(mime), data.encodeToByteArray()).requireSuccess()
        }
    }

    suspend fun pasteImageFile(mime: String, data: String): String {
        return withLock {
            checkOpen()
            check(controller.state() != null) { "no workspace attached" }
            val bytes = ClientRequestParser.decodeImageData(data)
            val source = transport as? StdinWorkspaceTransport
                ?: throw IllegalStateException("SSH transport does not support file input")
            val extension = when (mime.substringAfter('/', "")) {
                "png" -> "png"
                "jpeg" -> "jpg"
                "gif" -> "gif"
                "webp" -> "webp"
                else -> "img"
            }
            val path = "/tmp/den-paste-${java.util.UUID.randomUUID()}.$extension"
            source.exec(DenCommand.pasteImageFile(path), bytes).requireSuccess()
            path
        }
    }

    fun setPtyDimensions(widthChars: Int, heightRows: Int) {
        transport.setPtyDimensions(widthChars, heightRows)
    }

    suspend fun resize(
        widthChars: Int,
        heightRows: Int,
        widthPixels: Int,
        heightPixels: Int,
    ): Boolean = withLock {
        checkOpen()
        selectedLegLocked().resize(widthChars, heightRows, widthPixels, heightPixels)
    }

    suspend fun resize(
        session: String,
        widthChars: Int,
        heightRows: Int,
        widthPixels: Int,
        heightPixels: Int,
    ): Boolean = withLock {
        checkOpen()
        val state = controller.state() ?: throw IllegalStateException("no workspace attached")
        val leg = state.legs.singleOrNull { leg -> leg.identity.name == session }
            ?: throw IllegalArgumentException("resize names an unattached session: $session")
        leg.resize(widthChars, heightRows, widthPixels, heightPixels)
    }

    suspend fun reconnect(newTransport: RouteBridgeTransport): ControllerState = withLock {
        checkOpen()
        val previous = controller.state() ?: throw IllegalStateException("no workspace attached")
        check(newTransport !== transport) { "reconnect requires a distinct new transport" }
        val route = try {
            val created = createRouteLocked(newTransport)
            check(created.path != previous.route.path) { "reconnect requires a fresh route" }
            created
        } catch (error: Throwable) {
            closeTransportQuietly(newTransport)
            throw error
        }
        val running = try {
            startRouteLocked(newTransport, route)
        } catch (error: Throwable) {
            closeTransportQuietly(newTransport)
            throw error
        }
        val oldRoute = currentRoute
        if (oldRoute != null) {
            retireRouteLocked(oldRoute)
        }
        try {
            val state = controller.reconnect(previous.plan.workspace, route, newTransport)
            activateLocked(running, state, newTransport, oldRoute)
            state
        } catch (error: Throwable) {
            stopRouteLocked(running)
            val state = controller.state()
            if (state == null || state.route.path == route.path) {
                withContext(NonCancellable) {
                    try {
                        controller.detach()
                    } catch (cleanupError: Throwable) {
                        if (cleanupError !== error) {
                            error.addSuppressed(cleanupError)
                        }
                    }
                }
                currentRoute = null
                closed = true
                activeGeneration = 0L
                if (oldRoute != null) {
                    stopRouteLocked(oldRoute)
                }
                closeTransportQuietly(transport)
                closeTransportQuietly(newTransport)
            } else if (oldRoute != null) {
                restoreRouteLocked(oldRoute)
            }
            throw error
        }
    }

    suspend fun state(): ControllerState? = withLock {
        if (closed) {
            null
        } else {
            controller.state()
        }
    }

    suspend fun isRouteActive(routePath: String): Boolean = withLock {
        val running = currentRoute ?: return@withLock false
        if (closed || running.route.path != routePath ||
            !running.requestsActive.get() || !running.job.isActive
        ) {
            return@withLock false
        }
        synchronized(running.monitor) {
            !running.completed && !running.stopRequested
        }
    }

    suspend fun detach() = withLock {
        if (closed) {
            return@withLock
        }
        closed = true
        activeGeneration = 0L
        val running = currentRoute
        currentRoute = null
        try {
            controller.detach()
        } finally {
            if (running != null) {
                stopRouteLocked(running)
            }
            closeTransportQuietly(transport)
        }
    }

    suspend fun releaseWorkspace() = withLock {
        checkOpen()
        val running = currentRoute ?: return@withLock
        currentRoute = null
        activeGeneration = 0L
        stopRouteLocked(running)
        controller.releaseWorkspace()
    }

    suspend fun close() = detach()

    private fun checkOpen() {
        check(!closed) { "session is closed" }
    }

    private fun isCurrent(generation: Long): Boolean {
        return !closed && activeGeneration == generation
    }

    private suspend fun createRouteLocked(source: RouteBridgeTransport): ViewerRoute {
        val directory = source.exec(RUNTIME_DIR_COMMAND).requireSuccess().stdout
        require(directory.startsWith('/')) { "remote runtime directory is not absolute: $directory" }
        require(directory != "/") { "refusing to use / directly as the socket parent" }
        require(!directory.endsWith('/')) { "remote runtime directory has a trailing slash: $directory" }
        require(directory.none { char -> char.isISOControl() }) {
            "remote runtime directory contains a control character"
        }
        require(directory != "/tmp") { "refusing to use /tmp directly as the socket parent" }
        val nonce = nonceSupplier()
        require(
            nonce.length == NONCE_HEX_CHARS &&
                nonce.all { char -> char in '0'..'9' || char in 'a'..'f' },
        ) { "route nonce is not 32 lowercase hex characters" }
        return ViewerRoute("$directory/den-client-$nonce.sock", ROUTE_CLIENT_NAME)
    }

    private suspend fun startRouteLocked(
        source: RouteBridgeTransport,
        route: ViewerRoute,
    ): RunningRoute {
        val generation = ++generationCounter
        val bridge = source.openRouteBridge(DenCommand.routeBridge(route))
        val requestsActive = AtomicBoolean(true)
        val handler = ClientRequestHandler(
            isActive = { !closed && requestsActive.get() },
            controller = controller,
            listener = listener,
            refreshTab = { workspace, session -> ensureTab(workspace, session) },
            openWorkspace = { request -> openWorkspaceFromPicker(request) },
        )
        val endpoint = RouteClientEndpoint(
            { request -> handler.handle(request) },
            { request, reply -> handler.shouldClose(request, reply) },
            { handler.closeCompleted() },
        )
        val job = SupervisorJob(scope.coroutineContext[Job])
        val jobScope = CoroutineScope(scope.coroutineContext + job)
        val running = RunningRoute(generation, route, source, bridge, endpoint, job, jobScope, requestsActive)
        jobScope.launch {
            var failure: Throwable? = null
            var cancelled = false
            var cleanReturn = false
            try {
                endpoint.run(bridge.input, bridge.output)
                cleanReturn = true
            } catch (error: CancellationException) {
                cancelled = true
                throw error
            } catch (error: Throwable) {
                failure = error
            } finally {
                if (cleanReturn && !cancelled && !closed && !isStopRequested(running)) {
                    failure = awaitRouteExitFailure(bridge)
                }
                val notify = synchronized(running.monitor) {
                    running.completed = true
                    running.failure = failure
                    if (!cancelled && !running.stopRequested && !running.notified && !closed) {
                        running.notified = true
                        true
                    } else {
                        false
                    }
                }
                if (notify) {
                    listener.onRouteClosed(running.route, failure)
                }
            }
        }
        try {
            pollSocketLocked(source, route)
        } catch (error: Throwable) {
            stopRouteLocked(running)
            throw error
        }
        return running
    }

    private suspend fun pollSocketLocked(source: RouteBridgeTransport, route: ViewerRoute) {
        val command = ShellQuote.command(listOf("test", "-S", route.path))
        val started = System.nanoTime()
        val timeoutNanos = routePollTimeoutMs * 1_000_000L
        while (true) {
            val result = source.exec(command)
            if (result.exitCode == 0) {
                return
            }
            if (System.nanoTime() - started >= timeoutNanos) {
                throw RouteStartException("route socket did not appear before the timeout: ${route.path}")
            }
            delay(routePollIntervalMs)
        }
    }

    private fun activateLocked(
        running: RunningRoute,
        state: ControllerState,
        newTransport: RouteBridgeTransport?,
        previousRoute: RunningRoute?,
    ) {
        var completed = false
        var failure: Throwable? = null
        var notify = false
        synchronized(running.monitor) {
            if (running.completed) {
                completed = true
                failure = running.failure
                if (!running.stopRequested && !running.notified) {
                    running.notified = true
                    notify = true
                }
            } else {
                if (newTransport != null) {
                    transport = newTransport
                }
                currentRoute = running
                activeGeneration = running.generation
            }
        }
        if (completed) {
            if (notify) {
                listener.onRouteClosed(running.route, failure)
            }
            throw RouteStartException("route closed before activation: ${running.route.path}", failure)
        }
        if (previousRoute != null && previousRoute !== running) {
            stopRouteLocked(previousRoute)
        }
        listener.onLegsReady(state)
        startDrainsLocked(running, state)
    }

    private fun isStopRequested(running: RunningRoute): Boolean {
        return synchronized(running.monitor) { running.stopRequested }
    }

    private suspend fun awaitRouteExitFailure(bridge: RouteBridge): Throwable? {
        val status = try {
            withContext(NonCancellable) {
                withTimeout(ROUTE_EXIT_TIMEOUT_MS) { bridge.awaitExit() }
            }
        } catch (error: Throwable) {
            return error
        }
        return if (status == 0) null else IOException("route bridge exited with status $status")
    }

    private fun retireRouteLocked(running: RunningRoute) {
        synchronized(running.monitor) {
            running.stopRequested = true
        }
    }

    private fun restoreRouteLocked(running: RunningRoute) {
        var notify = false
        var failure: Throwable? = null
        synchronized(running.monitor) {
            running.stopRequested = false
            if (running.completed && !running.notified && !closed) {
                running.notified = true
                notify = true
                failure = running.failure
            }
        }
        if (notify) {
            listener.onRouteClosed(running.route, failure)
        }
    }

    private fun startDrainsLocked(running: RunningRoute, state: ControllerState) {
        for (leg in state.legs) {
            if (claimDrain(running, leg.identity)) {
                listener.onLegReset(leg.identity.name)
                if (leg.modeHistory.isNotEmpty()) {
                    listener.onLegModeHistory(leg.identity.name, leg.modeHistory)
                }
                running.jobScope.launch {
                    drainLeg(running, leg)
                }
            }
        }
    }

    private fun claimDrain(running: RunningRoute, identity: SessionIdentity): Boolean =
        synchronized(running.monitor) {
            identity !in running.retiredLegs && running.drainedLegs.add(identity)
        }

    private fun retireLegsLocked(running: RunningRoute, identities: List<SessionIdentity>) {
        synchronized(running.monitor) {
            running.retiredLegs.addAll(identities)
        }
    }

    private fun unretireLegsLocked(running: RunningRoute, identities: List<SessionIdentity>) {
        synchronized(running.monitor) {
            running.retiredLegs.removeAll(identities.toSet())
        }
    }

    private fun isRetiredLeg(running: RunningRoute, identity: SessionIdentity): Boolean =
        synchronized(running.monitor) {
            identity in running.retiredLegs
        }

    private suspend fun drainLeg(running: RunningRoute, leg: AttachLeg) {
        var failure: Throwable? = null
        try {
            for (chunk in leg.output) {
                if (isCurrent(running.generation) && !isRetiredLeg(running, leg.identity)) {
                    listener.onLegOutput(leg.identity.name, chunk)
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            failure = error
        }
        if (isCurrent(running.generation) && !isRetiredLeg(running, leg.identity) &&
            !isStopRequested(running)
        ) {
            listener.onLegClosed(leg.identity.name, failure)
        }
        if (isCurrent(running.generation) && isRetiredLeg(running, leg.identity)) {
            cleanupRetiredLeg(running, leg)
        }
    }

    private suspend fun cleanupRetiredLeg(running: RunningRoute, leg: AttachLeg) {
        try {
            leg.close()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
        }
        try {
            running.transport.exec(DenCommand.detachViewer(leg.identity.name, running.route)).requireSuccess()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
        }
    }

    private fun stopRouteLocked(running: RunningRoute) {
        synchronized(running.monitor) {
            running.stopRequested = true
        }
        running.requestsActive.set(false)
        running.job.cancel()
        try {
            running.endpoint.close()
        } catch (_: Throwable) {
        }
        try {
            running.bridge.close()
        } catch (_: Throwable) {
        }
    }

    private suspend fun selectedLegLocked(): AttachLeg {
        val state = controller.state() ?: throw IllegalStateException("no workspace attached")
        val selected = state.selected.identity
        return state.legs.singleOrNull { leg -> leg.identity == selected }
            ?: throw IllegalStateException("selected leg is not attached")
    }

    private suspend fun <T> withLock(block: suspend () -> T): T {
        mutex.lock()
        try {
            return block()
        } finally {
            mutex.unlock()
        }
    }

    private class RunningRoute(
        val generation: Long,
        val route: ViewerRoute,
        val transport: RouteBridgeTransport,
        val bridge: RouteBridge,
        val endpoint: RouteClientEndpoint,
        val job: Job,
        val jobScope: CoroutineScope,
        val requestsActive: AtomicBoolean,
    ) {
        val monitor = Any()
        var completed = false
        var failure: Throwable? = null
        var stopRequested = false
        var notified = false
        val drainedLegs = mutableSetOf<SessionIdentity>()
        val retiredLegs = mutableSetOf<SessionIdentity>()
    }
}

private object DefaultNonceSupplier : () -> String {
    private val random = SecureRandom()

    override fun invoke(): String {
        val bytes = ByteArray(NONCE_BYTES)
        random.nextBytes(bytes)
        return bytes.joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }
}

private suspend fun closeTransportQuietly(transport: WorkspaceTransport) {
    try {
        transport.close()
    } catch (_: Throwable) {
    }
}
