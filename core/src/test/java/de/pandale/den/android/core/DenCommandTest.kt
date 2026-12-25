package de.pandale.den.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DenCommandTest {
    private val identity = SessionIdentity("workspace-one:editor", 42, 1234)
    private val route = ViewerRoute("/run/user/1000/den/client-ab12.sock", "android-1")

    private fun attach(candidate: SessionIdentity): String {
        return DenCommand.attachExisting(candidate, route)
    }

    @Test
    fun buildsQueryClaimAndExistingSessionCommands() {
        assertEquals("'den' 'list' '--json'", DenCommand.list())
        assertEquals("'den' 'ping' '--json'", DenCommand.ping())
        assertEquals("'den' 'tools' '--json'", DenCommand.tools())
        assertEquals("'sh' '-c' 'hostname'", DenCommand.hostname())
        assertEquals("'den' 'clipboard' 'image/png'", DenCommand.clipboard("image/png"))
        assertEquals(
            "'env' 'DEN_SESSION=workspace-one:editor' 'DEN_WORKSPACE=workspace-one' " +
                "'den' 'tab' 'lazygit' '/work/one'",
            DenCommand.toolTab("lazygit", "/work/one", "workspace-one", identity.name),
        )
        assertEquals("'zmx' 'list' '--short'", DenCommand.zmxList())
        assertEquals(
            "'zmx' 'history' 'workspace-one:editor' '--vt' '--screen'",
            DenCommand.zmxHistory(identity.name),
        )
        assertEquals("'den' 'claim' 'workspace-one'", DenCommand.claim("workspace-one"))
        assertEquals("'den' 'focus' 'workspace-one'", DenCommand.focus("workspace-one"))
        assertEquals(
            "'env' 'DEN_ATTACH_READY=1' 'DEN_ROUTE=/run/user/1000/den/client-ab12.sock' 'DEN_CLIENT=android-1' " +
                "'den' 'attach-existing' 'workspace-one:editor' '42' '1234'",
            attach(identity),
        )
        assertEquals(
            "'env' 'DEN_ATTACH_READY=1' 'DEN_ROUTE=/run/user/1000/den/client-ab12.sock' 'DEN_CLIENT=android-1' " +
                "'den' 'attach-existing' 'workspace-one:editor' '42' '4294967295'",
            attach(identity.copy(pid = 0xffffffffL)),
        )
        assertEquals(
            "'den' 'detach-viewer' 'workspace-one:editor' '/run/user/1000/den route/a.sock'",
            DenCommand.detachViewer(
                identity.name,
                ViewerRoute("/run/user/1000/den route/a.sock", "android-1"),
            ),
        )
    }

    @Test
    fun buildsRouteBridgeCommand() {
        assertEquals(
            "'env' 'DEN_ROUTE=/run/user/1000/den/client-ab12.sock' 'DEN_CLIENT=android-1' " +
                "'den' 'route-bridge' '/run/user/1000/den/client-ab12.sock'",
            DenCommand.routeBridge(route),
        )
        val spaced = ViewerRoute("/run/user/1000/den route/a.sock", "android-1")
        assertEquals(
            "'env' 'DEN_ROUTE=/run/user/1000/den route/a.sock' 'DEN_CLIENT=android-1' " +
                "'den' 'route-bridge' '/run/user/1000/den route/a.sock'",
            DenCommand.routeBridge(spaced),
        )
    }

    @Test
    fun quotesRouteEnvironmentAsOneArgument() {
        val spaced = ViewerRoute("/run/user/1000/den route/a.sock", "android-1")
        assertEquals(
            "'env' 'DEN_ATTACH_READY=1' 'DEN_ROUTE=/run/user/1000/den route/a.sock' 'DEN_CLIENT=android-1' " +
                "'den' 'attach-existing' 'workspace-one:editor' '42' '1234'",
            DenCommand.attachExisting(identity, spaced),
        )
    }

    @Test
    fun buildsDetachAllClientsCommand() {
        assertEquals(
            "'env' 'ZMX_SESSION_PREFIX=' 'ZMX_SESSION=workspace-one:editor' 'zmx' 'detach'",
            DenCommand.detachAllClients("workspace-one:editor"),
        )
        assertEquals(
            "'env' 'ZMX_SESSION_PREFIX=' 'ZMX_SESSION=workspace-one' 'zmx' 'detach'",
            DenCommand.detachAllClients("workspace-one"),
        )
    }

    @Test
    fun rejectsInvalidSessionNames() {
        val invalid = listOf(
            "",
            ".",
            "..",
            "-editor",
            "a/b",
            "a b",
            "a\nb",
            "a\u0000b",
            "a\u00e9b",
            "a".repeat(201),
        )

        for (name in invalid) {
            assertThrows(IllegalArgumentException::class.java) { DenCommand.claim(name) }
            assertThrows(IllegalArgumentException::class.java) { DenCommand.focus(name) }
            assertThrows(IllegalArgumentException::class.java) { DenCommand.detachAllClients(name) }
            assertThrows(IllegalArgumentException::class.java) { DenCommand.zmxHistory(name) }
            assertThrows(IllegalArgumentException::class.java) {
                attach(identity.copy(name = name))
            }
        }
    }

    @Test
    fun rejectsInvalidToolCommands() {
        assertThrows(IllegalArgumentException::class.java) {
            DenCommand.toolTab("", "/work/one", "workspace-one", identity.name)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DenCommand.toolTab("lazygit", "relative", "workspace-one", identity.name)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DenCommand.toolTab("lazygit", "/work/one", "bad workspace", identity.name)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DenCommand.clipboard("text/plain")
        }
    }

    @Test
    fun rejectsInvalidIdentities() {
        val invalid = listOf(
            identity.copy(created = 0),
            identity.copy(created = -1),
            identity.copy(pid = 0),
            identity.copy(pid = -1),
            identity.copy(pid = 0x100000000L),
        )

        for (candidate in invalid) {
            assertThrows(IllegalArgumentException::class.java) { attach(candidate) }
        }
    }

    @Test
    fun rejectsInvalidViewerRoutes() {
        val invalidPaths = listOf(
            "",
            "/",
            "relative.sock",
            "/tmp/",
            "/tmp/a\u0000b",
            "/tmp/a\nb",
            "/" + "a".repeat(107),
            "/" + "\u00e9".repeat(54),
        )
        for (path in invalidPaths) {
            assertThrows(IllegalArgumentException::class.java) { ViewerRoute(path, "android-1") }
        }

        val invalidClients = listOf("", "bad client", "bad/client", "android\n", "andr\u00e9id")
        for (client in invalidClients) {
            assertThrows(IllegalArgumentException::class.java) {
                ViewerRoute("/tmp/den.sock", client)
            }
        }
    }

    @Test
    fun acceptsMaximumUnixSocketPathBytes() {
        val path = "/" + "a".repeat(106)
        assertEquals(107, path.toByteArray(Charsets.UTF_8).size)
        assertEquals(path, ViewerRoute(path, "android-1").path)
    }
}
