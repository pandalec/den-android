package de.pandale.den.android.ssh

import de.pandale.den.android.client.DenClientSession
import de.pandale.den.android.client.DenClientSessionListener
import de.pandale.den.android.client.RouteBridge
import de.pandale.den.android.client.RouteBridgeTransport
import de.pandale.den.android.core.AttachLeg
import de.pandale.den.android.core.ClientRequest
import de.pandale.den.android.core.ClientRequestParser
import de.pandale.den.android.core.CommandResult
import de.pandale.den.android.core.DenCommand
import de.pandale.den.android.core.Frame
import de.pandale.den.android.core.FrameType
import de.pandale.den.android.core.RouteBridgeCodec
import de.pandale.den.android.core.SessionIdentity
import de.pandale.den.android.core.ShellQuote
import de.pandale.den.android.core.ViewerRoute
import de.pandale.den.android.core.WorkspaceAttach
import de.pandale.den.android.core.WorkspaceController
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.connectbot.sshlib.PublicKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val CLOSE_CLIENT = """
    import socket,sys
    s=socket.socket(socket.AF_UNIX,socket.SOCK_STREAM)
    s.settimeout(10)
    s.connect(sys.argv[1])
    s.sendall(sys.argv[2].encode()+b"\n")
    r=bytearray()
    while True:
        c=s.recv(65536)
        if not c: break
        r.extend(c)
    sys.stdout.buffer.write(r)
    sys.stdout.buffer.flush()
    s.close()
""".trimIndent()

class DenWorkspaceIntegrationTest {
    @Test
    fun takeoverSelectAndDetachPreserveExistingIdentities() = runBlocking {
        val workspace = "android-contract-one"
        val tabs = listOf("alpha", "editor")
        val transport = newTransport()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val listener = WorkspaceSessionListener()
        val session = DenClientSession(transport, scope, listener)
        var route: ViewerRoute? = null
        try {
            createWorkspace(workspace, tabs)
            val before = awaitWorkspace(workspace, tabs.size + 1) { session.listWorkspaces() }
            val currentRoute = session.createRoute()
            route = currentRoute
            val state = withTimeout(60_000) { session.takeover(workspace, currentRoute) }
            assertEquals(currentRoute, state.route)
            assertEquals(before.legs, state.plan.legs)
            assertEquals(tabs.size + 1, state.legs.size)
            assertEquals(before.legs.toSet(), state.legs.map { leg -> leg.identity }.toSet())
            val commandCount = transport.commands.size
            session.select("$workspace:editor")
            assertEquals(commandCount, transport.commands.size)
            assertEquals("$workspace:editor", session.state()?.selected?.identity?.name)
            session.detach()
            assertNull(session.state())
            assertEquals(before.legs, readWorkspace(workspace, tabs.size + 1).legs)
            assertTrue(listener.closeRequests.isEmpty())
            assertTrue(listener.routeClosed.isEmpty())
            assertNoCreation(transport)
        } finally {
            try {
                session.detach()
            } catch (_: Throwable) {
            }
            try {
                transport.close()
            } catch (_: Throwable) {
            }
            scope.cancel()
            val current = route
            if (current != null) {
                try {
                    cleanupRoute(current)
                } catch (_: Throwable) {
                }
            }
            try {
                cleanupWorkspace(workspace, tabs)
            } catch (_: Throwable) {
            }
        }
    }

