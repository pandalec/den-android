package de.pandale.den.android.client

import de.pandale.den.android.core.AttachLeg
import de.pandale.den.android.core.ClaimedByOtherException
import de.pandale.den.android.core.CommandResult
import de.pandale.den.android.core.ControllerState
import de.pandale.den.android.core.DenCommand
import de.pandale.den.android.core.Frame
import de.pandale.den.android.core.FrameType
import de.pandale.den.android.core.RouteBridgeCodec
import de.pandale.den.android.core.SessionIdentity
import de.pandale.den.android.core.ShellQuote
import de.pandale.den.android.core.StdinWorkspaceTransport
import de.pandale.den.android.core.ViewerRoute
import de.pandale.den.android.core.WorkspaceController
import de.pandale.den.android.core.WorkspacePicker
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

private const val WORKSPACE = "workspace-one"
private val ROOT = SessionIdentity(WORKSPACE, 40, 1000)
private val ALPHA = SessionIdentity("workspace-one:alpha", 41, 1200)
private val EDITOR = SessionIdentity("workspace-one:editor", 42, 1234)
private val LATE = SessionIdentity("workspace-one:late", 44, 1400)
private val TAB_TWO = SessionIdentity("workspace-two:editor", 43, 1300)
private const val RUNTIME_DIR = "/run/user/1000/den"
private const val NONCE_ONE = "0123456789abcdef0123456789abcdef"
private const val NONCE_TWO = "fedcba9876543210fedcba9876543210"
private val ROUTE_ONE = ViewerRoute("$RUNTIME_DIR/den-client-$NONCE_ONE.sock", ROUTE_CLIENT_NAME)
private val ROUTE_TWO = ViewerRoute("$RUNTIME_DIR/den-client-$NONCE_TWO.sock", ROUTE_CLIENT_NAME)
private const val PING =
    """{"protocol_version":2,"protocol_min":2,"version":"0.10.9","backend":"niri","compositor":true,"capabilities":48}"""
private const val PING_WITHOUT_READY =
    """{"protocol_version":2,"protocol_min":2,"version":"0.10.9","backend":"niri","compositor":true,"capabilities":16}"""
private val ROWS =
    """
    [
      {"name":"workspace-one","kind":"workspace","display":"one","workspace":null,"created":40,"pid":1000,"cwd":"file://den-d/work/one"},
      {"name":"workspace-one:editor","kind":"tab","display":"editor","workspace":"workspace-one","created":42,"pid":1234},
      {"name":"workspace-one:alpha","kind":"tab","display":"alpha","workspace":"workspace-one","created":41,"pid":1200},
      {"name":"workspace-two:editor","kind":"tab","display":"editor","workspace":"workspace-two","created":43,"pid":1300}
    ]
    """.trimIndent()
private val ZMX = listOf(ROOT.name, EDITOR.name, ALPHA.name, TAB_TWO.name)
    .joinToString("\n", postfix = "\n")
private const val TEST_SOCKET_PREFIX = "'test' '-S' '"
private const val PIPE_BYTES = 65_536
private const val LF_BYTE: Byte = 10

private fun toolPolicyRows(host: String?, remote: Boolean?, viewedFrom: String? = null): String {
    val fields = buildString {
        if (host != null) append(",\"host\":\"").append(host).append('"')
        if (remote != null) append(",\"remote\":").append(remote)
        if (viewedFrom != null) append(",\"viewed_from\":\"").append(viewedFrom).append('"')
    }
    return ROWS.lines().joinToString("\n") { line ->
        if (line.contains("\"name\":\"")) line.replace("}", "$fields}") else line
    }
}

private class FakeLeg(
    override val identity: SessionIdentity,
    private val events: MutableList<String>,
    override val modeHistory: ByteArray = byteArrayOf(),
) : AttachLeg {
    val channel = Channel<ByteArray>(Channel.UNLIMITED)
    override val output: ReceiveChannel<ByteArray> = channel
    val inputs = mutableListOf<ByteArray>()
    val resizes = mutableListOf<List<Int>>()
    var closed = false

    override suspend fun writeInput(data: ByteArray) {
        inputs += data
    }

    override suspend fun resize(
        widthChars: Int,
        heightRows: Int,
        widthPixels: Int,
        heightPixels: Int,
    ): Boolean {
        resizes += listOf(widthChars, heightRows, widthPixels, heightPixels)
        return true
    }

    override suspend fun close() {
        closed = true
        events += "close:${identity.name}"
        channel.close()
    }
}

private class FakeRouteBridge : RouteBridge {
    private val endpointInput = PipedInputStream(PIPE_BYTES)
    private val hostOutput = PipedOutputStream(endpointInput)
    private val hostInput = PipedInputStream(PIPE_BYTES)
    private val endpointOutput = PipedOutputStream(hostInput)

    override val input: InputStream = endpointInput
    override val output: OutputStream = endpointOutput
    val hostWrites: OutputStream = hostOutput
    val hostReads: InputStream = hostInput

    var closed = false
    var exitCode = 0
    var exitFailure: Throwable? = null
    var awaitExitCalls = 0

    suspend fun failHostInput() {
        io {
            hostWrites.write(byteArrayOf(99, 0, 0, 0, 1, 0, 0, 0, 0))
            hostWrites.flush()
        }
    }

    fun closeHostOutput() {
        closeQuietly(hostOutput)
    }

    suspend fun awaitEndpointOutputEof() {
        withTimeout(5_000) {
            while (true) {
                if (io { hostReads.read() } < 0) {
                    return@withTimeout
                }
            }
        }
    }

    override suspend fun awaitExit(): Int {
        awaitExitCalls += 1
        val failure = exitFailure
        if (failure != null) {
            throw failure
        }
        return exitCode
    }

    override fun close() {
        if (closed) {
            return
        }
        closed = true
        closeQuietly(hostOutput)
        closeQuietly(hostInput)
        closeQuietly(endpointInput)
        closeQuietly(endpointOutput)
    }
}

private class FakeTransport(
    var pingText: String = PING,
    var rowsText: String = ROWS,
    var zmxText: String = ZMX,
    private val runtimeDir: String = RUNTIME_DIR,
) : RouteBridgeTransport, StdinWorkspaceTransport {
    val events = mutableListOf<String>()
    val execCommands = mutableListOf<String>()
    val stdinCommands = mutableListOf<String>()
    val stdinPayloads = mutableListOf<ByteArray>()
    val attachCommands = mutableListOf<String>()
    val sessionAttachCommands = mutableListOf<String>()
    val attachIdentities = mutableListOf<SessionIdentity>()
    val legs = mutableListOf<FakeLeg>()
    val bridges = mutableListOf<FakeRouteBridge>()
    var socketExists = true
    var failExec: String? = null
    var failAttach: String? = null
    var claimedByOtherAttach: String? = null
    var bridgeFailure: Throwable? = null
    var closeCount = 0
    var closed = false
    var claimStarted: CompletableDeferred<Unit>? = null
    var claimGate: CompletableDeferred<Unit>? = null
    var pingStarted: CompletableDeferred<Unit>? = null
    var pingGate: CompletableDeferred<Unit>? = null
    var attachStarted: CompletableDeferred<Unit>? = null
    var attachGate: CompletableDeferred<Unit>? = null
    var eagerOutputFor: String? = null
    var eagerOutput: ByteArray? = null
    var modeHistory: ByteArray = byteArrayOf()
    var toolsText: String = "[\"lazygit\",\"yazi\"]"
    var execHook: (suspend (String) -> Unit)? = null

    override suspend fun exec(command: String): CommandResult {
        events += "exec:$command"
        execCommands += command
        execHook?.invoke(command)
        if (command == failExec) {
            throw IOException("exec failure")
        }
        if (command.startsWith(TEST_SOCKET_PREFIX)) {
            val exitCode = if (socketExists) 0 else 1
            return CommandResult(command, exitCode, "", "")
        }
        if (command == DenCommand.claim(WORKSPACE)) {
            claimStarted?.complete(Unit)
            claimGate?.await()
        }
        if (command == DenCommand.ping()) {
            pingStarted?.complete(Unit)
            pingGate?.await()
        }
        val stdout = when (command) {
            DenCommand.ping() -> pingText
            DenCommand.list() -> rowsText
            DenCommand.tools() -> toolsText
            DenCommand.hostname() -> "den-d"
            DenCommand.zmxList() -> zmxText
            RUNTIME_DIR_COMMAND -> runtimeDir
            else -> ""
        }
        return CommandResult(command, 0, stdout, "")
    }

    override suspend fun exec(command: String, stdin: ByteArray): CommandResult {
        stdinCommands += command
        stdinPayloads += stdin.copyOf()
        return exec(command)
    }

    override suspend fun attach(command: String, identity: SessionIdentity): AttachLeg {
        events += "attach:${identity.name}"
        attachCommands += command
        attachIdentities += identity
        if (identity.name == failAttach) {
            throw IOException("attach failure")
        }
        if (identity.name == claimedByOtherAttach) {
            throw ClaimedByOtherException("claimed by other client")
        }
        attachStarted?.complete(Unit)
        attachGate?.await()
        val leg = FakeLeg(identity, events, modeHistory).also { created -> legs += created }
        if (identity.name == eagerOutputFor) {
            val eager = eagerOutput
            if (eager != null) {
                leg.channel.trySend(eager)
            }
        }
        return leg
    }

    override suspend fun attachSession(command: String, identity: SessionIdentity): AttachLeg {
        sessionAttachCommands += command
        if (WorkspacePicker.isPicker(identity.name) && !rowsText.contains(identity.name)) {
            val row = """{"name":"${identity.name}","kind":"ssh","display":"picker","workspace":null,"created":1,"pid":1}"""
            rowsText = if (rowsText.trim() == "[]") {
                "[$row]"
            } else {
                rowsText.trimEnd().dropLast(1) + ",\n  $row\n]"
            }
            zmxText += identity.name + "\n"
        }
        return attach(command, identity)
    }

    override suspend fun openRouteBridge(command: String): RouteBridge {
        events += "bridge:$command"
        val failure = bridgeFailure
        if (failure != null) {
            throw failure
        }
        return FakeRouteBridge().also { bridge -> bridges += bridge }
    }

    override suspend fun close() {
        if (closed) {
            return
        }
        closed = true
        closeCount += 1
        events += "transport-close"
    }
}

private class RecordingListener : DenClientSessionListener {
    val outputs = Channel<Pair<String, ByteArray>>(Channel.UNLIMITED)
    val statuses = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
    val notifications = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
    val clipboards = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
    val openedUrls = Collections.synchronizedList(mutableListOf<String>())
    val closeRequests = Collections.synchronizedList(mutableListOf<String>())
    val routeClosed = Collections.synchronizedList(mutableListOf<Pair<ViewerRoute, Throwable?>>())
    val routeClosedEvents = Channel<Pair<ViewerRoute, Throwable?>>(Channel.UNLIMITED)
    val closeRequestEvents = Channel<String>(Channel.UNLIMITED)
    val legClosed = Collections.synchronizedList(mutableListOf<Pair<String, Throwable?>>())
    val legClosedEvents = Channel<Pair<String, Throwable?>>(Channel.UNLIMITED)
    val stateChanged = Collections.synchronizedList(mutableListOf<ControllerState>())
    val stateChangedEvents = Channel<ControllerState>(Channel.UNLIMITED)
    val legsReady = Collections.synchronizedList(mutableListOf<ControllerState>())
    val terminalEvents = Collections.synchronizedList(mutableListOf<String>())
    val modeHistories = Collections.synchronizedList(mutableListOf<Pair<String, ByteArray>>())

    override fun onLegsReady(state: ControllerState) {
        legsReady += state
        terminalEvents += "ready"
    }

    override fun onLegReset(session: String) {
        terminalEvents += "reset:$session"
    }

    override fun onLegModeHistory(session: String, data: ByteArray) {
        terminalEvents += "history:$session"
        modeHistories += session to data
    }

    override fun onLegOutput(session: String, data: ByteArray) {
        terminalEvents += "output:$session"
        outputs.trySend(session to data)
    }

    override fun onStatus(session: String, status: String) {
        statuses += session to status
    }

    override fun onNotify(session: String, body: String) {
        notifications += session to body
    }

    override fun onClipboard(mime: String, data: String) {
        clipboards += mime to data
    }

    override fun onOpenUrl(url: String) {
        openedUrls += url
    }

