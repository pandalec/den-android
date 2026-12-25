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
import de.pandale.den.android.core.SessionIdentity
import de.pandale.den.android.core.ShellQuote
import de.pandale.den.android.core.ViewerRoute
import de.pandale.den.android.core.WorkspaceAttach
import de.pandale.den.android.core.WorkspaceController
import java.io.File
import java.util.Base64
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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

private val ENSURE_TAB_CLIENT = """
    import socket,sys
    s=socket.socket(socket.AF_UNIX,socket.SOCK_STREAM)
    s.settimeout(10)
    s.connect(sys.argv[1])
    s.sendall(sys.argv[2].encode()+b"\n")
    s.shutdown(socket.SHUT_WR)
    r=bytearray()
    while True:
        c=s.recv(65536)
        if not c: break
        r.extend(c)
    sys.stdout.buffer.write(r)
    sys.stdout.buffer.flush()
    s.close()
""".trimIndent()

class DenClientSessionIntegrationTest {
    @Test
    fun takeoverSelectAndDetachPreserveRealIdentities() = runBlocking {
        val workspace = "android-contract-session-one"
        val tabs = listOf("alpha", "editor")
        val transport = newTransport()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val listener = RecordingRouteListener()
        val session = DenClientSession(transport, scope, listener)
        var route: ViewerRoute? = null
        try {
            createWorkspace(workspace, tabs)
            val listed = awaitWorkspace(workspace, tabs.size + 1) { session.listWorkspaces() }
            val currentRoute = session.createRoute()
            route = currentRoute
            assertEquals("den-android", currentRoute.client)
            assertTrue(currentRoute.path.startsWith("${required("DEN_SSH_TEST_RUNTIME")}/den-client-"))
            assertTrue(currentRoute.path.endsWith(".sock"))
            val state = withTimeout(60_000) { session.takeover(workspace, currentRoute) }
            assertEquals(currentRoute, state.route)
            assertEquals(listed.legs, state.plan.legs)
            assertEquals(tabs.size + 1, state.legs.size)
            assertEquals(listed.legs.toSet(), state.legs.map { leg -> leg.identity }.toSet())
            assertTrue(transport.commands.contains(DenCommand.routeBridge(currentRoute)))
            val commandCount = transport.commands.size
            val selected = session.select("$workspace:editor")
            assertEquals("$workspace:editor", selected.identity.name)
            assertEquals(commandCount, transport.commands.size)
            assertEquals("$workspace:editor", session.state()?.selected?.identity?.name)
            session.detach()
            assertNull(session.state())
            val after = readWorkspace(workspace, tabs.size + 1)
            assertEquals(listed.legs, after.legs)
            assertTrue(listener.closeRequests.isEmpty())
            assertTrue(listener.routeClosed.isEmpty())
            assertTrue(
                transport.commands.none { command ->
                    command.contains("zmx run") ||
                        command.contains("zmx set") ||
                        command.contains("zmx kill")
                },
            )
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
            val currentRoute = route
            if (currentRoute != null) {
                try {
                    cleanupRoute(currentRoute)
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
    fun ensureTabRequestAttachesRealLateTabThroughRouteBridge() = runBlocking {
        val workspace = "android-contract-session-two"
        val tabs = listOf("alpha")
        val lateTab = "late"
        val lateName = "$workspace:$lateTab"
        val transport = newTransport()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val listener = RecordingRouteListener()
        val session = DenClientSession(transport, scope, listener)
        var route: ViewerRoute? = null
        try {
            createWorkspace(workspace, tabs)
            val listed = awaitWorkspace(workspace, tabs.size + 1) { session.listWorkspaces() }
            val currentRoute = session.createRoute()
            route = currentRoute
            val state = withTimeout(60_000) { session.takeover(workspace, currentRoute) }
            assertEquals(currentRoute, state.route)
            assertEquals(listed.legs, state.plan.legs)
            assertEquals(tabs.size + 1, state.legs.size)
            val claimCount = transport.commands.count { command -> command == DenCommand.claim(workspace) }
            assertEquals(1, claimCount)
            addTab(workspace, lateTab)
            val withLate = readWorkspace(workspace, tabs.size + 2)
            val lateIdentity = withLate.legs.single { identity -> identity.name == lateName }
            val request = ClientRequestParser.encode(
                ClientRequest.EnsureTab(workspace, lateName),
            ).toString()
            val reply = sendRouteRequest(currentRoute, request)
            assertTrue("unexpected route reply: $reply", reply.containsKey("ok"))
            assertEquals("ensure-tab", reply.objectField("ok").stringField("op"))
            assertEquals(lateName, reply.objectField("ok").stringField("session"))
            val refreshed = session.state()
            assertEquals(currentRoute, refreshed?.route)
            assertEquals(lateName, refreshed?.selected?.identity?.name)
            assertEquals(tabs.size + 2, refreshed?.legs?.size)
            assertEquals(withLate.legs.toSet(), refreshed?.legs?.map { leg -> leg.identity }?.toSet())
            assertEquals(
                lateIdentity,
                refreshed?.legs?.singleOrNull { leg -> leg.identity.name == lateName }?.identity,
            )
            assertEquals(
                1,
                transport.commands.count { command ->
                    command == DenCommand.attachExisting(lateIdentity, currentRoute)
                },
            )
            assertEquals(
                claimCount,
                transport.commands.count { command -> command == DenCommand.claim(workspace) },
            )
            session.detach()
            assertNull(session.state())
            val after = readWorkspace(workspace, tabs.size + 2)
            assertEquals(withLate.legs, after.legs)
            assertTrue(listener.closeRequests.isEmpty())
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
            val currentRoute = route
            if (currentRoute != null) {
                try {
                    cleanupRoute(currentRoute)
                } catch (_: Throwable) {
                }
            }
            try {
                cleanupWorkspace(workspace, tabs + lateTab)
            } catch (_: Throwable) {
            }
        }
    }

    private suspend fun sendRouteRequest(route: ViewerRoute, request: String): JsonObject {
        val transport = newTransport()
        try {
            val result = withTimeout(30_000) {
                transport.exec(
                    ShellQuote.command(listOf("python3", "-c", ENSURE_TAB_CLIENT, route.path, request)),
                )
            }
            result.requireSuccess()
            assertTrue(result.stderr.isEmpty())
            return Json.parseToJsonElement(result.stdout.trim()) as JsonObject
        } finally {
            transport.close()
        }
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

    private suspend fun addTab(workspace: String, tab: String) {
        val transport = newTransport()
        try {
            val name = "$workspace:$tab"
            transport.exec(ShellQuote.command(listOf("zmx", "kill", name, "--force")))
            transport.exec(ShellQuote.command(listOf("zmx", "run", name, "-d", "sleep", "300")))
                .requireSuccess()
            transport.exec(
                ShellQuote.command(
                    listOf("zmx", "set", name, "kind=tab", "workspace=$workspace", "tab=$tab"),
                ),
            ).requireSuccess()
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

    private suspend fun newTransport(): PrefixedRouteBridgeTransport {
        val delegate = CbsshWorkspaceTransport.connect(config())
        return PrefixedRouteBridgeTransport(delegate, commandPrefix())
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

private class PrefixedRouteBridgeTransport(
    private val delegate: CbsshWorkspaceTransport,
    private val prefix: String,
) : RouteBridgeTransport {
    override val supportsModeHistory: Boolean
        get() = delegate.supportsModeHistory
    val commands = Collections.synchronizedList(mutableListOf<String>())

    override suspend fun exec(command: String): CommandResult {
        commands += command
        return delegate.exec(prefix + command)
    }

    override suspend fun attach(command: String, identity: SessionIdentity): AttachLeg {
        commands += command
        return delegate.attach(prefix + command, identity)
    }

    override suspend fun openRouteBridge(command: String): RouteBridge {
        commands += command
        return delegate.openRouteBridge(prefix + command)
    }

    override suspend fun close() {
        delegate.close()
    }
}

private class RecordingRouteListener : DenClientSessionListener {
    val closeRequests = Collections.synchronizedList(mutableListOf<String>())
    val routeClosed = Collections.synchronizedList(mutableListOf<Pair<ViewerRoute, Throwable?>>())

    override fun onCloseRequested(workspace: String) {
        closeRequests += workspace
    }

    override fun onRouteClosed(route: ViewerRoute, error: Throwable?) {
        routeClosed += route to error
    }
}

private fun JsonObject.objectField(key: String): JsonObject {
    return getValue(key) as JsonObject
}

private fun JsonObject.stringField(key: String): String {
    return (getValue(key) as JsonPrimitive).content
}