    @Test
    fun reconnectAfterClaimBackClaimsOnceAndCleansLegacyRoutes() = runBlocking {
        val workspace = "android-contract-two"
        val tabs = listOf("alpha", "editor")
        val legNames = listOf(workspace, "$workspace:alpha", "$workspace:editor")
        val first = newTransport()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val listener = WorkspaceSessionListener()
        val session = DenClientSession(first, scope, listener)
        var second: WorkspaceSessionTransport? = null
        var firstRoute: ViewerRoute? = null
        var secondRoute: ViewerRoute? = null
        try {
            createWorkspace(workspace, tabs)
            val before = awaitWorkspace(workspace, tabs.size + 1) { session.listWorkspaces() }
            val routeA = session.createRoute()
            firstRoute = routeA
            val attached = withTimeout(60_000) { session.takeover(workspace, routeA) }
            assertEquals(before.legs, attached.plan.legs)
            assertClaimBack(workspace, listener, legNames)
            val fresh = newTransport()
            second = fresh

            val state = withTimeout(60_000) { session.reconnect(fresh) }
            secondRoute = state.route

            assertTrue(state.route.path != routeA.path)
            assertEquals(1, fresh.commands.count { command -> command == DenCommand.claim(workspace) })
            assertEquals(before.legs, state.plan.legs)
            assertEquals(tabs.size + 1, state.legs.size)
            assertEquals(
                listOf("$workspace:editor", "$workspace:alpha", workspace).map { name ->
                    DenCommand.detachViewer(name, routeA)
                },
                first.commands.takeLast(3),
            )
            assertEquals(listOf(workspace), listener.closeRequests)
            assertEquals(legNames.size, listener.legClosed.size)

            session.detach()
            assertNull(session.state())
            assertEquals(before.legs, readWorkspace(workspace, tabs.size + 1).legs)
            assertNoCreation(first)
            assertNoCreation(fresh)
        } finally {
            try {
                session.detach()
            } catch (_: Throwable) {
            }
            try {
                first.close()
            } catch (_: Throwable) {
            }
            try {
                second?.close()
            } catch (_: Throwable) {
            }
            scope.cancel()
            for (current in listOf(firstRoute, secondRoute)) {
                if (current != null) {
                    try {
                        cleanupRoute(current)
                    } catch (_: Throwable) {
                    }
                }
            }
            try {
                cleanupWorkspace(workspace, tabs)
            } catch (_: Throwable) {
            }
        }
    }

    @Test
    fun reconnectAfterDroppedOldTransportClaimsOnceAndPreservesIdentities() = runBlocking {
        val workspace = "android-contract-three"
        val tabs = listOf("alpha", "editor")
        val legNames = listOf(workspace, "$workspace:alpha", "$workspace:editor")
        val first = newTransport()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val listener = WorkspaceSessionListener()
        val session = DenClientSession(first, scope, listener)
        var second: WorkspaceSessionTransport? = null
        var firstRoute: ViewerRoute? = null
        var secondRoute: ViewerRoute? = null
        try {
            createWorkspace(workspace, tabs)
            val before = awaitWorkspace(workspace, tabs.size + 1) { session.listWorkspaces() }
            val routeA = session.createRoute()
            firstRoute = routeA
            val attached = withTimeout(60_000) { session.takeover(workspace, routeA) }
            assertEquals(before.legs, attached.plan.legs)
            assertClaimBack(workspace, listener, legNames)
            first.close()
            val fresh = newTransport()
            second = fresh

            val state = withTimeout(60_000) { session.reconnect(fresh) }
            secondRoute = state.route

            assertTrue(state.route.path != routeA.path)
            assertEquals(1, fresh.commands.count { command -> command == DenCommand.claim(workspace) })
            assertEquals(before.legs, state.plan.legs)
            assertEquals(tabs.size + 1, state.legs.size)
            assertEquals(legNames.size, listener.legClosed.size)

            session.detach()
            assertNull(session.state())
            assertEquals(before.legs, readWorkspace(workspace, tabs.size + 1).legs)
            assertNoCreation(fresh)
        } finally {
            try {
                session.detach()
            } catch (_: Throwable) {
            }
            try {
                first.close()
            } catch (_: Throwable) {
            }
            try {
                second?.close()
            } catch (_: Throwable) {
            }
            scope.cancel()
            for (current in listOf(firstRoute, secondRoute)) {
                if (current != null) {
                    try {
                        cleanupRoute(current)
                    } catch (_: Throwable) {
                    }
                }
            }
            try {
                cleanupWorkspace(workspace, tabs)
            } catch (_: Throwable) {
            }
        }
    }