    override fun onCloseRequested(workspace: String) {
        closeRequests += workspace
        closeRequestEvents.trySend(workspace)
    }

    override fun onRouteClosed(route: ViewerRoute, error: Throwable?) {
        routeClosed += route to error
        routeClosedEvents.trySend(route to error)
    }

    override fun onLegClosed(session: String, error: Throwable?) {
        legClosed += session to error
        legClosedEvents.trySend(session to error)
    }

    override fun onStateChanged(state: ControllerState) {
        stateChanged += state
        stateChangedEvents.trySend(state)
    }
}

private fun nonceSequence(vararg nonces: String): () -> String {
    val iterator = nonces.iterator()
    return { iterator.next() }
}

private fun addLateTab(transport: FakeTransport) {
    val row = """{"name":"workspace-one:late","kind":"tab","display":"late","workspace":"workspace-one","created":44,"pid":1400}"""
    transport.rowsText = ROWS.trimEnd().dropLast(1) + ",\n  $row\n]"
    transport.zmxText = ZMX + LATE.name + "\n"
}

private fun CoroutineScope.newSession(
    transport: FakeTransport,
    listener: RecordingListener,
    nonceSupplier: () -> String,
    pollTimeoutMs: Long = 10_000L,
): DenClientSession {
    return DenClientSession(transport, this, listener, nonceSupplier, pollTimeoutMs, 0L)
}

private fun runSessionTest(block: suspend CoroutineScope.() -> Unit) = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    try {
        block(scope)
    } finally {
        scope.cancel()
    }
}

private suspend fun attachedController(transport: FakeTransport): WorkspaceController {
    val controller = WorkspaceController(transport)
    controller.takeover(WORKSPACE, ROUTE_ONE)
    return controller
}

private suspend fun expectThrows(block: suspend () -> Unit): Throwable {
    try {
        block()
    } catch (error: Throwable) {
        return error
    }
    throw AssertionError("expected a failure but the operation succeeded")
}

private suspend fun expectIllegalArgument(block: suspend () -> Unit): IllegalArgumentException {
    val error = expectThrows(block)
    if (error is IllegalArgumentException) {
        return error
    }
    throw AssertionError("expected IllegalArgumentException but got $error")
}

private suspend fun expectIllegalState(block: suspend () -> Unit): IllegalStateException {
    val error = expectThrows(block)
    if (error is IllegalStateException) {
        return error
    }
    throw AssertionError("expected IllegalStateException but got $error")
}

private fun requestJson(text: String): JsonObject {
    return Json.parseToJsonElement(text) as JsonObject
}

private fun JsonObject.objectField(key: String): JsonObject {
    return getValue(key) as JsonObject
}

private fun JsonObject.stringField(key: String): String {
    return (getValue(key) as JsonPrimitive).content
}

private suspend fun <T> io(block: () -> T): T {
    return runInterruptible(Dispatchers.IO) { block() }
}

private suspend fun hostHandshake(bridge: FakeRouteBridge) {
    io { RouteBridgeCodec.writeMagic(bridge.hostWrites) }
    assertTrue(io { RouteBridgeCodec.readMagic(bridge.hostReads) })
}

private suspend fun hostSendRequest(bridge: FakeRouteBridge, connectionId: Long, json: String) {
    io { RouteBridgeCodec.writeFrame(bridge.hostWrites, Frame.open(connectionId)) }
    val line = (json + "\n").toByteArray(Charsets.UTF_8)
    io { RouteBridgeCodec.writeFrame(bridge.hostWrites, Frame.data(connectionId, line)) }
}

private suspend fun hostReadReply(bridge: FakeRouteBridge, connectionId: Long): JsonObject {
    val received = ByteArrayOutputStream()
    while (true) {
        val frame = io { RouteBridgeCodec.readFrame(bridge.hostReads) }
            ?: throw AssertionError("route bridge reached eof before the reply")
        assertEquals(connectionId, frame.connectionId)
        if (frame.type != FrameType.DATA) {
            throw AssertionError("unexpected reply frame $frame")
        }
        received.write(frame.payload)
        if (frame.payload.last() == LF_BYTE) {
            val text = String(received.toByteArray(), Charsets.UTF_8).removeSuffix("\n")
            return Json.parseToJsonElement(text) as JsonObject
        }
    }
}

private suspend fun hostRequest(bridge: FakeRouteBridge, connectionId: Long, json: String): JsonObject {
    hostSendRequest(bridge, connectionId, json)
    return hostReadReply(bridge, connectionId)
}

private suspend fun hostReadClose(bridge: FakeRouteBridge, connectionId: Long) {
    val frame = io { RouteBridgeCodec.readFrame(bridge.hostReads) }
        ?: throw AssertionError("route bridge reached eof before the close frame")
    assertEquals(connectionId, frame.connectionId)
    assertEquals(FrameType.CLOSE, frame.type)
}

private fun Throwable.rootCause(): Throwable = generateSequence(this) { it.cause }.last()

private fun closeQuietly(resource: Closeable?) {
    try {
        resource?.close()
    } catch (_: Throwable) {
    }
}

class DenClientSessionTest {
    @Test
    fun listsExistingWorkspacesWithoutRouteActivity() = runSessionTest {
        val transport = FakeTransport()
        val session = newSession(transport, RecordingListener(), nonceSequence(NONCE_ONE))

        val workspaces = session.listWorkspaces()

        assertEquals(listOf(WORKSPACE, "workspace-two"), workspaces.map { it.workspace })
        assertEquals(3, workspaces[0].renderTabs.size)
        assertEquals(
            listOf(DenCommand.ping(), DenCommand.list(), DenCommand.zmxList()),
            transport.execCommands,
        )
        assertTrue(transport.bridges.isEmpty())
        assertTrue(transport.attachCommands.isEmpty())
    }

    @Test
    fun createRouteDiscoversPrivateDirAndMintsFreshNoncePaths() = runSessionTest {
        val transport = FakeTransport()
        val session = newSession(transport, RecordingListener(), nonceSequence(NONCE_ONE, NONCE_TWO))

        val first = session.createRoute()
        val second = session.createRoute()

        assertEquals(ROUTE_ONE, first)
        assertEquals(ROUTE_TWO, second)
        assertEquals(ROUTE_CLIENT_NAME, first.client)
        assertTrue(first.path.startsWith("$RUNTIME_DIR/den-client-"))
        assertTrue(first.path.endsWith(".sock"))
        assertFalse(first.path == second.path)
        assertEquals(listOf(RUNTIME_DIR_COMMAND, RUNTIME_DIR_COMMAND), transport.execCommands)
        assertTrue(transport.bridges.isEmpty())
    }

    @Test
    fun createRouteRejectsUnsafeRuntimeDirectories() = runSessionTest {
        val badDirs = listOf(
            "",
            "/",
            "relative/dir",
            "/tmp",
            "/run/user/1000/den/",
            "/run/user/1000/de\nden",
            "/" + "a".repeat(200),
        )
        for (badDir in badDirs) {
            val transport = FakeTransport(runtimeDir = badDir)
            val session = newSession(transport, RecordingListener(), nonceSequence(NONCE_ONE))

            expectIllegalArgument { session.createRoute() }

            assertEquals(listOf(RUNTIME_DIR_COMMAND), transport.execCommands)
            assertTrue(transport.bridges.isEmpty())
        }
    }

    @Test
    fun createRouteRejectsInvalidNonce() = runSessionTest {
        val badNonces = listOf(
            "",
            "short",
            "0123456789abcdef0123456789abcdeg",
            "0123456789ABCDEF0123456789ABCDEF",
        )
        for (badNonce in badNonces) {
            val transport = FakeTransport()
            val session = newSession(transport, RecordingListener(), nonceSequence(badNonce))

            expectIllegalArgument { session.createRoute() }

            assertTrue(transport.bridges.isEmpty())
        }
    }

    @Test
    fun takeoverStartsRouteBeforeClaimAndAttach() = runSessionTest {
        val transport = FakeTransport()
        val session = newSession(transport, RecordingListener(), nonceSequence(NONCE_ONE))
        val route = session.createRoute()

        val state = session.takeover(WORKSPACE, route)

        assertEquals(route, state.route)
        assertEquals(3, state.attachedCount)
        assertEquals(ALPHA.name, state.selected.identity.name)
        val socketPoll = ShellQuote.command(listOf("test", "-S", route.path))
        assertEquals(
            listOf(
                "exec:$RUNTIME_DIR_COMMAND",
                "bridge:${DenCommand.routeBridge(route)}",
                "exec:$socketPoll",
                "exec:${DenCommand.ping()}",
                "exec:${DenCommand.list()}",
                "exec:${DenCommand.zmxList()}",
                "exec:${DenCommand.claim(WORKSPACE)}",
                "exec:${DenCommand.detachAllClients(ROOT.name)}",
                "attach:${ROOT.name}",
                "exec:${DenCommand.detachAllClients(ALPHA.name)}",
                "attach:${ALPHA.name}",
                "exec:${DenCommand.detachAllClients(EDITOR.name)}",
                "attach:${EDITOR.name}",
            ),
            transport.events,
        )
        assertEquals(
            listOf(ROOT, ALPHA, EDITOR).map { DenCommand.attachExisting(it, route) },
            transport.attachCommands,
        )
        assertEquals(listOf(ROOT, ALPHA, EDITOR), transport.attachIdentities)
    }

    @Test
    fun takeoverDrainsEveryLegNotOnlySelected() = runSessionTest {
        val transport = FakeTransport()
        val listener = RecordingListener()
        val session = newSession(transport, listener, nonceSequence(NONCE_ONE))
        session.takeover(WORKSPACE, session.createRoute())
        assertEquals(ALPHA.name, session.state()?.selected?.identity?.name)

        transport.legs.forEachIndexed { index, leg ->
            leg.channel.trySend(byteArrayOf(index.toByte()))
        }

        val received = withTimeout(5_000) {
            listOf(
                listener.outputs.receive(),
                listener.outputs.receive(),
                listener.outputs.receive(),
            )
        }
        val byName = received.associate { event -> event.first to event.second.single().toInt() }
        assertEquals(
            mapOf(ROOT.name to 0, ALPHA.name to 1, EDITOR.name to 2),
            byName,
        )
        assertEquals(1, listener.legsReady.size)
        assertEquals(
            listOf(
                "ready",
                "reset:${ROOT.name}",
                "reset:${ALPHA.name}",
                "reset:${EDITOR.name}",
            ),
            listener.terminalEvents.take(4),
        )
        assertTrue(listener.terminalEvents.drop(4).all { event -> event.startsWith("output:") })
    }

    @Test
    fun modeHistoryPrecedesLiveOutput() = runSessionTest {
        val transport = FakeTransport()
        val history = "\u001b[?1002h\u001b[?1006h".encodeToByteArray()
        transport.modeHistory = history
        val listener = RecordingListener()
        val session = newSession(transport, listener, nonceSequence(NONCE_ONE))

        session.takeover(WORKSPACE, session.createRoute())

        assertEquals(3, listener.modeHistories.size)
        assertTrue(listener.modeHistories.all { it.second.contentEquals(history) })
        assertEquals(
            listOf(
                "ready",
                "reset:${ROOT.name}",
                "history:${ROOT.name}",
                "reset:${ALPHA.name}",
                "history:${ALPHA.name}",
                "reset:${EDITOR.name}",
                "history:${EDITOR.name}",
            ),
            listener.terminalEvents.take(7),
        )
        val alpha = transport.legs.single { it.identity == ALPHA }
        alpha.channel.trySend(byteArrayOf(7))
        withTimeout(5_000) { listener.outputs.receive() }
        assertEquals("output:${ALPHA.name}", listener.terminalEvents.last())
    }

    @Test
    fun inputAndResizeReachOnlyTheSelectedLeg() = runSessionTest {
        val transport = FakeTransport()
        val session = newSession(transport, RecordingListener(), nonceSequence(NONCE_ONE))
        session.takeover(WORKSPACE, session.createRoute())
        val root = transport.legs.single { it.identity == ROOT }
        val alpha = transport.legs.single { it.identity == ALPHA }
        val editor = transport.legs.single { it.identity == EDITOR }

        session.writeInput(byteArrayOf(1))
        assertTrue(session.resize(80, 24, 640, 480))

        assertTrue(root.inputs.isEmpty())
        assertTrue(root.resizes.isEmpty())
        assertEquals(1, alpha.inputs.size)
        assertEquals(listOf(80, 24, 640, 480), alpha.resizes.single())
        assertTrue(editor.inputs.isEmpty())
        assertTrue(editor.resizes.isEmpty())

        session.select(EDITOR.name)
        session.writeInput(byteArrayOf(2))
        session.resize(100, 40, 800, 600)

        assertEquals(1, alpha.inputs.size)
        assertEquals(1, alpha.resizes.size)
        assertEquals(1, editor.inputs.size)
        assertEquals(listOf(100, 40, 800, 600), editor.resizes.single())
        assertTrue(root.inputs.isEmpty())
        assertTrue(root.resizes.isEmpty())
    }

