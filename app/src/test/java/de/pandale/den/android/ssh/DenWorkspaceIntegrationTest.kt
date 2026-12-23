package de.pandale.den.android.ssh

import de.pandale.den.android.core.AttachLeg
import de.pandale.den.android.core.DenCommand
import de.pandale.den.android.core.SessionIdentity
import de.pandale.den.android.core.ShellQuote
import de.pandale.den.android.core.ViewerRoute
import de.pandale.den.android.core.WorkspaceAttach
import de.pandale.den.android.core.WorkspaceController
import de.pandale.den.android.core.WorkspaceTransport
import java.io.File
import java.util.Base64
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.connectbot.sshlib.PublicKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val ROUTE_SERVER = """
    import os
    import socket
    import sys
    import threading

    path = sys.argv[1]
    if os.path.exists(path):
        os.unlink(path)
    server = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    server.bind(path)
    server.listen(8)

    def handle(connection):
        with connection:
            stream = connection.makefile("rwb")
            for line in stream:
                print(line.decode().rstrip(), flush=True)
                stream.write(b'{"ok":{}}\n')
                stream.flush()

    while True:
        connection, _ = server.accept()
        threading.Thread(target=handle, args=(connection,), daemon=True).start()
""".trimIndent()

private const val ROUTE_PROBE =
    "import socket,sys; " +
    "s=socket.socket(socket.AF_UNIX,socket.SOCK_STREAM); " +
    "s.settimeout(1); s.connect(sys.argv[1]); s.close()"

class DenWorkspaceIntegrationTest {
    @Test
    fun takeoverSelectAndDetachPreserveExistingIdentities() = runBlocking {
        val workspace = "android-contract-one"
        val transport = newTransport()
        val controller = WorkspaceController(transport)
        val route = route("one")
        try {
            createWorkspace(transport, workspace)
            val before = awaitWorkspace(controller, workspace)
            transport.commands.clear()
            startRoute(route)

            val state = controller.takeover(workspace, route)

            assertEquals(before.legs, state.plan.legs)
            assertEquals(3, state.legs.size)
            val commandCount = transport.commands.size
            controller.select("$workspace:editor")
            assertEquals(commandCount, transport.commands.size)
            assertEquals("$workspace:editor", controller.state()?.selected?.identity?.name)

            controller.detach()

            assertNull(controller.state())
            assertEquals(before.legs, readWorkspace(workspace).legs)
        } finally {
            try {
                controller.detach()
            } catch (_: Throwable) {
            }
            try {
                transport.close()
            } catch (_: Throwable) {
            }
            try {
                stopRoute(route)
            } catch (_: Throwable) {
            }
            try {
                cleanupWorkspace(workspace)
            } catch (_: Throwable) {
            }
        }
    }