    @Test
    fun closeRequestFlushesReplyAndAppCloseBeforeDetachCallback() = runBlocking {
        val workspace = "android-contract-four"
        val tabs = listOf("alpha", "editor")
        val transport = newTransport(observeBridges = true)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val listener = WorkspaceSessionListener { transport.bridges.lastOrNull()?.snapshot() }
        val session = DenClientSession(transport, scope, listener)
        var route: ViewerRoute? = null
        var client: Deferred<String>? = null
        try {
            createWorkspace(workspace, tabs)
            val before = awaitWorkspace(workspace, tabs.size + 1) { session.listWorkspaces() }
            val currentRoute = session.createRoute()
            route = currentRoute
            val state = withTimeout(60_000) { session.takeover(workspace, currentRoute) }
            assertEquals(before.legs, state.plan.legs)
            val request = ClientRequestParser.encode(ClientRequest.Close(workspace)).toString()
            val running = async { sendRouteRequest(currentRoute, request) }
            client = running
            val received = withTimeout(30_000) { running.await() }
            assertTrue(received.endsWith("\n"))
            assertEquals(1, received.count { char -> char == '\n' })
            val reply = Json.parseToJsonElement(received.trim()) as JsonObject
            assertEquals("close", reply.objectField("ok").stringField("op"))
            assertEquals(workspace, reply.objectField("ok").stringField("workspace"))
            listener.awaitCloseRequest(workspace)
            assertEquals(listOf(workspace), listener.closeRequests)
            val snapshot = listener.closeSnapshots.single()
            val frames = parseFrames(snapshot)
            assertTrue(frames.none { frame -> frame.type == FrameType.ERROR })
            val replyBytes = received.toByteArray(Charsets.UTF_8)
            val dataIndex = frames.indexOfFirst { frame ->
                frame.type == FrameType.DATA && frame.payload.contentEquals(replyBytes)
            }
            assertTrue("missing reply DATA frame in $frames", dataIndex >= 0)
            val connectionId = frames[dataIndex].connectionId
            val closeIndex = frames.indexOfFirst { frame ->
                frame.type == FrameType.CLOSE && frame.connectionId == connectionId
            }
            assertTrue("missing app CLOSE frame in $frames", closeIndex > dataIndex)
            val listed = awaitWorkspace(workspace, tabs.size + 1) { session.listWorkspaces() }
            assertEquals(before.legs, listed.legs)
            assertEquals(before.legs, session.state()?.plan?.legs)
            assertTrue(listener.routeClosed.isEmpty())

            session.detach()
            assertNull(session.state())
            assertEquals(before.legs, readWorkspace(workspace, tabs.size + 1).legs)
            assertNoCreation(transport)
        } finally {
            try {
                client?.cancel()
            } catch (_: Throwable) {
            }
            try {
                session.detach()
            } catch (_: Throwable) {
            }
            try {
                transport.close()
            } catch (_: Throwable) {
            }
            scope.cancel()
            val current = route
            if (current != null) {
                try {
                    cleanupRoute(current)
                } catch (_: Throwable) {
                }
            }
            try {
                cleanupWorkspace(workspace, tabs)
            } catch (_: Throwable) {
            }
        }
    }