    @Test
    fun namedInputAndResizeStayOnTargetAcrossSelectionChanges() = runSessionTest {
        val transport = FakeTransport()
        val session = newSession(transport, RecordingListener(), nonceSequence(NONCE_ONE))
        session.takeover(WORKSPACE, session.createRoute())
        val alpha = transport.legs.single { it.identity == ALPHA }
        val editor = transport.legs.single { it.identity == EDITOR }

        session.writeInput(EDITOR.name, byteArrayOf(3))
        assertTrue(session.resize(EDITOR.name, 100, 40, 800, 600))
        session.select(ALPHA.name)
        session.writeInput(EDITOR.name, byteArrayOf(4))
        assertTrue(session.resize(EDITOR.name, 120, 50, 900, 700))

        assertTrue(alpha.inputs.isEmpty())
        assertTrue(alpha.resizes.isEmpty())
        assertEquals(2, editor.inputs.size)
        assertTrue(editor.inputs[0].contentEquals(byteArrayOf(3)))
        assertTrue(editor.inputs[1].contentEquals(byteArrayOf(4)))
        assertEquals(
            listOf(
                listOf(100, 40, 800, 600),
                listOf(120, 50, 900, 700),
            ),
            editor.resizes,
        )
        expectIllegalArgument { session.writeInput("workspace-one:ghost", byteArrayOf(5)) }
        expectIllegalArgument { session.resize("workspace-one:ghost", 1, 1, 1, 1) }
        session.detach()
    }

    @Test
    fun clipboardImageUsesStdinAndRequiresAnAttachedWorkspace() = runSessionTest {
        val transport = FakeTransport()
        val session = newSession(transport, RecordingListener(), nonceSequence(NONCE_ONE))
        val data = "aGVsbG8="

        expectIllegalState { session.putClipboard("image/png", data) }
        session.takeover(WORKSPACE, session.createRoute())
        session.putClipboard("image/png", data)

        assertEquals(listOf(DenCommand.clipboard("image/png")), transport.stdinCommands)
        assertTrue(transport.stdinPayloads.single().contentEquals(data.encodeToByteArray()))
        assertFalse(transport.stdinCommands.single().contains(data))
        session.detach()
        expectIllegalState { session.putClipboard("image/png", data) }
    }

    @Test
    fun pasteImageFileWritesRawBytesToHostAndReturnsPath() = runSessionTest {
        val transport = FakeTransport()
        val session = newSession(transport, RecordingListener(), nonceSequence(NONCE_ONE))
        val data = "aGVsbG8="

        expectIllegalState { session.pasteImageFile("image/png", data) }
        session.takeover(WORKSPACE, session.createRoute())
        val path = session.pasteImageFile("image/png", data)

        assertTrue(path.startsWith("/tmp/den-paste-"))
        assertTrue(path.endsWith(".png"))
        assertEquals(listOf(DenCommand.pasteImageFile(path)), transport.stdinCommands)
        assertTrue(transport.stdinPayloads.single().contentEquals("hello".encodeToByteArray()))
        assertFalse(transport.stdinCommands.single().contains(data))

        val jpegPath = session.pasteImageFile("image/jpeg", data)
        assertTrue(jpegPath.endsWith(".jpg"))
        val otherPath = session.pasteImageFile("image/x-weird", data)
        assertTrue(otherPath.endsWith(".img"))

        session.detach()
        expectIllegalState { session.pasteImageFile("image/png", data) }
    }

    @Test(timeout = 20_000)
    fun toolOpenAllowsEnsureTabBeforeCommandReturns() = runSessionTest {
        val transport = FakeTransport()
        val session = newSession(transport, RecordingListener(), nonceSequence(NONCE_ONE))
        session.takeover(WORKSPACE, session.createRoute())
        val from = session.state()?.selected?.identity?.name
            ?: throw AssertionError("no selected session")
        val command = DenCommand.toolTab("late", "/work/one", WORKSPACE, from)
        transport.execHook = { current ->
            if (current == command) {
                addLateTab(transport)
                session.ensureTab(WORKSPACE, LATE.name)
            }
        }

        assertEquals(listOf("lazygit", "yazi"), session.listTools())
        val opened = session.openTool(WORKSPACE, from, "late")

        assertEquals(LATE.name, opened.selected.identity.name)
        assertTrue(transport.execCommands.contains(command))
        assertTrue(transport.execCommands.contains(DenCommand.tools()))
        assertTrue(transport.execCommands.contains(DenCommand.hostname()))
        session.detach()
    }

    @Test
    fun toolOpenAcceptsLocalRowsUsingRemoteDiscriminator() = runSessionTest {
        val cases = listOf(
            "host-absent-remote-absent" to toolPolicyRows(null, null),
            "host-present-remote-absent" to toolPolicyRows("desktop", null),
            "host-present-remote-false" to toolPolicyRows("desktop", false),
            "viewed-from" to toolPolicyRows(null, null, "notebook"),
        )
        for ((name, rows) in cases) {
            val transport = FakeTransport(rowsText = rows)
            val session = newSession(transport, RecordingListener(), nonceSequence(NONCE_ONE))
            session.takeover(WORKSPACE, session.createRoute())
            val from = session.state()?.selected?.identity?.name
                ?: throw AssertionError("no selected session")

            session.openTool(WORKSPACE, from, "lazygit")

            assertTrue(
                name,
                transport.execCommands.contains(
                    DenCommand.toolTab("lazygit", "/work/one", WORKSPACE, from),
                ),
            )
            session.detach()
        }
    }

    @Test
    fun toolOpenRejectsRemoteTableRowsRegardlessOfHost() = runSessionTest {
        val cases = listOf(
            "host-present" to toolPolicyRows("desktop", true),
            "host-absent" to toolPolicyRows(null, true),
            "viewed-from" to toolPolicyRows(null, true, "notebook"),
        )
        for ((name, rows) in cases) {
            val transport = FakeTransport()
            val session = newSession(transport, RecordingListener(), nonceSequence(NONCE_ONE))
            session.takeover(WORKSPACE, session.createRoute())
            val from = session.state()?.selected?.identity?.name
                ?: throw AssertionError("no selected session")
            transport.rowsText = rows

            val error = expectIllegalState { session.openTool(WORKSPACE, from, "lazygit") }

            assertTrue(name, error.message.orEmpty().contains("No local directory"))
            assertFalse(name, transport.execCommands.any { it.contains("'den' 'tab'") })
            session.detach()
        }
    }

    @Test
    fun toolOpenRejectsCwdOwnedByAnotherHost() = runSessionTest {
        val transport = FakeTransport(
            rowsText = ROWS.replace("file://den-d/work/one", "file://other-host/work/one"),
        )
        val session = newSession(transport, RecordingListener(), nonceSequence(NONCE_ONE))
        session.takeover(WORKSPACE, session.createRoute())
        val from = session.state()?.selected?.identity?.name
            ?: throw AssertionError("no selected session")

        val error = expectIllegalState { session.openTool(WORKSPACE, from, "lazygit") }

        assertTrue(error.message.orEmpty().contains("No local directory"))
        assertFalse(transport.execCommands.any { it.contains("'den' 'tab'") })
        session.detach()
    }

    @Test
    fun selectIsAppLocalAndRejectsUnknownSessions() = runSessionTest {
        val transport = FakeTransport()
        val session = newSession(transport, RecordingListener(), nonceSequence(NONCE_ONE))
        session.takeover(WORKSPACE, session.createRoute())
        val eventCount = transport.events.size

        val selected = session.select(EDITOR.name)

        assertEquals(EDITOR.name, selected.identity.name)
        assertEquals(EDITOR.name, session.state()?.selected?.identity?.name)
        assertEquals(eventCount, transport.events.size)
        expectIllegalArgument { session.select("workspace-one:ghost") }
        assertEquals(EDITOR.name, session.state()?.selected?.identity?.name)
        assertEquals(eventCount, transport.events.size)
    }

    @Test
    fun inputResizeSelectAndReconnectFailBeforeTakeover() = runSessionTest {
        val transport = FakeTransport()
        val session = newSession(transport, RecordingListener(), nonceSequence(NONCE_ONE))

        expectIllegalState { session.writeInput(byteArrayOf(1)) }
        expectIllegalState { session.resize(1, 1, 1, 1) }
        expectIllegalState { session.select(ALPHA.name) }
        expectIllegalState { session.reconnect(FakeTransport()) }

        assertEquals(0, transport.closeCount)
        assertNull(session.state())
    }

    @Test
    fun focusTabRequestSelectsOnlyExistingLegs() = runBlocking {
        val transport = FakeTransport()
        val controller = attachedController(transport)
        val listener = RecordingListener()
        val handler = ClientRequestHandler({ true }, controller, listener)
        val eventCount = transport.events.size

        val ok = handler.handle(requestJson("""{"op":"focus-tab","session":"workspace-one:editor"}"""))

        assertEquals("focus-tab", ok.objectField("ok").stringField("op"))
        assertEquals(EDITOR.name, ok.objectField("ok").stringField("session"))
        assertEquals(EDITOR.name, controller.state()?.selected?.identity?.name)

        val missing = handler.handle(requestJson("""{"op":"focus-tab","session":"workspace-one:ghost"}"""))

        assertEquals(ERROR_NOT_FOUND, missing.objectField("err").stringField("code"))
        assertEquals(EDITOR.name, controller.state()?.selected?.identity?.name)
        assertEquals(eventCount, transport.events.size)
    }

    @Test
    fun displayRequestsEmitCallbacksOnlyForAttachedSessions() = runBlocking {
        val transport = FakeTransport()
        val controller = attachedController(transport)
        val listener = RecordingListener()
        val handler = ClientRequestHandler({ true }, controller, listener)

        val status = handler.handle(
            requestJson("""{"op":"status","session":"workspace-one:alpha","status":"busy"}"""),
        )
        assertEquals("status", status.objectField("ok").stringField("op"))
        assertEquals(listOf(ALPHA.name to "busy"), listener.statuses)

        val notify = handler.handle(
            requestJson("""{"op":"notify","session":"workspace-one:alpha","body":"hello"}"""),
        )
        assertEquals("notify", notify.objectField("ok").stringField("op"))
        assertEquals(listOf(ALPHA.name to "hello"), listener.notifications)

        val clipboard = handler.handle(
            requestJson("""{"op":"clipboard","mime":"image/png","data":"aGVsbG8="}"""),
        )
        assertEquals("clipboard", clipboard.objectField("ok").stringField("op"))
        assertEquals(listOf("image/png" to "aGVsbG8="), listener.clipboards)

        val badStatus = handler.handle(
            requestJson("""{"op":"status","session":"workspace-one:ghost","status":"busy"}"""),
        )
        assertEquals(ERROR_NOT_FOUND, badStatus.objectField("err").stringField("code"))

        val badNotify = handler.handle(
            requestJson("""{"op":"notify","session":"workspace-two:editor","body":"hello"}"""),
        )
        assertEquals(ERROR_NOT_FOUND, badNotify.objectField("err").stringField("code"))

        assertEquals(1, listener.statuses.size)
        assertEquals(1, listener.notifications.size)
        assertEquals(1, listener.clipboards.size)
    }

    @Test
    fun openUrlRequestEmitsCallbackAndRejectsInvalidUrls() = runBlocking {
        val transport = FakeTransport()
        val controller = attachedController(transport)
        val listener = RecordingListener()
        val handler = ClientRequestHandler({ true }, controller, listener)

        val ok = handler.handle(
            requestJson("""{"op":"open-url","url":"https://github.com/pandalec/den"}"""),
        )
        assertEquals("open-url", ok.objectField("ok").stringField("op"))
        assertEquals(listOf("https://github.com/pandalec/den"), listener.openedUrls)

        val bad = handler.handle(
            requestJson("""{"op":"open-url","url":"javascript:alert(1)"}"""),
        )
        assertEquals(ERROR_INVALID_ARGUMENT, bad.objectField("err").stringField("code"))
        assertEquals(1, listener.openedUrls.size)
    }