    @Test
    fun reconnectAfterClaimBackClaimsOnceAndCleansLegacyRoutes() = runBlocking {
        val workspace = "android-contract-two"
        val first = newTransport()
        val controller = WorkspaceController(first)
        var second: PrefixedTransport? = null
        val firstRoute = route("one")
        val secondRoute = route("two")
        try {
            startRoute(firstRoute)
            startRoute(secondRoute)
            createWorkspace(first, workspace)
            val before = awaitWorkspace(controller, workspace)
            val attached = controller.takeover(workspace, firstRoute)
            first.commands.clear()
            assertClaimBack(first, attached.legs, workspace, firstRoute)
            val fresh = newTransport()
            second = fresh

            val state = controller.reconnect(workspace, secondRoute, fresh)

            assertEquals(1, fresh.commands.count { it == DenCommand.claim(workspace) })
            assertEquals(before.legs, state.plan.legs)
            assertEquals(3, state.legs.size)
            assertEquals(
                listOf("$workspace:editor", "$workspace:alpha", workspace).map {
                    DenCommand.detachViewer(it, firstRoute)
                },
                first.commands.takeLast(3),
            )

            controller.detach()

            assertEquals(before.legs, readWorkspace(workspace).legs)
        } finally {
            try {
                controller.detach()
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
            try {
                stopRoute(firstRoute)
            } catch (_: Throwable) {
            }
            try {
                stopRoute(secondRoute)
            } catch (_: Throwable) {
            }
            try {
                cleanupWorkspace(workspace)
            } catch (_: Throwable) {
            }
        }
    }

    @Test
    fun reconnectAfterDroppedOldTransportClaimsOnceAndPreservesIdentities() = runBlocking {
        val workspace = "android-contract-three"
        val first = newTransport()
        val controller = WorkspaceController(first)
        var second: PrefixedTransport? = null
        val firstRoute = route("three")
        val secondRoute = route("four")
        try {
            startRoute(firstRoute)
            startRoute(secondRoute)
            createWorkspace(first, workspace)
            val before = awaitWorkspace(controller, workspace)
            val attached = controller.takeover(workspace, firstRoute)
            assertClaimBack(first, attached.legs, workspace, firstRoute)
            first.close()
            val fresh = newTransport()
            second = fresh

            val state = controller.reconnect(workspace, secondRoute, fresh)

            assertEquals(1, fresh.commands.count { it == DenCommand.claim(workspace) })
            assertEquals(before.legs, state.plan.legs)
            assertEquals(3, state.legs.size)

            controller.detach()

            assertEquals(before.legs, readWorkspace(workspace).legs)
        } finally {
            try {
                controller.detach()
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
            try {
                stopRoute(firstRoute)
            } catch (_: Throwable) {
            }
            try {
                stopRoute(secondRoute)
            } catch (_: Throwable) {
            }
            try {
                cleanupWorkspace(workspace)
            } catch (_: Throwable) {
            }
        }
    }

    private suspend fun assertClaimBack(
        transport: PrefixedTransport,
        legs: List<AttachLeg>,
        workspace: String,
        route: ViewerRoute,
    ) {
        val focus = transport.exec(DenCommand.focus(workspace))
        assertEquals(2, focus.exitCode)
        assertTrue(focus.stderr.contains("the screen that shows this session did not answer"))
        val log = transport.exec(
            ShellQuote.command(listOf("cat", "${route.path}.log")),
        ).requireSuccess().stdout
        assertTrue(
            "missing close request in $log",
            log.lineSequence().any {
                it.contains("\"op\":\"close\"") && it.contains("\"workspace\":\"$workspace\"")
            },
        )
        withTimeout(10_000) {
            for (leg in legs) {
                while (true) {
                    val closed = leg.output.receiveCatching()
                    if (closed.isClosed) {
                        val cause = closed.exceptionOrNull()
                        assertTrue("${leg.identity.name}: $cause", cause is SshTransportException)
                        break
                    }
                }
            }
        }
    }

    private suspend fun startRoute(route: ViewerRoute) {
        stopRoute(route)
        val transport = newTransport()
        try {
            val log = "${route.path}.log"
            val pid = "${route.path}.pid"
            val launch = ShellQuote.command(
                listOf("setsid", "nohup", "python3", "-c", ROUTE_SERVER, route.path),
            )
            val script = "$launch >${quote(log)} 2>&1 < /dev/null & echo \$! >${quote(pid)}"
            transport.exec(ShellQuote.command(listOf("sh", "-c", script))).requireSuccess()
            withTimeout(10_000) {
                while (true) {
                    val probe = transport.exec(
                        ShellQuote.command(listOf("python3", "-c", ROUTE_PROBE, route.path)),
                    )
                    if (probe.exitCode == 0) return@withTimeout
                    delay(100)
                }
            }
        } finally {
            transport.close()
        }
    }

    private suspend fun stopRoute(route: ViewerRoute) {
        val transport = newTransport()
        try {
            val pidFile = "${route.path}.pid"
            val result = transport.exec(ShellQuote.command(listOf("cat", pidFile)))
            if (result.exitCode == 0) {
                val pid = result.stdout.trim()
                if (pid.isNotEmpty() && pid.all { it.isDigit() }) {
                    transport.exec(ShellQuote.command(listOf("kill", pid)))
                }
            }
            transport.exec(
                ShellQuote.command(listOf("rm", "-f", route.path, pidFile, "${route.path}.log")),
            ).requireSuccess()
        } finally {
            transport.close()
        }
    }

    private fun quote(value: String): String = ShellQuote.command(listOf(value))

    private suspend fun createWorkspace(transport: PrefixedTransport, workspace: String) {
        val names = listOf(workspace, "$workspace:alpha", "$workspace:editor")
        transport.exec(ShellQuote.command(listOf("zmx", "kill") + names + "--force"))
        for (name in names) {
            transport.exec(ShellQuote.command(listOf("zmx", "run", name, "-d", "sleep", "300")))
                .requireSuccess()
        }
        transport.exec(ShellQuote.command(listOf("zmx", "set", workspace, "kind=workspace")))
            .requireSuccess()
        transport.exec(
            ShellQuote.command(
                listOf("zmx", "set", "$workspace:alpha", "kind=tab", "workspace=$workspace", "tab=alpha"),
            ),
        ).requireSuccess()
        transport.exec(
            ShellQuote.command(
                listOf("zmx", "set", "$workspace:editor", "kind=tab", "workspace=$workspace", "tab=editor"),
            ),
        ).requireSuccess()
    }

    private suspend fun cleanupWorkspace(workspace: String) {
        val transport = newTransport()
        try {
            val names = listOf(workspace, "$workspace:alpha", "$workspace:editor")
            transport.exec(ShellQuote.command(listOf("zmx", "kill") + names + "--force"))
        } finally {
            transport.close()
        }
    }

    private suspend fun readWorkspace(workspace: String): WorkspaceAttach {
        val transport = newTransport()
        try {
            return awaitWorkspace(WorkspaceController(transport), workspace)
        } finally {
            transport.close()
        }
    }

    private suspend fun awaitWorkspace(
        controller: WorkspaceController,
        workspace: String,
    ): WorkspaceAttach = withTimeout(15_000) {
        while (true) {
            val plan = controller.listWorkspaces().firstOrNull { it.workspace == workspace }
            if (plan != null && plan.legs.size == 3) {
                return@withTimeout plan
            }
            delay(100)
        }
        throw IllegalStateException("unreachable")
    }

    private suspend fun newTransport(): PrefixedTransport {
        val delegate = CbsshWorkspaceTransport.connect(config())
        return PrefixedTransport(delegate, commandPrefix())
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

    private fun route(suffix: String): ViewerRoute {
        return ViewerRoute(
            "${required("DEN_SSH_TEST_RUNTIME")}/android-$suffix.sock",
            "android-test",
        )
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

private class PrefixedTransport(
    private val delegate: WorkspaceTransport,
    private val prefix: String,
) : WorkspaceTransport {
    val commands = mutableListOf<String>()

    override suspend fun exec(command: String): de.pandale.den.android.core.CommandResult {
        commands += command
        return delegate.exec(prefix + command)
    }

    override suspend fun attach(command: String, identity: SessionIdentity) =
        delegate.attach(prefix + command, identity).also {
            commands += command
        }

    override suspend fun close() {
        delegate.close()
    }
}