    @Test(timeout = 180_000)
    fun fzfPickerCreatesWorkspaceAndAcceptsInput() = runBlocking {
        val transport = newTransport()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val listener = WorkspaceSessionListener()
        val session = DenClientSession(transport, scope, listener)
        var route: ViewerRoute? = null
        var directory: String? = null
        val createdNames = mutableListOf<String>()
        fun outputText(sessionName: String): String = listener.outputs
            .filter { event -> event.first == sessionName }
            .joinToString("") { event -> event.second.toString(Charsets.UTF_8) }
        try {
            val home = transport.exec(
                ShellQuote.command(listOf("sh", "-c", "printf '%s' \"${'$'}HOME\"")),
            ).requireSuccess().stdout
            val unique = "den-android-fzf-${System.nanoTime()}"
            val createdDirectory = "$home/$unique"
            directory = createdDirectory
            transport.exec(ShellQuote.command(listOf("mkdir", "-p", createdDirectory))).requireSuccess()
            withTimeout(45_000) {
                while (true) {
                    val dirs = transport.exec(ShellQuote.command(listOf("den", "dirs", "--json")))
                        .requireSuccess().stdout
                    if (dirs.contains(createdDirectory)) {
                        return@withTimeout
                    }
                    delay(500)
                }
                throw IllegalStateException("unreachable")
            }

            val currentRoute = session.createRoute()
            route = currentRoute
            val pickerState = withTimeout(60_000) { session.openWorkspacePicker(currentRoute) }
            val picker = pickerState.plan.workspace
            createdNames += picker
            withTimeout(20_000) {
                while (outputText(picker).isEmpty()) {
                    delay(50)
                }
            }
            session.writeInput(unique.toByteArray())
            delay(1_000)
            session.writeInput("\r".toByteArray())

            val attached = withTimeout(60_000) {
                while (true) {
                    val current = session.state()
                    if (current != null && current.plan.workspace != picker) {
                        return@withTimeout current
                    }
                    delay(100)
                }
                throw IllegalStateException("unreachable")
            }
            createdNames += attached.plan.legs.map { identity -> identity.name }
            assertTrue(attached.plan.legs.isNotEmpty())
            assertTrue(transport.commands.any { command -> command.contains("attach-session") })
            assertTrue(session.resize(80, 24, 800, 600))

            val selected = attached.selected.identity.name
            session.writeInput(byteArrayOf(27))
            session.writeInput(":!echo fzf-''ok\r".toByteArray())
            val inputDeadline = System.currentTimeMillis() + 20_000
            while (!outputText(selected).contains("fzf-ok")) {
                if (System.currentTimeMillis() >= inputDeadline) {
                    throw AssertionError("missing fzf-ok in terminal output: ${outputText(selected)}")
                }
                delay(50)
            }
            assertTrue(listener.routeClosed.isEmpty())
        } finally {
            try {
                session.detach()
            } catch (_: Throwable) {
            }
            try {
                transport.close()
            } catch (_: Throwable) {
            }
            scope.cancel()
            val cleanup = newTransport()
            try {
                if (createdNames.isNotEmpty()) {
                    cleanup.exec(
                        ShellQuote.command(listOf("zmx", "kill") + createdNames + listOf("--force")),
                    )
                }
                val currentRoute = route
                if (currentRoute != null) {
                    cleanup.exec(ShellQuote.command(listOf("rm", "-f", currentRoute.path)))
                }
                val currentDirectory = directory
                if (currentDirectory != null) {
                    cleanup.exec(ShellQuote.command(listOf("rm", "-r", "-f", "--", currentDirectory)))
                }
            } finally {
                cleanup.close()
            }
        }
    }

    private suspend fun assertClaimBack(
        workspace: String,
        listener: WorkspaceSessionListener,
        legNames: List<String>,
    ) {
        val transport = newTransport()
        try {
            val focus = transport.exec(DenCommand.focus(workspace))
            assertEquals(2, focus.exitCode)
            assertTrue(focus.stderr.contains("the screen that shows this session did not answer"))
        } finally {
            transport.close()
        }
        listener.awaitCloseRequest(workspace)
        listener.awaitLegClosed(legNames.size)
        assertEquals(listOf(workspace), listener.closeRequests)
        assertEquals(legNames.toSet(), listener.legClosed.map { event -> event.first }.toSet())
        assertTrue(listener.legClosed.all { event -> event.second is SshTransportException })
    }

    private suspend fun sendRouteRequest(route: ViewerRoute, request: String): String {
        val transport = newTransport()
        try {
            val result = withTimeout(30_000) {
                transport.exec(
                    ShellQuote.command(listOf("python3", "-c", CLOSE_CLIENT, route.path, request)),
                )
            }
            result.requireSuccess()
            assertTrue(result.stderr.isEmpty())
            return result.stdout
        } finally {
            transport.close()
        }
    }