    @Test
    fun closeRequestDefersCallbackUntilCloseCompleted() = runBlocking {
        val transport = FakeTransport()
        val controller = attachedController(transport)
        val listener = RecordingListener()
        val handler = ClientRequestHandler({ true }, controller, listener)
        val eventCount = transport.events.size
        val request = requestJson("""{"op":"close","workspace":"workspace-one"}""")

        val ok = handler.handle(request)

        assertEquals("close", ok.objectField("ok").stringField("op"))
        assertEquals(WORKSPACE, ok.objectField("ok").stringField("workspace"))
        assertTrue(listener.closeRequests.isEmpty())
        assertTrue(handler.shouldClose(request, ok))
        assertEquals(3, controller.state()?.attachedCount)
        assertEquals(eventCount, transport.events.size)

        handler.closeCompleted()
        handler.closeCompleted()

        assertEquals(listOf(WORKSPACE), listener.closeRequests)

        val wrongRequest = requestJson("""{"op":"close","workspace":"workspace-two"}""")
        val wrong = handler.handle(wrongRequest)

        assertEquals(ERROR_NOT_FOUND, wrong.objectField("err").stringField("code"))
        assertFalse(handler.shouldClose(wrongRequest, wrong))

        val focusRequest = requestJson("""{"op":"focus-tab","session":"workspace-one:editor"}""")
        val focusReply = handler.handle(focusRequest)

        assertFalse(handler.shouldClose(focusRequest, focusReply))
        assertEquals(listOf(WORKSPACE), listener.closeRequests)
        assertEquals(eventCount, transport.events.size)

        val afterDetach = ClientRequestHandler({ true }, controller, listener)
        controller.detach()
        afterDetach.closeCompleted()

        assertEquals(listOf(WORKSPACE), listener.closeRequests)
    }

    @Test
    fun concurrentCloseCompletedEmitsOnce() = runBlocking {
        val transport = FakeTransport()
        val controller = attachedController(transport)
        val listener = RecordingListener()
        val handler = ClientRequestHandler({ true }, controller, listener)

        withContext(Dispatchers.Default) {
            val jobs = List(8) { launch { handler.closeCompleted() } }
            jobs.forEach { job -> job.join() }
        }

        assertEquals(listOf(WORKSPACE), listener.closeRequests)
    }

    @Test
    fun workspaceRequestsRefuseCreationWithoutSideEffects() = runBlocking {
        val transport = FakeTransport()
        val controller = attachedController(transport)
        val listener = RecordingListener()
        val handler = ClientRequestHandler({ true }, controller, listener)
        val eventCount = transport.events.size

        val otherWorkspace = handler.handle(
            requestJson("""{"op":"open-workspace","workspace":"workspace-two","members":["workspace-two:editor"]}"""),
        )
        assertEquals(ERROR_NOT_FOUND, otherWorkspace.objectField("err").stringField("code"))

        val missingMember = handler.handle(
            requestJson(
                """{"op":"open-workspace","workspace":"workspace-one","members":["workspace-one","workspace-one:ghost"]}""",
            ),
        )
        assertEquals(ERROR_UNSUPPORTED, missingMember.objectField("err").stringField("code"))

        val allAttached = handler.handle(
            requestJson(
                """{"op":"open-workspace","workspace":"workspace-one","members":["workspace-one","workspace-one:alpha","workspace-one:editor"]}""",
            ),
        )
        assertEquals("open-workspace", allAttached.objectField("ok").stringField("op"))
        assertEquals(ALPHA.name, controller.state()?.selected?.identity?.name)

        val fromAttached = handler.handle(
            requestJson(
                """{"op":"open-workspace","workspace":"workspace-one","members":["workspace-one","workspace-one:alpha","workspace-one:editor"],"from":"workspace-one:editor"}""",
            ),
        )
        assertEquals("open-workspace", fromAttached.objectField("ok").stringField("op"))
        assertEquals(EDITOR.name, controller.state()?.selected?.identity?.name)

        val fromMissing = handler.handle(
            requestJson(
                """{"op":"open-workspace","workspace":"workspace-one","members":["workspace-one","workspace-one:alpha","workspace-one:editor"],"from":"workspace-one:ghost"}""",
            ),
        )
        assertEquals("open-workspace", fromMissing.objectField("ok").stringField("op"))
        assertEquals(EDITOR.name, controller.state()?.selected?.identity?.name)

        val ensureMissing = handler.handle(
            requestJson("""{"op":"ensure-tab","workspace":"workspace-one","session":"workspace-one:ghost"}"""),
        )
        assertEquals(ERROR_UNSUPPORTED, ensureMissing.objectField("err").stringField("code"))

        val ensureOther = handler.handle(
            requestJson("""{"op":"ensure-tab","workspace":"workspace-two","session":"workspace-two:editor"}"""),
        )
        assertEquals(ERROR_NOT_FOUND, ensureOther.objectField("err").stringField("code"))

        val ensureAttached = handler.handle(
            requestJson("""{"op":"ensure-tab","workspace":"workspace-one","session":"workspace-one:alpha"}"""),
        )
        assertEquals("ensure-tab", ensureAttached.objectField("ok").stringField("op"))
        assertEquals(ALPHA.name, controller.state()?.selected?.identity?.name)

        assertEquals(eventCount, transport.events.size)
        assertEquals(3, transport.attachCommands.size)
        assertTrue(listener.closeRequests.isEmpty())
    }

    @Test
    fun inactiveRouteRepliesUnreachableHostWithoutCallbacks() = runBlocking {
        val transport = FakeTransport()
        val controller = attachedController(transport)
        val listener = RecordingListener()
        val handler = ClientRequestHandler({ false }, controller, listener)

        val reply = handler.handle(requestJson("""{"op":"focus-tab","session":"workspace-one:editor"}"""))

        assertEquals(ERROR_UNREACHABLE_HOST, reply.objectField("err").stringField("code"))
        assertEquals(ALPHA.name, controller.state()?.selected?.identity?.name)
        assertTrue(listener.statuses.isEmpty())
        assertTrue(listener.notifications.isEmpty())
        assertTrue(listener.clipboards.isEmpty())
        assertTrue(listener.closeRequests.isEmpty())
        assertTrue(listener.stateChanged.isEmpty())

        val closeRequest = requestJson("""{"op":"close","workspace":"workspace-one"}""")
        val closeReply = handler.handle(closeRequest)
        assertFalse(handler.shouldClose(closeRequest, closeReply))
        assertTrue(listener.closeRequests.isEmpty())
    }

    @Test
    fun malformedRequestsReplyInvalidRequestErr() = runBlocking {
        val transport = FakeTransport()
        val controller = attachedController(transport)
        val handler = ClientRequestHandler({ true }, controller, RecordingListener())

        val unknownOp = handler.handle(requestJson("""{"op":"bogus"}"""))
        assertEquals(ERROR_INVALID_ARGUMENT, unknownOp.objectField("err").stringField("code"))
        assertTrue(unknownOp.objectField("err").stringField("message").isNotEmpty())

        val missingField = handler.handle(requestJson("""{"op":"focus-tab"}"""))
        assertEquals(ERROR_INVALID_ARGUMENT, missingField.objectField("err").stringField("code"))

        val badClipboard = handler.handle(
            requestJson("""{"op":"clipboard","mime":"text/plain","data":"aGVsbG8="}"""),
        )
        assertEquals(ERROR_INVALID_ARGUMENT, badClipboard.objectField("err").stringField("code"))
    }

    @Test
    fun requestsFailVisiblyWhenNothingIsAttached() = runBlocking {
        val controller = WorkspaceController(FakeTransport())
        val handler = ClientRequestHandler({ true }, controller, RecordingListener())

        val reply = handler.handle(requestJson("""{"op":"focus-tab","session":"workspace-one:editor"}"""))

        assertEquals(ERROR_NOT_FOUND, reply.objectField("err").stringField("code"))
        assertTrue(reply.objectField("err").stringField("message").isNotEmpty())
    }

    @Test(timeout = 20_000)
    fun routeEndpointServesTypedRequestsOverTheBridge() = runSessionTest {
        val transport = FakeTransport()
        val listener = RecordingListener()
        val session = newSession(transport, listener, nonceSequence(NONCE_ONE))
        val route = session.createRoute()
        session.takeover(WORKSPACE, route)
        val bridge = transport.bridges.single()

        withTimeout(10_000) {
            hostHandshake(bridge)

            val focus = hostRequest(bridge, 1L, """{"op":"focus-tab","session":"workspace-one:editor"}""")
            assertEquals("focus-tab", focus.objectField("ok").stringField("op"))
            assertEquals(EDITOR.name, session.state()?.selected?.identity?.name)

            val refused = hostRequest(
                bridge,
                2L,
                """{"op":"ensure-tab","workspace":"workspace-one","session":"workspace-one:ghost"}""",
            )
            assertEquals(ERROR_NOT_FOUND, refused.objectField("err").stringField("code"))

            hostSendRequest(bridge, 3L, """{"op":"close","workspace":"workspace-one"}""")
            val closedWorkspace = listener.closeRequestEvents.receive()
            assertEquals(WORKSPACE, closedWorkspace)
            val close = hostReadReply(bridge, 3L)
            assertEquals("close", close.objectField("ok").stringField("op"))
            hostReadClose(bridge, 3L)
            assertEquals(listOf(WORKSPACE), listener.closeRequests)
            assertEquals(3, session.state()?.attachedCount)
        }
        session.detach()
    }

    @Test(timeout = 20_000)
    fun routeEndpointEnsureTabRefreshesRealLateLegAndDrainsIt() = runSessionTest {
        val transport = FakeTransport()
        val listener = RecordingListener()
        val session = newSession(transport, listener, nonceSequence(NONCE_ONE))
        val route = session.createRoute()
        session.takeover(WORKSPACE, route)
        val bridge = transport.bridges.single()
        addLateTab(transport)
        val claimCount = transport.execCommands.count { it == DenCommand.claim(WORKSPACE) }

        withTimeout(10_000) {
            hostHandshake(bridge)
            val reply = hostRequest(
                bridge,
                1L,
                """{"op":"ensure-tab","workspace":"workspace-one","session":"workspace-one:late"}""",
            )

            assertEquals("ensure-tab", reply.objectField("ok").stringField("op"))
            assertEquals(LATE.name, session.state()?.selected?.identity?.name)
            assertEquals(4, session.state()?.attachedCount)
            assertEquals(LATE, transport.attachIdentities.last())
            assertEquals(DenCommand.attachExisting(LATE, route), transport.attachCommands.last())
            assertEquals(claimCount, transport.execCommands.count { it == DenCommand.claim(WORKSPACE) })

            val lateLeg = transport.legs.single { it.identity == LATE }
            lateLeg.channel.send(byteArrayOf(7, 8, 9))
            val output = listener.outputs.receive()
            assertEquals(LATE.name, output.first)
            assertTrue(output.second.contentEquals(byteArrayOf(7, 8, 9)))

            val attachCount = transport.attachIdentities.size
            val existing = hostRequest(
                bridge,
                2L,
                """{"op":"ensure-tab","workspace":"workspace-one","session":"workspace-one:late"}""",
            )
            assertEquals("ensure-tab", existing.objectField("ok").stringField("op"))
            assertEquals(attachCount, transport.attachIdentities.size)
        }
        session.detach()
    }