    private fun parseFrames(snapshot: ByteArray): List<Frame> {
        val input = ByteArrayInputStream(snapshot)
        assertTrue(RouteBridgeCodec.readMagic(input))
        val frames = mutableListOf<Frame>()
        while (true) {
            val frame = try {
                RouteBridgeCodec.readFrame(input)
            } catch (_: EOFException) {
                null
            } ?: break
            frames += frame
        }
        return frames
    }

    private suspend fun awaitWorkspace(
        workspace: String,
        legCount: Int,
        list: suspend () -> List<WorkspaceAttach>,
    ): WorkspaceAttach = withTimeout(15_000) {
        while (true) {
            val plan = list().firstOrNull { candidate -> candidate.workspace == workspace }
            if (plan != null && plan.legs.size == legCount) {
                return@withTimeout plan
            }
            delay(100)
        }
        throw IllegalStateException("unreachable")
    }

    private suspend fun readWorkspace(workspace: String, legCount: Int): WorkspaceAttach {
        val transport = newTransport()
        try {
            val controller = WorkspaceController(transport)
            return awaitWorkspace(workspace, legCount) { controller.listWorkspaces() }
        } finally {
            transport.close()
        }
    }

    private suspend fun createWorkspace(workspace: String, tabs: List<String>) {
        val transport = newTransport()
        try {
            val names = listOf(workspace) + tabs.map { tab -> "$workspace:$tab" }
            transport.exec(ShellQuote.command(listOf("zmx", "kill") + names + "--force"))
            for (name in names) {
                transport.exec(ShellQuote.command(listOf("zmx", "run", name, "-d", "sleep", "300")))
                    .requireSuccess()
            }
            transport.exec(ShellQuote.command(listOf("zmx", "set", workspace, "kind=workspace")))
                .requireSuccess()
            for (tab in tabs) {
                transport.exec(
                    ShellQuote.command(
                        listOf(
                            "zmx",
                            "set",
                            "$workspace:$tab",
                            "kind=tab",
                            "workspace=$workspace",
                            "tab=$tab",
                        ),
                    ),
                ).requireSuccess()
            }
        } finally {
            transport.close()
        }
    }

    private suspend fun cleanupWorkspace(workspace: String, tabs: List<String>) {
        val transport = newTransport()
        try {
            val names = listOf(workspace) + tabs.map { tab -> "$workspace:$tab" }
            transport.exec(ShellQuote.command(listOf("zmx", "kill") + names + "--force"))
        } finally {
            transport.close()
        }
    }

    private suspend fun cleanupRoute(route: ViewerRoute) {
        val transport = newTransport()
        try {
            transport.exec(ShellQuote.command(listOf("rm", "-f", route.path)))
        } finally {
            transport.close()
        }
    }

    private fun assertNoCreation(transport: WorkspaceSessionTransport) {
        assertTrue(
            transport.commands.none { command ->
                command.contains("zmx run") ||
                    command.contains("zmx set") ||
                    command.contains("zmx kill")
            },
        )
    }

    private suspend fun newTransport(observeBridges: Boolean = false): WorkspaceSessionTransport {
        val delegate = CbsshWorkspaceTransport.connect(config())
        return WorkspaceSessionTransport(delegate, commandPrefix(), observeBridges)
    }

    private fun commandPrefix(): String {
        val runtime = required("DEN_SSH_TEST_RUNTIME")
        val bin = required("DEN_SSH_TEST_BIN")
        return ShellQuote.command(
            listOf(
                "env",
                "PATH=$bin:/usr/local/bin:/usr/bin:/bin",
                "XDG_RUNTIME_DIR=$runtime",
                "ZMX_DIR=$runtime/zmx",
                "XDG_CONFIG_HOME=$runtime/config",
                "XDG_STATE_HOME=$runtime/state",
                "XDG_CACHE_HOME=$runtime/cache",
            ),
        ) + " "
    }