    @Test(timeout = 20_000)
    fun routeEndpointOpenWorkspaceFromPickerAttachesRealMembers() = runSessionTest {
        val transport = FakeTransport(rowsText = "[]", zmxText = "")
        val listener = RecordingListener()
        val session = newSession(transport, listener, nonceSequence(NONCE_ONE))
        val route = session.createRoute()
        val picker = WorkspacePicker.fromNonce(NONCE_ONE)
        session.openWorkspacePicker(route)
        val bridge = transport.bridges.single()
        val root = SessionIdentity("workspace-new", 50, 2000)
        val editor = SessionIdentity("workspace-new:editor", 51, 2001)
        transport.rowsText =
            """
            [
              {"name":"workspace-new","kind":"workspace","display":"new","workspace":null,"created":50,"pid":2000},
              {"name":"workspace-new:editor","kind":"tab","display":"editor","workspace":"workspace-new","created":51,"pid":2001}
            ]
            """.trimIndent()
        transport.zmxText = "workspace-new\nworkspace-new:editor\n"

        withTimeout(10_000) {
            hostHandshake(bridge)
            val reply = hostRequest(
                bridge,
                1L,
                """{"op":"open-workspace","workspace":"workspace-new","members":["workspace-new","workspace-new:editor"],"from":"$picker"}""",
            )

            assertEquals("open-workspace", reply.objectField("ok").stringField("op"))
            val state = session.state()
            assertEquals("workspace-new", state?.plan?.workspace)
            assertEquals(listOf(root, editor), state?.plan?.legs)
            assertEquals(root, state?.selected?.identity)
            assertEquals(2, state?.attachedCount)
            assertEquals("workspace-new", listener.stateChanged.last().plan.workspace)
            assertEquals(
                listOf(
                    DenCommand.attachSession(picker, route),
                    DenCommand.attachSession(root.name, route),
                    DenCommand.attachSession(editor.name, route),
                ),
                transport.sessionAttachCommands,
            )
            val pickerLeg = transport.legs.single { it.identity.name == picker }
            assertFalse(pickerLeg.closed)

            val attachCount = transport.sessionAttachCommands.size
            val latePick = hostRequest(
                bridge,
                2L,
                """{"op":"open-workspace","workspace":"workspace-other","members":["workspace-other"]}""",
            )
            assertEquals(ERROR_NOT_FOUND, latePick.objectField("err").stringField("code"))
            assertEquals(attachCount, transport.sessionAttachCommands.size)
            assertEquals("workspace-new", session.state()?.plan?.workspace)
            assertFalse(transport.execCommands.contains(DenCommand.detachViewer(picker, route)))
            pickerLeg.channel.close()
            while (!transport.execCommands.contains(DenCommand.detachViewer(picker, route))) {
                delay(10)
            }
            assertTrue(pickerLeg.closed)

            session.writeInput(byteArrayOf(9, 10))
            val rootLeg = transport.legs.single { it.identity.name == root.name }
            assertTrue(rootLeg.inputs.single().contentEquals(byteArrayOf(9, 10)))
        }
        session.detach()
    }

    @Test
    fun pickerTimeoutReturnsIoErrorAndKeepsPicker() = runBlocking {
        val transport = FakeTransport()
        val controller = WorkspaceController(transport)
        val picker = WorkspacePicker.fromNonce(NONCE_ONE)
        controller.openPicker(picker, ROUTE_ONE)
        val handler = ClientRequestHandler(
            { true },
            controller,
            RecordingListener(),
            openWorkspace = {
                withTimeout(10) {
                    awaitCancellation()
                }
            },
        )

        val reply = handler.handle(
            requestJson(
                """{"op":"open-workspace","workspace":"workspace-new","members":["workspace-new"],"from":"$picker"}""",
            ),
        )

        assertEquals(ERROR_IO, reply.objectField("err").stringField("code"))
        assertEquals(picker, controller.state()?.plan?.workspace)
        val multiple = handler.handle(
            requestJson(
                """{"op":"open-workspace","workspace":"workspace-other","members":["workspace-other"]}""",
            ),
        )
        assertEquals(ERROR_UNSUPPORTED, multiple.objectField("err").stringField("code"))
        assertTrue(multiple.objectField("err").stringField("message").contains("multiple"))
        controller.detach()
    }

    @Test(timeout = 20_000)
    fun failedPickerHandoffReturnsErrorAndKeepsPickerUsable() = runSessionTest {
        val transport = FakeTransport(rowsText = "[]", zmxText = "")
        val listener = RecordingListener()
        val session = newSession(transport, listener, nonceSequence(NONCE_ONE))
        val route = session.createRoute()
        val picker = WorkspacePicker.fromNonce(NONCE_ONE)
        session.openWorkspacePicker(route)
        val bridge = transport.bridges.single()
        val pickerLeg = transport.legs.single()
        transport.failAttach = "workspace-new:editor"

        withTimeout(10_000) {
            hostHandshake(bridge)
            val failed = hostRequest(
                bridge,
                1L,
                """{"op":"open-workspace","workspace":"workspace-new","members":["workspace-new","workspace-new:editor"],"from":"$picker"}""",
            )

            assertEquals(ERROR_IO, failed.objectField("err").stringField("code"))
            assertEquals(picker, session.state()?.plan?.workspace)
            assertFalse(pickerLeg.closed)
            assertTrue(transport.legs.single { it.identity.name == "workspace-new" }.closed)

            transport.failAttach = null
            transport.rowsText =
                """[{"name":"workspace-new","kind":"workspace","display":"new","workspace":null,"created":50,"pid":2000}]"""
            transport.zmxText = "workspace-new\n"
            val opened = hostRequest(
                bridge,
                2L,
                """{"op":"open-workspace","workspace":"workspace-new","members":["workspace-new"],"from":"$picker"}""",
            )
            assertEquals("open-workspace", opened.objectField("ok").stringField("op"))
            assertEquals("workspace-new", session.state()?.plan?.workspace)
        }
        session.detach()
    }

    @Test(timeout = 20_000)
    fun pickerReconnectStartsFreshRouteWithSameSessionName() = runSessionTest {
        val oldTransport = FakeTransport()
        val listener = RecordingListener()
        val session = newSession(oldTransport, listener, nonceSequence(NONCE_ONE, NONCE_TWO))
        val oldRoute = session.createRoute()
        val picker = WorkspacePicker.fromNonce(NONCE_ONE)
        session.openWorkspacePicker(oldRoute)
        val newTransport = FakeTransport()

        val state = session.reconnect(newTransport)

        assertEquals(picker, state.plan.workspace)
        assertEquals(ROUTE_TWO, state.route)
        assertEquals(
            listOf(DenCommand.attachSession(picker, ROUTE_TWO)),
            newTransport.sessionAttachCommands,
        )
        assertEquals(1, newTransport.bridges.size)
        session.detach()
    }

    @Test
    fun detachClosesLegsViewersRouteAndTransportIdempotently() = runSessionTest {
        val transport = FakeTransport()
        val listener = RecordingListener()
        val session = newSession(transport, listener, nonceSequence(NONCE_ONE))
        val route = session.createRoute()
        session.takeover(WORKSPACE, route)
        val bridge = transport.bridges.single()
        transport.events.clear()

        session.detach()

        assertEquals(
            listOf(
                "close:${EDITOR.name}",
                "close:${ALPHA.name}",
                "close:${ROOT.name}",
                "exec:${DenCommand.detachViewer(EDITOR.name, route)}",
                "exec:${DenCommand.detachViewer(ALPHA.name, route)}",
                "exec:${DenCommand.detachViewer(ROOT.name, route)}",
                "transport-close",
            ),
            transport.events,
        )
        assertTrue(transport.legs.all { it.closed })
        assertTrue(bridge.closed)
        assertEquals(0, bridge.awaitExitCalls)
        assertEquals(1, transport.closeCount)
        assertNull(session.state())
        assertTrue(listener.legClosed.isEmpty())
        assertTrue(listener.routeClosed.isEmpty())
        assertTrue(
            transport.execCommands.none { command -> command == DenCommand.focus(WORKSPACE) },
        )
        assertTrue(transport.execCommands.none { command -> command.contains("kill") })

        val eventCount = transport.events.size
        session.detach()
        session.close()
        assertEquals(eventCount, transport.events.size)
        assertEquals(1, transport.closeCount)

        expectIllegalState { session.listWorkspaces() }
        expectIllegalState { session.createRoute() }
        expectIllegalState { session.takeover(WORKSPACE, ROUTE_TWO) }
        expectIllegalState { session.select(ALPHA.name) }
        expectIllegalState { session.writeInput(byteArrayOf(1)) }
        expectIllegalState { session.resize(1, 1, 1, 1) }
        expectIllegalState { session.reconnect(FakeTransport()) }
        assertEquals(eventCount, transport.events.size)
    }

    @Test
    fun releaseWorkspaceKeepsSessionUsableForListingAndNewTakeover() = runSessionTest {
        val transport = FakeTransport()
        val listener = RecordingListener()
        val session = newSession(transport, listener, nonceSequence(NONCE_ONE, NONCE_TWO))
        val route = session.createRoute()
        session.takeover(WORKSPACE, route)
        val bridge = transport.bridges.single()
        transport.events.clear()

        session.releaseWorkspace()

        assertEquals(
            listOf(
                "close:${EDITOR.name}",
                "close:${ALPHA.name}",
                "close:${ROOT.name}",
                "exec:${DenCommand.detachViewer(EDITOR.name, route)}",
                "exec:${DenCommand.detachViewer(ALPHA.name, route)}",
                "exec:${DenCommand.detachViewer(ROOT.name, route)}",
            ),
            transport.events,
        )
        assertTrue(transport.legs.all { it.closed })
        assertTrue(bridge.closed)
        assertEquals(0, transport.closeCount)
        assertNull(session.state())
        assertTrue(listener.routeClosed.isEmpty())

        val workspaces = session.listWorkspaces()
        assertEquals(listOf(WORKSPACE, "workspace-two"), workspaces.map { it.workspace })

        val newRoute = session.createRoute()
        val state = session.takeover(WORKSPACE, newRoute)
        assertEquals(3, state.attachedCount)
        assertEquals(0, transport.closeCount)

        session.detach()
        assertEquals(1, transport.closeCount)
    }

    @Test
    fun releaseWorkspaceWithoutTakeoverIsNoOp() = runSessionTest {
        val transport = FakeTransport()
        val session = newSession(transport, RecordingListener(), nonceSequence(NONCE_ONE))

        session.releaseWorkspace()

        assertEquals(0, transport.events.size)
        assertEquals(0, transport.closeCount)
        assertNull(session.state())
        session.detach()
        assertEquals(1, transport.closeCount)
    }

    @Test
    fun routeActiveChecksIdentityAndSessionLifecycle() = runSessionTest {
        val transport = FakeTransport()
        val session = newSession(transport, RecordingListener(), nonceSequence(NONCE_ONE))
        val route = session.createRoute()
        assertFalse(session.isRouteActive(route.path))

        session.takeover(WORKSPACE, route)

        assertTrue(session.isRouteActive(route.path))
        assertFalse(session.isRouteActive(ROUTE_TWO.path))

        session.releaseWorkspace()
        assertFalse(session.isRouteActive(route.path))

        session.detach()
        assertFalse(session.isRouteActive(route.path))
    }

    @Test(timeout = 20_000)
    fun routeActiveBecomesFalseAfterRouteExit() = runSessionTest {
        val transport = FakeTransport()
        val listener = RecordingListener()
        val session = newSession(transport, listener, nonceSequence(NONCE_ONE))
        val route = session.createRoute()
        session.takeover(WORKSPACE, route)
        val bridge = transport.bridges.single()
        withTimeout(10_000) {
            hostHandshake(bridge)
            assertTrue(session.isRouteActive(route.path))
            bridge.closeHostOutput()
            bridge.awaitEndpointOutputEof()
            listener.routeClosedEvents.receive()
        }

        assertFalse(session.isRouteActive(route.path))
        session.detach()
    }