    private fun config(): DenSshConfig {
        return DenSshConfig(
            host = required("DEN_SSH_TEST_HOST"),
            username = required("DEN_SSH_TEST_USERNAME"),
            privateKeyData = File(required("DEN_SSH_TEST_KEY")).readText(),
            hostKey = PublicKey(
                required("DEN_SSH_TEST_HOST_KEY_TYPE"),
                Base64.getDecoder().decode(required("DEN_SSH_TEST_HOST_KEY")),
            ),
            port = System.getenv("DEN_SSH_TEST_PORT")?.toInt() ?: 22,
            passphrase = System.getenv("DEN_SSH_TEST_PASSPHRASE")?.takeIf { it.isNotEmpty() },
        )
    }

    private fun required(name: String): String {
        return System.getenv(name)?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("missing $name")
    }
}

private class WorkspaceSessionTransport(
    private val delegate: CbsshWorkspaceTransport,
    private val prefix: String,
    private val observeBridges: Boolean = false,
) : RouteBridgeTransport {
    override val supportsModeHistory: Boolean
        get() = delegate.supportsModeHistory
    val commands = CopyOnWriteArrayList<String>()
    val bridges = CopyOnWriteArrayList<TeeRouteBridge>()

    override suspend fun exec(command: String): CommandResult {
        commands += command
        return delegate.exec(prefix + command)
    }

    override suspend fun attach(command: String, identity: SessionIdentity): AttachLeg {
        commands += command
        return delegate.attach(prefix + command, identity)
    }

    override suspend fun attachSession(command: String, identity: SessionIdentity): AttachLeg {
        commands += command
        return delegate.attachSession(prefix + command, identity)
    }

    override suspend fun openRouteBridge(command: String): RouteBridge {
        commands += command
        val bridge = delegate.openRouteBridge(prefix + command)
        if (!observeBridges) {
            return bridge
        }
        return TeeRouteBridge(bridge).also { bridges += it }
    }

    override suspend fun close() {
        delegate.close()
    }
}

private class TeeRouteBridge(
    private val delegate: RouteBridge,
) : RouteBridge {
    private val lock = Any()
    private val written = ByteArrayOutputStream()

    override val input: InputStream = delegate.input

    override val output: OutputStream = object : OutputStream() {
        override fun write(value: Int) {
            synchronized(lock) { written.write(value) }
            delegate.output.write(value)
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            synchronized(lock) { written.write(buffer, offset, length) }
            delegate.output.write(buffer, offset, length)
        }

        override fun flush() {
            delegate.output.flush()
        }

        override fun close() {
            delegate.output.close()
        }
    }

    override suspend fun awaitExit(): Int = delegate.awaitExit()

    override fun close() {
        delegate.close()
    }

    fun snapshot(): ByteArray = synchronized(lock) { written.toByteArray() }
}

private class WorkspaceSessionListener(
    private val snapshot: () -> ByteArray? = { null },
) : DenClientSessionListener {
    val closeRequests = CopyOnWriteArrayList<String>()
    val closeSnapshots = CopyOnWriteArrayList<ByteArray>()
    val legClosed = CopyOnWriteArrayList<Pair<String, Throwable?>>()
    val routeClosed = CopyOnWriteArrayList<Pair<ViewerRoute, Throwable?>>()
    val outputs = CopyOnWriteArrayList<Pair<String, ByteArray>>()

    override fun onLegOutput(session: String, data: ByteArray) {
        outputs += session to data
    }

    override fun onCloseRequested(workspace: String) {
        closeRequests += workspace
        val captured = snapshot()
        if (captured != null) {
            closeSnapshots += captured
        }
    }

    override fun onLegClosed(session: String, error: Throwable?) {
        legClosed += session to error
    }

    override fun onRouteClosed(route: ViewerRoute, error: Throwable?) {
        routeClosed += route to error
    }

    suspend fun awaitCloseRequest(workspace: String) {
        withTimeout(15_000) {
            while (closeRequests.none { it == workspace }) {
                delay(50)
            }
        }
    }

    suspend fun awaitLegClosed(count: Int) {
        withTimeout(15_000) {
            while (legClosed.size < count) {
                delay(50)
            }
        }
    }
}

private fun JsonObject.objectField(key: String): JsonObject {
    return getValue(key) as JsonObject
}

private fun JsonObject.stringField(key: String): String {
    return (getValue(key) as JsonPrimitive).content
}