    @Test
    fun reconnectStartsFreshRouteOnNewTransportAndCleansOldGeneration() = runSessionTest {
        val oldTransport = FakeTransport()
        val listener = RecordingListener()
        val session = newSession(oldTransport, listener, nonceSequence(NONCE_ONE, NONCE_TWO))
        val oldRoute = session.createRoute()
        session.takeover(WORKSPACE, oldRoute)
        session.select(EDITOR.name)
        val newTransport = FakeTransport()

        val state = session.reconnect(newTransport)

        assertEquals(ROUTE_TWO, state.route)
        assertFalse(oldRoute.path == state.route.path)
        assertEquals(EDITOR.name, state.selected.identity.name)
        assertEquals(3, state.attachedCount)
        assertEquals(ROUTE_TWO, session.state()?.route)
        val socketPoll = ShellQuote.command(listOf("test", "-S", ROUTE_TWO.path))
        assertEquals(
            listOf(
                "exec:$RUNTIME_DIR_COMMAND",
                "bridge:${DenCommand.routeBridge(ROUTE_TWO)}",
                "exec:$socketPoll",
                "exec:${DenCommand.ping()}",
                "exec:${DenCommand.list()}",
                "exec:${DenCommand.zmxList()}",
                "exec:${DenCommand.detachAllClients(ROOT.name)}",
                "attach:${ROOT.name}",
                "exec:${DenCommand.detachAllClients(ALPHA.name)}",
                "attach:${ALPHA.name}",
                "exec:${DenCommand.detachAllClients(EDITOR.name)}",
                "attach:${EDITOR.name}",
            ),
            newTransport.events,
        )
        assertEquals(
            listOf(ROOT, ALPHA, EDITOR).map { DenCommand.attachExisting(it, ROUTE_TWO) },
            newTransport.attachCommands,
        )

        assertEquals(1, oldTransport.closeCount)
        assertTrue(oldTransport.legs.all { it.closed })
        assertEquals(
            listOf(EDITOR, ALPHA, ROOT).map { DenCommand.detachViewer(it.name, oldRoute) },
            oldTransport.execCommands.takeLast(3),
        )
        assertTrue(oldTransport.bridges.single().closed)
        assertFalse(newTransport.bridges.single().closed)
        assertEquals(0, newTransport.closeCount)

        newTransport.legs.forEachIndexed { index, leg ->
            leg.channel.trySend(byteArrayOf(index.toByte()))
        }
        val received = withTimeout(5_000) {
            listOf(
                listener.outputs.receive(),
                listener.outputs.receive(),
                listener.outputs.receive(),
            )
        }
        assertEquals(
            setOf(ROOT.name, ALPHA.name, EDITOR.name),
            received.map { it.first }.toSet(),
        )
        assertEquals(2, listener.legsReady.size)
        assertEquals(ROUTE_TWO, listener.legsReady.last().route)
        assertEquals(
            listOf(
                "ready",
                "reset:${ROOT.name}",
                "reset:${ALPHA.name}",
                "reset:${EDITOR.name}",
                "ready",
                "reset:${ROOT.name}",
                "reset:${ALPHA.name}",
                "reset:${EDITOR.name}",
            ),
            listener.terminalEvents.filterNot { event -> event.startsWith("output:") },
        )
        assertTrue(listener.routeClosed.isEmpty())
        assertTrue(listener.legClosed.isEmpty())
    }

    @Test
    fun reconnectSnapshotFailurePreservesOldAttachment() = runSessionTest {
        val oldTransport = FakeTransport()
        val listener = RecordingListener()
        val session = newSession(oldTransport, listener, nonceSequence(NONCE_ONE, NONCE_TWO))
        val oldRoute = session.createRoute()
        session.takeover(WORKSPACE, oldRoute)
        val oldEventCount = oldTransport.events.size
        val newTransport = FakeTransport(rowsText = ROWS.replace("\"pid\":1234", "\"pid\":9999"))

        val error = expectIllegalArgument { session.reconnect(newTransport) }

        assertTrue(error.message.orEmpty().contains("identity changed"))
        assertEquals(oldRoute, session.state()?.route)
        assertEquals(3, session.state()?.attachedCount)
        assertEquals(oldEventCount, oldTransport.events.size)
        assertEquals(0, oldTransport.closeCount)
        assertTrue(oldTransport.legs.all { !it.closed })
        assertFalse(oldTransport.bridges.single().closed)
        assertEquals(1, newTransport.closeCount)
        assertTrue(newTransport.attachCommands.isEmpty())
        assertTrue(newTransport.bridges.single().closed)
        assertEquals(
            listOf(
                RUNTIME_DIR_COMMAND,
                ShellQuote.command(listOf("test", "-S", ROUTE_TWO.path)),
                DenCommand.ping(),
                DenCommand.list(),
                DenCommand.zmxList(),
            ),
            newTransport.execCommands,
        )

        session.writeInput(byteArrayOf(7))
        val alpha = oldTransport.legs.single { it.identity == ALPHA }
        assertEquals(1, alpha.inputs.size)
    }

    @Test
    fun reconnectRouteStartFailurePreservesOldAndClosesNewTransport() = runSessionTest {
        val oldTransport = FakeTransport()
        val session = newSession(oldTransport, RecordingListener(), nonceSequence(NONCE_ONE, NONCE_TWO))
        val oldRoute = session.createRoute()
        session.takeover(WORKSPACE, oldRoute)
        val oldEventCount = oldTransport.events.size
        val newTransport = FakeTransport()
        newTransport.bridgeFailure = IOException("bridge refused")

        val error = expectThrows { session.reconnect(newTransport) }

        assertTrue(error is IOException)
        assertEquals("bridge refused", error.message)
        assertEquals(oldRoute, session.state()?.route)
        assertEquals(3, session.state()?.attachedCount)
        assertEquals(oldEventCount, oldTransport.events.size)
        assertEquals(0, oldTransport.closeCount)
        assertTrue(oldTransport.legs.all { !it.closed })
        assertEquals(1, newTransport.closeCount)
    }

    @Test
    fun reconnectRejectsSameTransportWithoutSideEffects() = runSessionTest {
        val transport = FakeTransport()
        val session = newSession(transport, RecordingListener(), nonceSequence(NONCE_ONE))
        session.takeover(WORKSPACE, session.createRoute())
        val eventCount = transport.events.size

        expectIllegalState { session.reconnect(transport) }

        assertEquals(eventCount, transport.events.size)
        assertEquals(0, transport.closeCount)
        assertEquals(3, session.state()?.attachedCount)
    }

    @Test
    fun routeStartFailureCleansUpAndKeepsSessionUsable() = runSessionTest {
        val transport = FakeTransport()
        transport.bridgeFailure = IOException("bridge refused")
        val session = newSession(transport, RecordingListener(), nonceSequence(NONCE_ONE))
        val route = session.createRoute()

        val error = expectThrows { session.takeover(WORKSPACE, route) }

        assertTrue(error is IOException)
        assertEquals("bridge refused", error.message)
        assertNull(session.state())
        assertEquals(0, transport.closeCount)
        assertTrue(transport.attachCommands.isEmpty())
        assertEquals(
            listOf(WORKSPACE, "workspace-two"),
            session.listWorkspaces().map { it.workspace },
        )
    }

    @Test
    fun routeSocketTimeoutCleansBridgeAndKeepsSessionUsable() = runSessionTest {
        val transport = FakeTransport()
        transport.socketExists = false
        val session = newSession(transport, RecordingListener(), nonceSequence(NONCE_ONE), pollTimeoutMs = 0L)
        val route = session.createRoute()

        val error = expectThrows { session.takeover(WORKSPACE, route) }

        assertTrue(error is RouteStartException)
        assertTrue(error.message.orEmpty().contains(route.path))
        assertTrue(transport.bridges.single().closed)
        assertEquals(0, transport.closeCount)
        assertNull(session.state())
        assertTrue(transport.attachCommands.isEmpty())
        assertEquals(
            listOf(WORKSPACE, "workspace-two"),
            session.listWorkspaces().map { it.workspace },
        )
    }

    @Test
    fun detachBeforeTakeoverClosesInitialTransportIdempotently() = runSessionTest {
        val transport = FakeTransport()
        val session = newSession(transport, RecordingListener(), nonceSequence(NONCE_ONE))

        session.detach()

        assertEquals(listOf("transport-close"), transport.events)
        assertEquals(1, transport.closeCount)
        assertNull(session.state())

        session.detach()
        session.close()
        assertEquals(listOf("transport-close"), transport.events)
        assertEquals(1, transport.closeCount)

        expectIllegalState { session.listWorkspaces() }
        expectIllegalState { session.createRoute() }
        expectIllegalState { session.takeover(WORKSPACE, ROUTE_ONE) }
        expectIllegalState { session.reconnect(FakeTransport()) }
    }

    @Test
    fun detachAfterRouteStartFailureClosesTransport() = runSessionTest {
        val transport = FakeTransport()
        transport.bridgeFailure = IOException("bridge refused")
        val session = newSession(transport, RecordingListener(), nonceSequence(NONCE_ONE))
        val route = session.createRoute()
        expectThrows { session.takeover(WORKSPACE, route) }
        assertEquals(0, transport.closeCount)

        session.detach()

        assertEquals(1, transport.closeCount)
        assertNull(session.state())
        session.detach()
        assertEquals(1, transport.closeCount)
    }

    @Test(timeout = 20_000)
    fun requestDuringTakeoverWaitsForAttachmentAndSucceeds() = runSessionTest {
        val transport = FakeTransport()
        val claimStarted = CompletableDeferred<Unit>()
        val claimGate = CompletableDeferred<Unit>()
        transport.claimStarted = claimStarted
        transport.claimGate = claimGate
        val listener = RecordingListener()
        val session = newSession(transport, listener, nonceSequence(NONCE_ONE))
        val route = session.createRoute()
        val takeover = async { session.takeover(WORKSPACE, route) }
        claimStarted.await()
        val bridge = transport.bridges.single()

        withTimeout(10_000) {
            hostHandshake(bridge)
            hostSendRequest(bridge, 1L, """{"op":"focus-tab","session":"workspace-one:editor"}""")
            claimGate.complete(Unit)
            takeover.await()
            val reply = hostReadReply(bridge, 1L)
            assertEquals("focus-tab", reply.objectField("ok").stringField("op"))
            assertEquals(EDITOR.name, session.state()?.selected?.identity?.name)
        }
        session.detach()
    }

    @Test(timeout = 20_000)
    fun requestDuringReconnectOnNewRouteWaitsAndSucceeds() = runSessionTest {
        val oldTransport = FakeTransport()
        val listener = RecordingListener()
        val session = newSession(oldTransport, listener, nonceSequence(NONCE_ONE, NONCE_TWO))
        val oldRoute = session.createRoute()
        session.takeover(WORKSPACE, oldRoute)
        val newTransport = FakeTransport()
        val pingStarted = CompletableDeferred<Unit>()
        val pingGate = CompletableDeferred<Unit>()
        newTransport.pingStarted = pingStarted
        newTransport.pingGate = pingGate
        val reconnect = async { session.reconnect(newTransport) }
        pingStarted.await()
        val newBridge = newTransport.bridges.single()

        withTimeout(10_000) {
            hostHandshake(newBridge)
            hostSendRequest(newBridge, 1L, """{"op":"focus-tab","session":"workspace-one:editor"}""")
            pingGate.complete(Unit)
            reconnect.await()
            val reply = hostReadReply(newBridge, 1L)
            assertEquals("focus-tab", reply.objectField("ok").stringField("op"))
            assertEquals(ROUTE_TWO, session.state()?.route)
            assertEquals(EDITOR.name, session.state()?.selected?.identity?.name)
        }
        session.detach()
    }

    @Test
    fun legOutputFailureEmitsOnLegClosedWhileCurrent() = runSessionTest {
        val transport = FakeTransport()
        val listener = RecordingListener()
        val session = newSession(transport, listener, nonceSequence(NONCE_ONE))
        session.takeover(WORKSPACE, session.createRoute())
        val alpha = transport.legs.single { it.identity == ALPHA }
        val failure = IOException("leg vanished")

        alpha.channel.close(failure)

        val closed = withTimeout(5_000) { listener.legClosedEvents.receive() }
        assertEquals(ALPHA.name, closed.first)
        assertSame(failure, closed.second?.rootCause())

        session.detach()
        assertEquals(1, listener.legClosed.size)
    }

    @Test(timeout = 20_000)
    fun routeDeathDuringClaimFailsTakeoverAndCleansAttachment() = runSessionTest {
        val transport = FakeTransport()
        val claimStarted = CompletableDeferred<Unit>()
        val claimGate = CompletableDeferred<Unit>()
        transport.claimStarted = claimStarted
        transport.claimGate = claimGate
        val listener = RecordingListener()
        val session = newSession(transport, listener, nonceSequence(NONCE_ONE))
        val route = session.createRoute()
        val takeover = async { session.takeover(WORKSPACE, route) }
        claimStarted.await()
        val bridge = transport.bridges.single()
        withTimeout(10_000) {
            hostHandshake(bridge)
            bridge.failHostInput()
            bridge.awaitEndpointOutputEof()
            val closed = listener.routeClosedEvents.receive()
            assertEquals(route, closed.first)
            assertTrue(closed.second is IOException)
        }
        claimGate.complete(Unit)

        val error = expectThrows { takeover.await() }

        assertTrue(error is RouteStartException)
        assertEquals(1, listener.routeClosed.size)
        assertNull(session.state())
        assertEquals(1, transport.closeCount)
        assertTrue(transport.legs.all { it.closed })
        assertTrue(bridge.closed)
        assertEquals(0, bridge.awaitExitCalls)
        assertEquals(3, transport.execCommands.count { it.startsWith("'den' 'detach-viewer'") })
        expectIllegalState { session.listWorkspaces() }
    }

    @Test(timeout = 20_000)
    fun routeDeathDuringReconnectAttachFailsAndCleansBothGenerations() = runSessionTest {
        val oldTransport = FakeTransport()
        val listener = RecordingListener()
        val session = newSession(oldTransport, listener, nonceSequence(NONCE_ONE, NONCE_TWO))
        val oldRoute = session.createRoute()
        session.takeover(WORKSPACE, oldRoute)
        val newTransport = FakeTransport()
        val attachStarted = CompletableDeferred<Unit>()
        val attachGate = CompletableDeferred<Unit>()
        newTransport.attachStarted = attachStarted
        newTransport.attachGate = attachGate
        val reconnect = async { session.reconnect(newTransport) }
        attachStarted.await()
        val newBridge = newTransport.bridges.single()
        val oldBridge = oldTransport.bridges.single()
        withTimeout(10_000) {
            hostHandshake(newBridge)
            newBridge.closeHostOutput()
            newBridge.awaitEndpointOutputEof()
            val closed = listener.routeClosedEvents.receive()
            assertEquals(ROUTE_TWO, closed.first)
            assertNull(closed.second)
        }
        attachGate.complete(Unit)

        val error = expectThrows { reconnect.await() }

        assertTrue(error is RouteStartException)
        assertEquals(1, listener.routeClosed.size)
        assertNull(session.state())
        assertEquals(1, oldTransport.closeCount)
        assertEquals(1, newTransport.closeCount)
        assertTrue(oldTransport.legs.all { it.closed })
        assertTrue(newTransport.legs.all { it.closed })
        assertTrue(oldBridge.closed)
        assertTrue(newBridge.closed)
        assertEquals(3, oldTransport.execCommands.count { it.startsWith("'den' 'detach-viewer'") })
        assertEquals(3, newTransport.execCommands.count { it.startsWith("'den' 'detach-viewer'") })
        expectIllegalState { session.listWorkspaces() }
    }

    @Test(timeout = 20_000)
    fun routeDeathAfterTakeoverEmitsRouteClosedOnce() = runSessionTest {
        val transport = FakeTransport()
        val listener = RecordingListener()
        val session = newSession(transport, listener, nonceSequence(NONCE_ONE))
        val route = session.createRoute()
        session.takeover(WORKSPACE, route)
        val bridge = transport.bridges.single()
        withTimeout(10_000) {
            hostHandshake(bridge)
            bridge.failHostInput()
            bridge.awaitEndpointOutputEof()
            val closed = listener.routeClosedEvents.receive()
            assertEquals(route, closed.first)
            assertTrue(closed.second is IOException)
        }
        assertEquals(1, listener.routeClosed.size)
        assertEquals(3, session.state()?.attachedCount)

        session.detach()

        assertEquals(1, listener.routeClosed.size)
    }

    @Test(timeout = 20_000)
    fun wrongWorkspaceCloseOverBridgeRepliesErrWithoutCloseOrCallback() = runSessionTest {
        val transport = FakeTransport()
        val listener = RecordingListener()
        val session = newSession(transport, listener, nonceSequence(NONCE_ONE))
        val route = session.createRoute()
        session.takeover(WORKSPACE, route)
        val bridge = transport.bridges.single()
        withTimeout(10_000) {
            hostHandshake(bridge)
            hostSendRequest(bridge, 1L, """{"op":"close","workspace":"workspace-two"}""")
            val reply = hostReadReply(bridge, 1L)
            assertEquals(ERROR_NOT_FOUND, reply.objectField("err").stringField("code"))

            val focus = hostRequest(bridge, 2L, """{"op":"focus-tab","session":"workspace-one:editor"}""")
            assertEquals("focus-tab", focus.objectField("ok").stringField("op"))
            assertTrue(listener.closeRequests.isEmpty())
            assertEquals(3, session.state()?.attachedCount)
        }
        session.detach()
    }

    @Test(timeout = 20_000)
    fun routeCleanEofExitZeroNotifiesNullError() = runSessionTest {
        val transport = FakeTransport()
        val listener = RecordingListener()
        val session = newSession(transport, listener, nonceSequence(NONCE_ONE))
        val route = session.createRoute()
        session.takeover(WORKSPACE, route)
        val bridge = transport.bridges.single()
        withTimeout(10_000) {
            hostHandshake(bridge)
            bridge.closeHostOutput()
            bridge.awaitEndpointOutputEof()
            val closed = listener.routeClosedEvents.receive()
            assertEquals(route, closed.first)
            assertNull(closed.second)
        }
        assertEquals(1, bridge.awaitExitCalls)

        session.detach()

        assertEquals(1, listener.routeClosed.size)
        assertEquals(1, bridge.awaitExitCalls)
    }

    @Test(timeout = 20_000)
    fun routeCleanEofNonzeroExitNotifiesStatusError() = runSessionTest {
        val transport = FakeTransport()
        val listener = RecordingListener()
        val session = newSession(transport, listener, nonceSequence(NONCE_ONE))
        val route = session.createRoute()
        session.takeover(WORKSPACE, route)
        val bridge = transport.bridges.single()
        bridge.exitCode = 3
        withTimeout(10_000) {
            hostHandshake(bridge)
            bridge.closeHostOutput()
            bridge.awaitEndpointOutputEof()
            val closed = listener.routeClosedEvents.receive()
            assertEquals(route, closed.first)
            assertTrue(closed.second is IOException)
            assertTrue(closed.second?.message.orEmpty().contains("3"))
        }
        assertEquals(1, bridge.awaitExitCalls)

        session.detach()

        assertEquals(1, listener.routeClosed.size)
    }

    @Test(timeout = 20_000)
    fun routeCleanEofAwaitExitFailureNotifiesError() = runSessionTest {
        val transport = FakeTransport()
        val listener = RecordingListener()
        val session = newSession(transport, listener, nonceSequence(NONCE_ONE))
        val route = session.createRoute()
        session.takeover(WORKSPACE, route)
        val bridge = transport.bridges.single()
        val failure = IOException("exit query failed")
        bridge.exitFailure = failure
        withTimeout(10_000) {
            hostHandshake(bridge)
            bridge.closeHostOutput()
            bridge.awaitEndpointOutputEof()
            val closed = listener.routeClosedEvents.receive()
            assertEquals(route, closed.first)
            assertTrue(closed.second is IOException)
            assertEquals("exit query failed", closed.second?.message)
        }
        assertEquals(1, bridge.awaitExitCalls)

        session.detach()

        assertEquals(1, listener.routeClosed.size)
    }

    @Test(timeout = 20_000)
    fun routeCleanEofDuringClaimFailsActivationWithExitStatusCause() = runSessionTest {
        val transport = FakeTransport()
        val claimStarted = CompletableDeferred<Unit>()
        val claimGate = CompletableDeferred<Unit>()
        transport.claimStarted = claimStarted
        transport.claimGate = claimGate
        val listener = RecordingListener()
        val session = newSession(transport, listener, nonceSequence(NONCE_ONE))
        val route = session.createRoute()
        val takeover = async { session.takeover(WORKSPACE, route) }
        claimStarted.await()
        val bridge = transport.bridges.single()
        bridge.exitCode = 7
        withTimeout(10_000) {
            hostHandshake(bridge)
            bridge.closeHostOutput()
            bridge.awaitEndpointOutputEof()
            val closed = listener.routeClosedEvents.receive()
            assertEquals(route, closed.first)
            assertTrue(closed.second is IOException)
            assertTrue(closed.second?.message.orEmpty().contains("7"))
        }
        claimGate.complete(Unit)

        val error = expectThrows { takeover.await() }

        assertTrue(error is RouteStartException)
        assertTrue(error.cause is IOException)
        assertTrue(error.cause?.message.orEmpty().contains("7"))
        assertEquals(1, bridge.awaitExitCalls)
        assertEquals(1, listener.routeClosed.size)
        assertNull(session.state())
        assertEquals(1, transport.closeCount)
        assertTrue(transport.legs.all { it.closed })
    }

    @Test
    fun takeoverMissingAttachReadyClosesSessionWithoutLeak() = runSessionTest {
        val transport = FakeTransport()
        transport.pingText = PING_WITHOUT_READY
        val listener = RecordingListener()
        val session = newSession(transport, listener, nonceSequence(NONCE_ONE))
        val route = session.createRoute()

        val error = expectThrows { session.takeover(WORKSPACE, route) }

        assertTrue(error is IllegalStateException)
        assertTrue(error.message.orEmpty().contains("attach-ready"))
        assertNull(session.state())
        assertEquals(1, transport.closeCount)
        assertTrue(transport.bridges.single().closed)
        assertTrue(transport.attachCommands.isEmpty())
        assertTrue(transport.legs.isEmpty())
        assertEquals(0, transport.execCommands.count { it == DenCommand.focus(WORKSPACE) })
        assertEquals(0, transport.execCommands.count { it == DenCommand.claim(WORKSPACE) })
        assertTrue(listener.routeClosed.isEmpty())
        expectIllegalState { session.listWorkspaces() }
        expectIllegalState { session.createRoute() }
    }

    @Test
    fun takeoverSnapshotExecFailureClosesSessionWithoutLeak() = runSessionTest {
        val transport = FakeTransport()
        transport.failExec = DenCommand.list()
        val listener = RecordingListener()
        val session = newSession(transport, listener, nonceSequence(NONCE_ONE))
        val route = session.createRoute()

        val error = expectThrows { session.takeover(WORKSPACE, route) }

        assertTrue(error is IOException)
        assertEquals("exec failure", error.message)
        assertNull(session.state())
        assertEquals(1, transport.closeCount)
        assertTrue(transport.bridges.single().closed)
        assertTrue(transport.attachCommands.isEmpty())
        assertTrue(transport.legs.isEmpty())
        assertEquals(0, transport.execCommands.count { it == DenCommand.focus(WORKSPACE) })
        assertEquals(0, transport.execCommands.count { it == DenCommand.claim(WORKSPACE) })
        assertTrue(listener.routeClosed.isEmpty())
        expectIllegalState { session.listWorkspaces() }
        expectIllegalState { session.createRoute() }
    }

    @Test(timeout = 20_000)
    fun oldRouteDeathDuringFailedReconnectNotifiesAfterRestore() = runSessionTest {
        val oldTransport = FakeTransport()
        val listener = RecordingListener()
        val session = newSession(oldTransport, listener, nonceSequence(NONCE_ONE, NONCE_TWO))
        val oldRoute = session.createRoute()
        session.takeover(WORKSPACE, oldRoute)
        val oldBridge = oldTransport.bridges.single()
        val newTransport = FakeTransport(rowsText = ROWS.replace("\"pid\":1234", "\"pid\":9999"))
        val pingStarted = CompletableDeferred<Unit>()
        val pingGate = CompletableDeferred<Unit>()
        newTransport.pingStarted = pingStarted
        newTransport.pingGate = pingGate
        val reconnect = async { session.reconnect(newTransport) }
        pingStarted.await()
        withTimeout(10_000) {
            hostHandshake(oldBridge)
            oldBridge.closeHostOutput()
            oldBridge.awaitEndpointOutputEof()
        }
        pingGate.complete(Unit)

        val error = expectIllegalArgument { reconnect.await() }

        assertTrue(error.message.orEmpty().contains("identity changed"))
        val closed = withTimeout(5_000) { listener.routeClosedEvents.receive() }
        assertEquals(oldRoute, closed.first)
        assertNull(closed.second)
        assertEquals(1, listener.routeClosed.size)
        assertEquals(oldRoute, session.state()?.route)
        assertEquals(3, session.state()?.attachedCount)
        assertEquals(0, oldTransport.closeCount)
        assertEquals(1, newTransport.closeCount)
    }

    @Test(timeout = 20_000)
    fun oldRouteDeathDuringSuccessfulReconnectStaysSilent() = runSessionTest {
        val oldTransport = FakeTransport()
        val listener = RecordingListener()
        val session = newSession(oldTransport, listener, nonceSequence(NONCE_ONE, NONCE_TWO))
        val oldRoute = session.createRoute()
        session.takeover(WORKSPACE, oldRoute)
        val oldBridge = oldTransport.bridges.single()
        val newTransport = FakeTransport()
        val pingStarted = CompletableDeferred<Unit>()
        val pingGate = CompletableDeferred<Unit>()
        newTransport.pingStarted = pingStarted
        newTransport.pingGate = pingGate
        val reconnect = async { session.reconnect(newTransport) }
        pingStarted.await()
        withTimeout(10_000) {
            hostHandshake(oldBridge)
            oldBridge.closeHostOutput()
            oldBridge.awaitEndpointOutputEof()
        }
        pingGate.complete(Unit)

        val state = reconnect.await()

        assertEquals(ROUTE_TWO, state.route)
        assertTrue(listener.routeClosed.isEmpty())
        assertTrue(oldBridge.closed)

        session.detach()

        assertTrue(listener.routeClosed.isEmpty())
    }

    @Test(timeout = 20_000)
    fun oldRouteServesRequestsAfterFailedReconnectRestore() = runSessionTest {
        val oldTransport = FakeTransport()
        val listener = RecordingListener()
        val session = newSession(oldTransport, listener, nonceSequence(NONCE_ONE, NONCE_TWO))
        val oldRoute = session.createRoute()
        session.takeover(WORKSPACE, oldRoute)
        val oldBridge = oldTransport.bridges.single()
        val newTransport = FakeTransport(rowsText = ROWS.replace("\"pid\":1234", "\"pid\":9999"))

        val error = expectIllegalArgument { session.reconnect(newTransport) }

        assertTrue(error.message.orEmpty().contains("identity changed"))
        withTimeout(10_000) {
            hostHandshake(oldBridge)
            val reply = hostRequest(oldBridge, 1L, """{"op":"focus-tab","session":"workspace-one:editor"}""")
            assertEquals("focus-tab", reply.objectField("ok").stringField("op"))
            assertEquals(EDITOR.name, session.state()?.selected?.identity?.name)
        }
        assertTrue(listener.routeClosed.isEmpty())
        session.detach()
    }

    @Test(timeout = 20_000)
    fun ensureTabClaimedByOtherMapsErrorAndPreservesAttachment() = runSessionTest {
        val transport = FakeTransport()
        val listener = RecordingListener()
        val session = newSession(transport, listener, nonceSequence(NONCE_ONE))
        val route = session.createRoute()
        session.takeover(WORKSPACE, route)
        val bridge = transport.bridges.single()
        addLateTab(transport)
        transport.claimedByOtherAttach = LATE.name
        withTimeout(10_000) {
            hostHandshake(bridge)
            val reply = hostRequest(
                bridge,
                1L,
                """{"op":"ensure-tab","workspace":"workspace-one","session":"workspace-one:late"}""",
            )

            assertEquals(ERROR_CLAIMED_BY_OTHER, reply.objectField("err").stringField("code"))
            assertEquals(3, session.state()?.attachedCount)
            assertEquals(3, transport.legs.size)
            assertTrue(transport.legs.all { !it.closed })
            assertEquals(0, transport.closeCount)
            assertEquals(1, transport.execCommands.count { it == DenCommand.detachViewer(LATE.name, route) })
            assertEquals(0, transport.execCommands.count { it == DenCommand.detachViewer(ROOT.name, route) })
        }
        session.detach()
    }

    @Test(timeout = 20_000)
    fun ensureTabAttachFailureOverBridgeReturnsErrorWithoutDrainLeak() = runSessionTest {
        val transport = FakeTransport()
        val listener = RecordingListener()
        val session = newSession(transport, listener, nonceSequence(NONCE_ONE))
        val route = session.createRoute()
        session.takeover(WORKSPACE, route)
        val bridge = transport.bridges.single()
        addLateTab(transport)
        transport.failAttach = LATE.name
        withTimeout(10_000) {
            hostHandshake(bridge)
            val reply = hostRequest(
                bridge,
                1L,
                """{"op":"ensure-tab","workspace":"workspace-one","session":"workspace-one:late"}""",
            )

            assertEquals(ERROR_IO, reply.objectField("err").stringField("code"))
            assertEquals(3, session.state()?.attachedCount)
            assertEquals(3, transport.legs.size)
            assertTrue(transport.legs.all { !it.closed })
            assertEquals(0, transport.closeCount)
            assertEquals(1, transport.execCommands.count { it == DenCommand.detachViewer(LATE.name, route) })
        }
        session.detach()
    }

    @Test
    fun takeoverAttachFailureStopsRouteAndClosesSession() = runSessionTest {
        val transport = FakeTransport()
        transport.failAttach = ALPHA.name
        val session = newSession(transport, RecordingListener(), nonceSequence(NONCE_ONE))
        val route = session.createRoute()

        val error = expectThrows { session.takeover(WORKSPACE, route) }

        assertTrue(error is IOException)
        assertEquals("attach failure", error.message)
        assertTrue(transport.bridges.single().closed)
        assertEquals(1, transport.closeCount)
        assertNull(session.state())
        assertEquals(1, transport.execCommands.count { it == DenCommand.focus(WORKSPACE) })
        expectIllegalState { session.listWorkspaces() }
        expectIllegalState { session.createRoute() }
    }

    @Test(timeout = 20_000)
    fun namedWriteInputKeepsBytesOnTargetLegAfterHostFocusChange() = runSessionTest {
        val transport = FakeTransport()
        val listener = RecordingListener()
        val session = newSession(transport, listener, nonceSequence(NONCE_ONE))
        val route = session.createRoute()
        session.takeover(WORKSPACE, route)
        val bridge = transport.bridges.single()
        val root = transport.legs.single { it.identity == ROOT }
        val alpha = transport.legs.single { it.identity == ALPHA }
        val editor = transport.legs.single { it.identity == EDITOR }
        session.select(ALPHA.name)

        withTimeout(10_000) {
            hostHandshake(bridge)
            val focus = hostRequest(bridge, 1L, """{"op":"focus-tab","session":"workspace-one:editor"}""")
            assertEquals("focus-tab", focus.objectField("ok").stringField("op"))
            assertEquals(EDITOR.name, session.state()?.selected?.identity?.name)
        }

        session.writeInput(ALPHA.name, byteArrayOf(1, 2, 3))

        assertEquals(1, alpha.inputs.size)
        assertTrue(alpha.inputs.single().contentEquals(byteArrayOf(1, 2, 3)))
        assertTrue(editor.inputs.isEmpty())
        assertTrue(root.inputs.isEmpty())
        assertEquals(EDITOR.name, session.state()?.selected?.identity?.name)

        session.writeInput(EDITOR.name, byteArrayOf(4))

        assertEquals(1, editor.inputs.size)
        assertTrue(editor.inputs.single().contentEquals(byteArrayOf(4)))
        assertEquals(1, alpha.inputs.size)

        session.detach()
    }

    @Test
    fun namedWriteInputRejectsUnknownLegAndClosedSession() = runSessionTest {
        val transport = FakeTransport()
        val session = newSession(transport, RecordingListener(), nonceSequence(NONCE_ONE))

        expectIllegalState { session.writeInput(ALPHA.name, byteArrayOf(1)) }

        session.takeover(WORKSPACE, session.createRoute())
        expectIllegalArgument { session.writeInput("workspace-one:ghost", byteArrayOf(1)) }
        assertTrue(transport.legs.all { it.inputs.isEmpty() })

        session.detach()

        expectIllegalState { session.writeInput(ALPHA.name, byteArrayOf(1)) }
    }

    @Test(timeout = 20_000)
    fun hostFocusTabFiresStateChangedWithFreshSelection() = runSessionTest {
        val transport = FakeTransport()
        val listener = RecordingListener()
        val session = newSession(transport, listener, nonceSequence(NONCE_ONE))
        val route = session.createRoute()
        session.takeover(WORKSPACE, route)
        val bridge = transport.bridges.single()

        withTimeout(10_000) {
            hostHandshake(bridge)
            val reply = hostRequest(bridge, 1L, """{"op":"focus-tab","session":"workspace-one:editor"}""")
            assertEquals("focus-tab", reply.objectField("ok").stringField("op"))
            val changed = listener.stateChangedEvents.receive()
            assertEquals(route, changed.route)
            assertEquals(EDITOR.name, changed.selected.identity.name)
            assertEquals(3, changed.attachedCount)
            assertEquals(
                listOf(ROOT.name, ALPHA.name, EDITOR.name),
                changed.plan.renderTabs.map { it.identity.name },
            )
            assertEquals(EDITOR.name, session.state()?.selected?.identity?.name)
        }
        assertEquals(1, listener.stateChanged.size)

        session.detach()

        assertEquals(1, listener.stateChanged.size)
    }

    @Test(timeout = 20_000)
    fun hostEnsureTabFiresStateChangedWithNewLegVisibleAndDrained() = runSessionTest {
        val transport = FakeTransport()
        val listener = RecordingListener()
        val session = newSession(transport, listener, nonceSequence(NONCE_ONE))
        val route = session.createRoute()
        session.takeover(WORKSPACE, route)
        val bridge = transport.bridges.single()
        addLateTab(transport)
        transport.eagerOutputFor = LATE.name
        transport.eagerOutput = byteArrayOf(7, 8, 9)

        withTimeout(10_000) {
            hostHandshake(bridge)
            val reply = hostRequest(
                bridge,
                1L,
                """{"op":"ensure-tab","workspace":"workspace-one","session":"workspace-one:late"}""",
            )
            assertEquals("ensure-tab", reply.objectField("ok").stringField("op"))
            val changed = listener.stateChangedEvents.receive()
            assertEquals(route, changed.route)
            assertEquals(LATE.name, changed.selected.identity.name)
            assertEquals(4, changed.attachedCount)
            assertEquals(
                listOf(ROOT.name, ALPHA.name, EDITOR.name, LATE.name),
                changed.plan.renderTabs.map { it.identity.name },
            )
            val output = listener.outputs.receive()
            assertEquals(LATE.name, output.first)
            assertTrue(output.second.contentEquals(byteArrayOf(7, 8, 9)))
            assertEquals(2, listener.legsReady.size)
            assertEquals(
                listOf("ready", "reset:${LATE.name}", "output:${LATE.name}"),
                listener.terminalEvents.takeLast(3),
            )
        }
        assertEquals(1, listener.stateChanged.size)

        session.detach()
    }

    @Test
    fun handlerFiresStateChangedOnlyForRealMutations() = runBlocking {
        val transport = FakeTransport()
        val controller = attachedController(transport)
        val listener = RecordingListener()
        val handler = ClientRequestHandler({ true }, controller, listener)

        val focus = handler.handle(requestJson("""{"op":"focus-tab","session":"workspace-one:editor"}"""))
        assertEquals("focus-tab", focus.objectField("ok").stringField("op"))
        assertEquals(1, listener.stateChanged.size)
        assertEquals(EDITOR.name, listener.stateChanged.single().selected.identity.name)
        assertEquals(ROUTE_ONE, listener.stateChanged.single().route)

        val open = handler.handle(
            requestJson(
                """{"op":"open-workspace","workspace":"workspace-one","members":["workspace-one","workspace-one:alpha","workspace-one:editor"],"from":"workspace-one:alpha"}""",
            ),
        )
        assertEquals("open-workspace", open.objectField("ok").stringField("op"))
        assertEquals(2, listener.stateChanged.size)
        assertEquals(ALPHA.name, listener.stateChanged.last().selected.identity.name)

        val openWithoutFrom = handler.handle(
            requestJson(
                """{"op":"open-workspace","workspace":"workspace-one","members":["workspace-one","workspace-one:alpha","workspace-one:editor"]}""",
            ),
        )
        assertEquals("open-workspace", openWithoutFrom.objectField("ok").stringField("op"))
        assertEquals(2, listener.stateChanged.size)

        val ensure = handler.handle(
            requestJson("""{"op":"ensure-tab","workspace":"workspace-one","session":"workspace-one:editor"}"""),
        )
        assertEquals("ensure-tab", ensure.objectField("ok").stringField("op"))
        assertEquals(3, listener.stateChanged.size)
        assertEquals(EDITOR.name, listener.stateChanged.last().selected.identity.name)

        val missingFocus = handler.handle(requestJson("""{"op":"focus-tab","session":"workspace-one:ghost"}"""))
        assertEquals(ERROR_NOT_FOUND, missingFocus.objectField("err").stringField("code"))
        val missingEnsure = handler.handle(
            requestJson("""{"op":"ensure-tab","workspace":"workspace-one","session":"workspace-one:ghost"}"""),
        )
        assertEquals(ERROR_UNSUPPORTED, missingEnsure.objectField("err").stringField("code"))
        assertEquals(3, listener.stateChanged.size)
    }
}
