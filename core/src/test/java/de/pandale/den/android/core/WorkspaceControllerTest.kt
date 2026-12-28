package de.pandale.den.android.core

import java.io.IOException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private const val WORKSPACE = "workspace-one"
private val ROOT = SessionIdentity(WORKSPACE, 40, 1000)
private val ALPHA = SessionIdentity("workspace-one:alpha", 41, 1200)
private val EDITOR = SessionIdentity("workspace-one:editor", 42, 1234)
private val LATE = SessionIdentity("workspace-one:late", 44, 1400)
private val TAB_TWO = SessionIdentity("workspace-two:editor", 43, 1300)
private val ROUTE = ViewerRoute("/run/user/1000/den/android-one.sock", "android-1")
private val ROUTE_TWO = ViewerRoute("/run/user/1000/den/android-two.sock", "android-1")
private const val PING =
    """{"protocol_version":2,"protocol_min":2,"version":"0.10.9","backend":"niri","compositor":true,"capabilities":48}"""
private const val PING_WITHOUT_READY =
    """{"protocol_version":2,"protocol_min":2,"version":"0.10.9","backend":"niri","compositor":true,"capabilities":16}"""
private const val PING_WITHOUT_CAPABILITY =
    """{"protocol_version":2,"protocol_min":2,"version":"0.10.9","backend":"niri","compositor":true,"capabilities":0}"""
private val ROWS =
    """
    [
      {"name":"workspace-one","kind":"workspace","display":"one","workspace":null,"created":40,"pid":1000},
      {"name":"workspace-one:editor","kind":"tab","display":"editor","workspace":"workspace-one","created":42,"pid":1234},
      {"name":"workspace-one:alpha","kind":"tab","display":"alpha","workspace":"workspace-one","created":41,"pid":1200},
      {"name":"workspace-two:editor","kind":"tab","display":"editor","workspace":"workspace-two","created":43,"pid":1300}
    ]
    """.trimIndent()
private val ZMX = listOf(ROOT.name, EDITOR.name, ALPHA.name, TAB_TWO.name)
    .joinToString("\n", postfix = "\n")

private class FakeLeg(
    override val identity: SessionIdentity,
    private val events: MutableList<String>,
) : AttachLeg {
    override val output = Channel<ByteArray>(Channel.UNLIMITED)
    val inputs = mutableListOf<ByteArray>()
    var closed = false

    override suspend fun writeInput(data: ByteArray) {
        inputs += data
    }

    override suspend fun resize(
        widthChars: Int,
        heightRows: Int,
        widthPixels: Int,
        heightPixels: Int,
    ): Boolean = true

    override suspend fun close() {
        closed = true
        events += "close:${identity.name}"
    }
}

private class FakeTransport(
    var pingText: String = PING,
    var rowsText: String = ROWS,
    var zmxText: String = ZMX,
) : WorkspaceTransport {
    val events = mutableListOf<String>()
    val execCommands = mutableListOf<String>()
    val attachCommands = mutableListOf<String>()
    val attachIdentities = mutableListOf<SessionIdentity>()
    val attachSessionCommands = mutableListOf<String>()
    val attachSessionIdentities = mutableListOf<SessionIdentity>()
    val legs = mutableListOf<FakeLeg>()
    val attachFailures = mutableMapOf<String, MutableList<Throwable>>()
    var failAttach: String? = null
    var failExec: String? = null
    var hangExec: String? = null
    var timeoutExec: String? = null
    var closeCount = 0
    override var supportsModeHistory: Boolean = false
    var modeHistory: String = ""
    var onList: (() -> Unit)? = null

    override suspend fun exec(command: String): CommandResult {
        events += "exec:$command"
        execCommands += command
        if (command == DenCommand.list()) onList?.invoke()
        if (command == hangExec) awaitCancellation()
        if (command == timeoutExec) withTimeout(10) { awaitCancellation() }
        if (command == failExec) throw IOException("exec failure")
        val stdout = when (command) {
            DenCommand.ping() -> pingText
            DenCommand.list() -> rowsText
            DenCommand.zmxList() -> zmxText
            else -> if (command.startsWith("'zmx' 'history'")) modeHistory else ""
        }
        return CommandResult(command, 0, stdout, "")
    }

    override suspend fun attach(command: String, identity: SessionIdentity): AttachLeg {
        events += "attach:${identity.name}"
        attachCommands += command
        attachIdentities += identity
        if (identity.name == failAttach) throw IOException("attach failure")
        val failures = attachFailures[identity.name]
        if (!failures.isNullOrEmpty()) throw failures.removeAt(0)
        return FakeLeg(identity, events).also { legs += it }
    }

    override suspend fun attachSession(command: String, identity: SessionIdentity): AttachLeg {
        events += "attach-session:${identity.name}"
        attachSessionCommands += command
        attachSessionIdentities += identity
        if (identity.name == failAttach) throw IOException("attach failure")
        val failures = attachFailures[identity.name]
        if (!failures.isNullOrEmpty()) throw failures.removeAt(0)
        return FakeLeg(identity, events).also { legs += it }
    }

    override suspend fun close() {
        closeCount += 1
        events += "transport-close"
    }
}

private fun addTabRow(transport: FakeTransport, identity: SessionIdentity) {
    val row = """{"name":"${identity.name}","kind":"tab","display":"${identity.name.substringAfter(':')}","workspace":"${identity.name.substringBefore(':')}","created":${identity.created},"pid":${identity.pid}}"""
    transport.rowsText = transport.rowsText.trimEnd().dropLast(1) + ",\n  $row\n]"
    transport.zmxText = transport.zmxText + identity.name + "\n"
}

private fun addLateTab(transport: FakeTransport) {
    addTabRow(transport, LATE)
}

private fun policyRows(host: String?, remote: Boolean?, viewedFrom: String? = null): String {
    val fields = buildString {
        if (host != null) append(",\"host\":\"").append(host).append('"')
        if (remote != null) append(",\"remote\":").append(remote)
        if (viewedFrom != null) append(",\"viewed_from\":\"").append(viewedFrom).append('"')
    }
    return ROWS.lines().joinToString("\n") { line ->
        if (line.contains("\"name\":\"")) line.replace("}", "$fields}") else line
    }
}

class WorkspaceControllerTest {
    @Test
    fun listsExistingWorkspacesWithCapabilityCheck() = runBlocking {
        val transport = FakeTransport()
        val workspaces = WorkspaceController(transport).listWorkspaces()

        assertEquals(listOf(WORKSPACE, "workspace-two"), workspaces.map { it.workspace })
        assertEquals(3, workspaces[0].renderTabs.size)
        assertEquals(1, workspaces[1].renderTabs.size)
        assertEquals(
            listOf(DenCommand.ping(), DenCommand.list(), DenCommand.zmxList()),
            transport.execCommands,
        )
    }

    @Test
    fun takeoverUsesSharedRouteAndSelectionIsAppLocal() = runBlocking {
        val transport = FakeTransport()
        val controller = WorkspaceController(transport)
        val state = controller.takeover(WORKSPACE, ROUTE)

        assertEquals(ALPHA.name, state.selected.identity.name)
        assertEquals(3, state.attachedCount)
        assertEquals(ROUTE, state.route)
        assertEquals(listOf(ROOT, ALPHA, EDITOR), transport.attachIdentities)
        assertEquals(
            transport.attachIdentities.map { DenCommand.attachExisting(it, ROUTE) },
            transport.attachCommands,
        )

        val eventCount = transport.events.size
        val selected = controller.select(EDITOR.name)
        assertEquals(EDITOR.name, selected.identity.name)
        assertEquals(selected, controller.state()?.selected)
        assertEquals(
            EDITOR.name,
            controller.state()?.legs?.single { it.identity.name == EDITOR.name }?.identity?.name,
        )
        assertEquals(eventCount, transport.events.size)
    }

    @Test
    fun takeoverDetachesExistingClientsBeforeEachAttach() = runBlocking {
        val transport = FakeTransport()
        val controller = WorkspaceController(transport)

        controller.takeover(WORKSPACE, ROUTE)

        val claimIndex = transport.events.indexOf("exec:${DenCommand.claim(WORKSPACE)}")
        assertEquals(
            listOf(
                "exec:${DenCommand.claim(WORKSPACE)}",
                "exec:${DenCommand.detachAllClients(ROOT.name)}",
                "attach:${ROOT.name}",
                "exec:${DenCommand.detachAllClients(ALPHA.name)}",
                "attach:${ALPHA.name}",
                "exec:${DenCommand.detachAllClients(EDITOR.name)}",
                "attach:${EDITOR.name}",
            ),
            transport.events.subList(claimIndex, claimIndex + 7),
        )
    }

    @Test
    fun takeoverRestoresModeHistoryWhenTransportSupportsIt() = runBlocking {
        val transport = FakeTransport()
        transport.supportsModeHistory = true
        val history = "\u001b[?1002h\u001b[?1006h"
        transport.modeHistory = history

        val state = WorkspaceController(transport).takeover(WORKSPACE, ROUTE)

        assertTrue(state.legs.all { it.modeHistory.contentEquals(history.encodeToByteArray()) })
        assertEquals(
            listOf(ROOT, ALPHA, EDITOR).map { DenCommand.zmxHistory(it.name) },
            transport.execCommands.filter { it.startsWith("'zmx' 'history'") },
        )
        for (identity in listOf(ROOT, ALPHA, EDITOR)) {
            val historyIndex = transport.events.indexOf("exec:${DenCommand.zmxHistory(identity.name)}")
            val attachIndex = transport.events.indexOf("attach:${identity.name}")
            assertTrue(historyIndex >= 0 && historyIndex < attachIndex)
        }
    }

    @Test
    fun modeHistoryTimeoutFallsBackToAttachWithoutHistory() = runBlocking {
        val transport = FakeTransport()
        transport.supportsModeHistory = true
        transport.modeHistory = "\u001b[?1002h\u001b[?1006h"
        transport.timeoutExec = DenCommand.zmxHistory(ROOT.name)

        val state = WorkspaceController(transport).takeover(WORKSPACE, ROUTE)

        assertEquals(3, state.legs.size)
        assertTrue(state.legs.single { it.identity == ROOT }.modeHistory.isEmpty())
        assertEquals(3, transport.attachIdentities.size)
        assertTrue(
            state.legs.filter { it.identity != ROOT }.all {
                it.modeHistory.contentEquals(transport.modeHistory.encodeToByteArray())
            },
        )
    }

    @Test
    fun callerTimeoutDuringModeHistoryAbortsBeforeAttach() {
        val transport = FakeTransport()
        transport.supportsModeHistory = true
        transport.hangExec = DenCommand.zmxHistory(ROOT.name)
        val controller = WorkspaceController(transport)

        assertThrows(TimeoutCancellationException::class.java) {
            runBlocking {
                withTimeout(20) {
                    controller.takeover(WORKSPACE, ROUTE)
                }
            }
        }

        assertTrue(transport.attachIdentities.isEmpty())
        runBlocking {
            assertNull(controller.state())
        }
    }

    @Test
    fun detachAllClientsFailureAbortsTakeoverBeforeAttach() {
        val transport = FakeTransport()
        val controller = WorkspaceController(transport)
        transport.failExec = DenCommand.detachAllClients(ALPHA.name)

        val error = assertThrows(IOException::class.java) {
            runBlocking { controller.takeover(WORKSPACE, ROUTE) }
        }

        assertEquals("exec failure", error.message)
        runBlocking {
            assertNull(controller.state())
            assertEquals(listOf(ROOT), transport.attachIdentities)
            assertEquals(1, transport.closeCount)
        }
    }

    @Test
    fun releaseWorkspaceKeepsTransportAndAllowsNewTakeover() = runBlocking {
        val transport = FakeTransport()
        val controller = WorkspaceController(transport)
        controller.takeover(WORKSPACE, ROUTE)
        transport.events.clear()

        controller.releaseWorkspace()

        assertEquals(
            listOf(
                "close:${EDITOR.name}",
                "close:${ALPHA.name}",
                "close:${ROOT.name}",
                "exec:${DenCommand.detachViewer(EDITOR.name, ROUTE)}",
                "exec:${DenCommand.detachViewer(ALPHA.name, ROUTE)}",
                "exec:${DenCommand.detachViewer(ROOT.name, ROUTE)}",
            ),
            transport.events,
        )
        assertNull(controller.state())
        assertEquals(0, transport.closeCount)
        assertTrue(transport.legs.all { it.closed })

        val workspaces = controller.listWorkspaces()
        assertEquals(listOf(WORKSPACE, "workspace-two"), workspaces.map { it.workspace })

        val state = controller.takeover(WORKSPACE, ROUTE_TWO)
        assertEquals(ROUTE_TWO, state.route)
        assertEquals(3, state.attachedCount)
        assertEquals(0, transport.closeCount)

        controller.detach()
        assertEquals(1, transport.closeCount)
    }

    @Test
    fun releaseWorkspaceWithoutAttachmentIsNoOp() = runBlocking {
        val transport = FakeTransport()
        val controller = WorkspaceController(transport)

        controller.releaseWorkspace()

        assertEquals(0, transport.events.size)
        assertEquals(0, transport.closeCount)
        assertNull(controller.state())
    }

    @Test
    fun attachFailureCompensatesAttemptedLegsAndPreservesCause() {
        val transport = FakeTransport()
        val controller = WorkspaceController(transport)
        transport.failAttach = ALPHA.name

        val error = assertThrows(IOException::class.java) {
            runBlocking { controller.takeover(WORKSPACE, ROUTE) }
        }

        assertEquals("attach failure", error.message)
        runBlocking {
            assertNull(controller.state())
            assertEquals(
                listOf(
                    "close:${ROOT.name}",
                    "exec:${DenCommand.detachViewer(ALPHA.name, ROUTE)}",
                    "exec:${DenCommand.detachViewer(ROOT.name, ROUTE)}",
                    "exec:${DenCommand.focus(WORKSPACE)}",
                    "transport-close",
                ),
                transport.events.takeLast(5),
            )
            assertFalse(transport.attachIdentities.contains(EDITOR))
            assertEquals(1, transport.closeCount)
        }
    }

    @Test
    fun claimFailureClosesTransportWithoutAttaching() {
        val transport = FakeTransport()
        val controller = WorkspaceController(transport)
        transport.failExec = DenCommand.claim(WORKSPACE)

        val error = assertThrows(IOException::class.java) {
            runBlocking { controller.takeover(WORKSPACE, ROUTE) }
        }

        assertEquals("exec failure", error.message)
        runBlocking {
            assertNull(controller.state())
            assertEquals(
                listOf("exec:${DenCommand.focus(WORKSPACE)}", "transport-close"),
                transport.events.takeLast(2),
            )
            assertTrue(transport.attachCommands.isEmpty())
            assertEquals(1, transport.closeCount)
        }
    }

    @Test
    fun detachIsReverseOrderedAndIdempotent() = runBlocking {
        val transport = FakeTransport()
        val controller = WorkspaceController(transport)
        controller.takeover(WORKSPACE, ROUTE)
        transport.events.clear()

        controller.detach()

        assertEquals(
            listOf(
                "close:${EDITOR.name}",
                "close:${ALPHA.name}",
                "close:${ROOT.name}",
                "exec:${DenCommand.detachViewer(EDITOR.name, ROUTE)}",
                "exec:${DenCommand.detachViewer(ALPHA.name, ROUTE)}",
                "exec:${DenCommand.detachViewer(ROOT.name, ROUTE)}",
                "transport-close",
            ),
            transport.events,
        )
        assertTrue(transport.legs.all { it.closed })
        assertNull(controller.state())
        val eventCount = transport.events.size
        controller.detach()
        assertEquals(eventCount, transport.events.size)
        assertEquals(1, transport.closeCount)
    }

    @Test
    fun closedControllerFailsFastWithoutReusingTransport() = runBlocking {
        val transport = FakeTransport()
        val controller = WorkspaceController(transport)
        controller.takeover(WORKSPACE, ROUTE)
        controller.detach()
        val eventCount = transport.events.size

        val takeoverError = assertThrows(IllegalStateException::class.java) {
            runBlocking { controller.takeover(WORKSPACE, ROUTE_TWO) }
        }
        val listError = assertThrows(IllegalStateException::class.java) {
            runBlocking { controller.listWorkspaces() }
        }

        assertTrue(takeoverError.message.orEmpty().contains("controller is closed"))
        assertTrue(listError.message.orEmpty().contains("controller is closed"))
        assertEquals(eventCount, transport.events.size)
        assertEquals(1, transport.closeCount)
    }

    @Test
    fun reconnectUsesFreshTransportAndPreservesSelection() = runBlocking {
        val old = FakeTransport()
        val controller = WorkspaceController(old)
        controller.takeover(WORKSPACE, ROUTE)
        controller.select(EDITOR.name)
        val fresh = FakeTransport()

        val state = controller.reconnect(WORKSPACE, ROUTE_TWO, fresh)

        assertEquals(ROUTE_TWO, state.route)
        assertEquals(EDITOR.name, state.selected.identity.name)
        assertEquals(3, state.attachedCount)
        assertEquals(
            listOf(DenCommand.ping(), DenCommand.list(), DenCommand.zmxList()) +
                listOf(ROOT, ALPHA, EDITOR).map { DenCommand.detachAllClients(it.name) },
            fresh.execCommands,
        )
        assertEquals(listOf(ROOT, ALPHA, EDITOR), fresh.attachIdentities)
        assertEquals(1, old.closeCount)
        assertTrue(old.legs.all { it.closed })
        assertEquals(
            listOf(EDITOR, ALPHA, ROOT).map { DenCommand.detachViewer(it.name, ROUTE) },
            old.execCommands.takeLast(3),
        )
        assertEquals(0, fresh.closeCount)
    }

    @Test
    fun reconnectAcceptsLocalRowsUsingRemoteDiscriminator() = runBlocking {
        val cases = listOf(
            "host-absent-remote-absent" to policyRows(null, null),
            "host-present-remote-absent" to policyRows("desktop", null),
            "host-present-remote-false" to policyRows("desktop", false),
            "viewed-from" to policyRows(null, null, "notebook"),
        )
        for ((name, rows) in cases) {
            val old = FakeTransport(rowsText = rows)
            val controller = WorkspaceController(old)
            controller.takeover(WORKSPACE, ROUTE)
            val fresh = FakeTransport(rowsText = rows)

            val state = controller.reconnect(WORKSPACE, ROUTE_TWO, fresh)

            assertEquals(name, listOf(ROOT, ALPHA, EDITOR), state.plan.legs)
            assertEquals(name, ROUTE_TWO, state.route)
            controller.detach()
        }
    }

    @Test
    fun reconnectRejectsRemoteTableRowsBeforeMutation() {
        val cases = listOf(
            "host-present" to policyRows("desktop", true),
            "host-absent" to policyRows(null, true),
            "viewed-from" to policyRows(null, true, "notebook"),
        )
        for ((name, rows) in cases) {
            val old = FakeTransport()
            val controller = WorkspaceController(old)
            runBlocking { controller.takeover(WORKSPACE, ROUTE) }
            val fresh = FakeTransport(rowsText = rows)

            val error = assertThrows(IllegalArgumentException::class.java) {
                runBlocking { controller.reconnect(WORKSPACE, ROUTE_TWO, fresh) }
            }

            assertTrue(name, error.message.orEmpty().contains("no real sessions"))
            runBlocking {
                assertEquals(name, ROUTE, controller.state()?.route)
                assertEquals(name, 0, old.closeCount)
                assertEquals(name, 1, fresh.closeCount)
                assertTrue(name, fresh.attachCommands.isEmpty())
                controller.detach()
            }
        }
    }

    @Test
    fun reconnectAllowsRemovedSelectedTabAndChoosesRemainingTab() = runBlocking {
        val old = FakeTransport()
        val controller = WorkspaceController(old)
        controller.takeover(WORKSPACE, ROUTE)
        controller.select(EDITOR.name)
        val fresh = FakeTransport(
            rowsText = ROWS.lines()
                .filterNot { it.contains("\"name\":\"${EDITOR.name}\"") }
                .joinToString("\n"),
            zmxText = ZMX.replace("${EDITOR.name}\n", ""),
        )

        val state = controller.reconnect(WORKSPACE, ROUTE_TWO, fresh)

        assertEquals(ROUTE_TWO, state.route)
        assertEquals(ALPHA.name, state.selected.identity.name)
        assertEquals(listOf(ROOT, ALPHA), state.plan.legs)
        assertEquals(listOf(ROOT, ALPHA), fresh.attachIdentities)
        assertEquals(1, old.closeCount)
    }

    @Test
    fun reconnectBoundsLegacyCleanupAndClosesOldTransport() = runBlocking {
        val old = FakeTransport()
        val controller = WorkspaceController(old)
        controller.takeover(WORKSPACE, ROUTE)
        val hanging = DenCommand.detachViewer(EDITOR.name, ROUTE)
        old.hangExec = hanging
        val fresh = FakeTransport()
        val started = System.currentTimeMillis()

        val state = withTimeout(12_000) {
            controller.reconnect(WORKSPACE, ROUTE_TWO, fresh)
        }
        val elapsed = System.currentTimeMillis() - started

        assertEquals(3, state.attachedCount)
        assertEquals(1, old.closeCount)
        assertTrue(old.execCommands.contains(hanging))
        assertTrue(elapsed >= 4_000)
        assertTrue(elapsed < 12_000)
        controller.detach()
    }

    @Test
    fun reconnectClaimsOnlyAfterClaimedByOther() = runBlocking {
        val old = FakeTransport()
        val controller = WorkspaceController(old)
        controller.takeover(WORKSPACE, ROUTE)
        val fresh = FakeTransport()
        fresh.attachFailures[ALPHA.name] = mutableListOf(ClaimedByOtherException("claimed"))

        val state = controller.reconnect(WORKSPACE, ROUTE_TWO, fresh)

        assertEquals(3, state.attachedCount)
        assertEquals(1, fresh.execCommands.count { it == DenCommand.claim(WORKSPACE) })
        val claimIndex = fresh.events.indexOf("exec:${DenCommand.claim(WORKSPACE)}")
        assertEquals(
            listOf(
                "exec:${DenCommand.detachAllClients(ALPHA.name)}",
                "attach:${ALPHA.name}",
                "exec:${DenCommand.claim(WORKSPACE)}",
                "attach:${ALPHA.name}",
                "exec:${DenCommand.detachAllClients(EDITOR.name)}",
                "attach:${EDITOR.name}",
            ),
            fresh.events.subList(claimIndex - 2, claimIndex + 4),
        )
        assertEquals(0, fresh.closeCount)
    }

    @Test
    fun reconnectDoesNotClaimForOtherAttachFailures() {
        val old = FakeTransport()
        val controller = WorkspaceController(old)
        runBlocking { controller.takeover(WORKSPACE, ROUTE) }
        val fresh = FakeTransport()
        fresh.failAttach = ALPHA.name

        assertThrows(IOException::class.java) {
            runBlocking { controller.reconnect(WORKSPACE, ROUTE_TWO, fresh) }
        }

        runBlocking {
            assertNull(controller.state())
            assertEquals(0, fresh.execCommands.count { it == DenCommand.claim(WORKSPACE) })
            assertEquals(1, fresh.closeCount)
        }
    }

    @Test
    fun reconnectRejectsStaleIdentityBeforeMutation() {
        val old = FakeTransport()
        val controller = WorkspaceController(old)
        runBlocking { controller.takeover(WORKSPACE, ROUTE) }
        val fresh = FakeTransport(rowsText = ROWS.replace("\"pid\":1234", "\"pid\":9999"))

        val error = assertThrows(IllegalArgumentException::class.java) {
            runBlocking { controller.reconnect(WORKSPACE, ROUTE_TWO, fresh) }
        }

        assertTrue(error.message.orEmpty().contains("identity changed"))
        runBlocking {
            assertEquals(ROUTE, controller.state()?.route)
            assertEquals(0, old.closeCount)
            assertEquals(1, fresh.closeCount)
            assertTrue(fresh.attachCommands.isEmpty())
            assertEquals(
                listOf(DenCommand.ping(), DenCommand.list(), DenCommand.zmxList()),
                fresh.execCommands,
            )
        }
    }

    @Test
    fun reconnectSnapshotFailureClosesOnlyFreshTransport() {
        val old = FakeTransport()
        val controller = WorkspaceController(old)
        runBlocking { controller.takeover(WORKSPACE, ROUTE) }
        val fresh = FakeTransport()
        fresh.failExec = DenCommand.list()

        val error = assertThrows(IOException::class.java) {
            runBlocking { controller.reconnect(WORKSPACE, ROUTE_TWO, fresh) }
        }

        assertEquals("exec failure", error.message)
        runBlocking {
            assertEquals(ROUTE, controller.state()?.route)
            assertEquals(3, controller.state()?.attachedCount)
            assertEquals(0, old.closeCount)
            assertEquals(1, fresh.closeCount)
            assertTrue(fresh.attachCommands.isEmpty())
            assertTrue(old.legs.all { !it.closed })
        }
    }

    @Test
    fun reconnectRequiresFreshRouteAndTransport() {
        val old = FakeTransport()
        val controller = WorkspaceController(old)
        runBlocking { controller.takeover(WORKSPACE, ROUTE) }
        val fresh = FakeTransport()

        assertThrows(IllegalStateException::class.java) {
            runBlocking { controller.reconnect(WORKSPACE, ROUTE, fresh) }
        }
        assertThrows(IllegalStateException::class.java) {
            runBlocking { controller.reconnect(WORKSPACE, ROUTE_TWO, old) }
        }

        runBlocking {
            assertEquals(ROUTE, controller.state()?.route)
            assertEquals(0, old.closeCount)
            assertEquals(0, fresh.closeCount)
            assertTrue(fresh.execCommands.isEmpty())
            assertTrue(old.legs.all { !it.closed })
        }
    }

    @Test
    fun ensureTabAttachesVerifiedNewLegAndRefreshesExistingSelection() = runBlocking {
        val transport = FakeTransport()
        val controller = WorkspaceController(transport)
        controller.takeover(WORKSPACE, ROUTE)
        addLateTab(transport)
        transport.events.clear()
        transport.execCommands.clear()

        val state = controller.ensureTab(WORKSPACE, LATE.name)

        assertEquals(LATE.name, state.selected.identity.name)
        assertEquals(4, state.attachedCount)
        assertEquals(listOf(ROOT, ALPHA, EDITOR, LATE), state.plan.legs)
        assertEquals(LATE, transport.attachIdentities.last())
        assertEquals(DenCommand.attachExisting(LATE, ROUTE), transport.attachCommands.last())
        assertEquals(0, transport.execCommands.count { it == DenCommand.claim(WORKSPACE) })
        assertEquals(0, transport.closeCount)
        assertTrue(transport.legs.take(3).all { !it.closed })

        val attachCount = transport.attachIdentities.size
        val refreshed = controller.ensureTab(WORKSPACE, LATE.name)

        assertEquals(LATE.name, refreshed.selected.identity.name)
        assertEquals(attachCount, transport.attachIdentities.size)
        assertEquals(4, refreshed.attachedCount)
    }

    @Test
    fun ensureTabRejectsStaleAndMissingIdentitiesWithoutMutation() = runBlocking {
        val transport = FakeTransport()
        val controller = WorkspaceController(transport)
        controller.takeover(WORKSPACE, ROUTE)
        addLateTab(transport)
        transport.rowsText = transport.rowsText.replace("\"pid\":1234", "\"pid\":9999")

        val stale = assertThrows(IllegalArgumentException::class.java) {
            runBlocking { controller.ensureTab(WORKSPACE, LATE.name) }
        }

        assertTrue(stale.message.orEmpty().contains("identity changed"))
        assertEquals(3, controller.state()?.attachedCount)
        assertEquals(3, transport.attachIdentities.size)
        assertEquals(0, transport.closeCount)
        assertTrue(transport.legs.all { !it.closed })

        transport.rowsText = ROWS
        transport.zmxText = ZMX
        val missing = assertThrows(IllegalArgumentException::class.java) {
            runBlocking { controller.ensureTab(WORKSPACE, TAB_TWO.name) }
        }

        assertTrue(missing.message.orEmpty().contains("unknown workspace leg"))
        assertEquals(3, controller.state()?.attachedCount)
        assertEquals(3, transport.attachIdentities.size)
        assertTrue(transport.attachSessionCommands.isEmpty())
        assertEquals(0, transport.closeCount)
    }

    @Test
    fun ensureTabAttachFailureCleansOnlyNewRouteAndPreservesAttachment() = runBlocking {
        val transport = FakeTransport()
        val controller = WorkspaceController(transport)
        controller.takeover(WORKSPACE, ROUTE)
        addLateTab(transport)
        transport.failAttach = LATE.name
        transport.events.clear()
        transport.execCommands.clear()

        val error = assertThrows(IOException::class.java) {
            runBlocking { controller.ensureTab(WORKSPACE, LATE.name) }
        }

        assertEquals("attach failure", error.message)
        assertEquals(
            listOf("attach:${LATE.name}", "exec:${DenCommand.detachViewer(LATE.name, ROUTE)}"),
            transport.events.takeLast(2),
        )
        assertEquals(3, controller.state()?.attachedCount)
        assertEquals(ALPHA.name, controller.state()?.selected?.identity?.name)
        assertTrue(transport.legs.take(3).all { !it.closed })
        assertEquals(0, transport.closeCount)
        assertEquals(0, transport.execCommands.count { it == DenCommand.claim(WORKSPACE) })

        controller.detach()

        assertEquals(1, transport.execCommands.count { it == DenCommand.detachViewer(LATE.name, ROUTE) })
    }

    @Test
    fun ensureTabPendingCreationUsesAttachSessionAndWaitsForRealIdentity() = runBlocking {
        val transport = FakeTransport()
        transport.supportsModeHistory = true
        transport.modeHistory = "\u001b[?1002h"
        val controller = WorkspaceController(transport, ensureTabTimeoutMs = 5_000)
        controller.takeover(WORKSPACE, ROUTE)
        val pending = SessionIdentity("workspace-one:pending", 45, 1500)
        var lists = 0
        transport.onList = {
            lists += 1
            if (lists == 3) addTabRow(transport, pending)
        }
        transport.events.clear()
        transport.execCommands.clear()
        transport.attachCommands.clear()
        transport.attachIdentities.clear()

        val state = controller.ensureTab(WORKSPACE, pending.name)

        assertEquals(pending, state.selected.identity)
        assertEquals(4, state.attachedCount)
        assertEquals(listOf(ROOT, ALPHA, EDITOR, pending), state.plan.legs)
        assertEquals(listOf(SessionIdentity(pending.name, 1, 1)), transport.attachSessionIdentities)
        assertEquals(listOf(DenCommand.attachSession(pending.name, ROUTE)), transport.attachSessionCommands)
        assertTrue(transport.attachCommands.isEmpty())
        assertTrue(transport.attachIdentities.isEmpty())
        assertEquals(3, lists)
        assertEquals(3, transport.execCommands.count { it == DenCommand.list() })
        val leg = state.legs.single { it.identity == pending }
        assertTrue(leg.modeHistory.contentEquals(transport.modeHistory.encodeToByteArray()))
        assertTrue(transport.legs.all { !it.closed })
        assertEquals(0, transport.execCommands.count { it == DenCommand.claim(WORKSPACE) })
        assertEquals(0, transport.closeCount)
    }

    @Test
    fun ensureTabPendingCreationWithConcurrentLateTabAttachesBoth() = runBlocking {
        val transport = FakeTransport()
        val controller = WorkspaceController(transport, ensureTabTimeoutMs = 5_000)
        controller.takeover(WORKSPACE, ROUTE)
        val pending = SessionIdentity("workspace-one:pending", 45, 1500)
        val lateTwo = SessionIdentity("workspace-one:late-two", 46, 1600)
        var lists = 0
        transport.onList = {
            lists += 1
            if (lists == 3) {
                addTabRow(transport, pending)
                addTabRow(transport, lateTwo)
            }
        }
        transport.events.clear()
        transport.execCommands.clear()
        transport.attachCommands.clear()
        transport.attachIdentities.clear()

        val state = controller.ensureTab(WORKSPACE, pending.name)

        assertEquals(pending, state.selected.identity)
        assertEquals(5, state.attachedCount)
        assertEquals(listOf(ROOT, ALPHA, EDITOR, lateTwo, pending), state.plan.legs)
        assertEquals(listOf(SessionIdentity(pending.name, 1, 1)), transport.attachSessionIdentities)
        assertEquals(listOf(lateTwo), transport.attachIdentities)
        assertEquals(listOf(DenCommand.attachExisting(lateTwo, ROUTE)), transport.attachCommands)
        assertTrue(transport.legs.all { !it.closed })
        assertEquals(0, transport.closeCount)
    }

    @Test
    fun ensureTabPendingCreationTimeoutCleansUpAndPreservesOldAttachment() = runBlocking {
        val transport = FakeTransport()
        val controller = WorkspaceController(transport, ensureTabTimeoutMs = 100)
        controller.takeover(WORKSPACE, ROUTE)
        val pending = SessionIdentity("workspace-one:pending", 45, 1500)
        transport.events.clear()
        transport.execCommands.clear()
        transport.attachCommands.clear()
        transport.attachIdentities.clear()

        val error = assertThrows(IllegalArgumentException::class.java) {
            runBlocking { controller.ensureTab(WORKSPACE, pending.name) }
        }

        assertTrue(error.message.orEmpty().contains("pending tab did not appear after attach"))
        assertEquals(listOf(SessionIdentity(pending.name, 1, 1)), transport.attachSessionIdentities)
        assertEquals(listOf(DenCommand.attachSession(pending.name, ROUTE)), transport.attachSessionCommands)
        assertTrue(transport.attachCommands.isEmpty())
        assertEquals(
            listOf(
                "close:${pending.name}",
                "exec:${DenCommand.detachViewer(pending.name, ROUTE)}",
            ),
            transport.events.takeLast(2),
        )
        assertEquals(3, controller.state()?.attachedCount)
        assertEquals(ALPHA.name, controller.state()?.selected?.identity?.name)
        assertEquals(3, transport.legs.count { !it.closed })
        assertEquals(1, transport.legs.count { it.closed })
        assertEquals(0, transport.closeCount)
    }

    @Test
    fun ensureTabPendingCreationAttachFailureCleansUp() = runBlocking {
        val transport = FakeTransport()
        val controller = WorkspaceController(transport, ensureTabTimeoutMs = 100)
        controller.takeover(WORKSPACE, ROUTE)
        val pending = SessionIdentity("workspace-one:pending", 45, 1500)
        transport.failAttach = pending.name
        transport.events.clear()
        transport.attachCommands.clear()
        transport.attachIdentities.clear()

        val error = assertThrows(IOException::class.java) {
            runBlocking { controller.ensureTab(WORKSPACE, pending.name) }
        }

        assertEquals("attach failure", error.message)
        assertEquals(listOf(DenCommand.attachSession(pending.name, ROUTE)), transport.attachSessionCommands)
        assertEquals(
            listOf("exec:${DenCommand.detachViewer(pending.name, ROUTE)}"),
            transport.events.takeLast(1),
        )
        assertEquals(3, controller.state()?.attachedCount)
        assertEquals(ALPHA.name, controller.state()?.selected?.identity?.name)
        assertTrue(transport.legs.all { !it.closed })
        assertEquals(0, transport.closeCount)
    }

    @Test
    fun ensureTabAttachesAllMissingLateRealTabs() = runBlocking {
        val transport = FakeTransport()
        val controller = WorkspaceController(transport)
        controller.takeover(WORKSPACE, ROUTE)
        val lateTwo = SessionIdentity("workspace-one:late-two", 46, 1600)
        addTabRow(transport, LATE)
        addTabRow(transport, lateTwo)
        transport.events.clear()
        transport.execCommands.clear()
        transport.attachCommands.clear()
        transport.attachIdentities.clear()

        val state = controller.ensureTab(WORKSPACE, LATE.name)

        assertEquals(LATE.name, state.selected.identity.name)
        assertEquals(5, state.attachedCount)
        assertEquals(listOf(ROOT, ALPHA, EDITOR, LATE, lateTwo), state.plan.legs)
        assertEquals(listOf(LATE, lateTwo), transport.attachIdentities)
        assertEquals(
            listOf(DenCommand.attachExisting(LATE, ROUTE), DenCommand.attachExisting(lateTwo, ROUTE)),
            transport.attachCommands,
        )
        assertTrue(transport.attachSessionCommands.isEmpty())
        assertTrue(transport.legs.take(3).all { !it.closed })
        assertEquals(0, transport.execCommands.count { it == DenCommand.claim(WORKSPACE) })
        assertEquals(0, transport.closeCount)
    }

    @Test
    fun ensureTabDoesNotCreateMissingWorkspaceRoot() = runBlocking {
        val transport = FakeTransport(
            rowsText = ROWS.lines().filterNot { it.contains("\"kind\":\"workspace\"") }.joinToString("\n"),
            zmxText = listOf(EDITOR.name, ALPHA.name, TAB_TWO.name).joinToString("\n", postfix = "\n"),
        )
        val controller = WorkspaceController(transport, ensureTabTimeoutMs = 100)
        controller.takeover(WORKSPACE, ROUTE)
        transport.events.clear()
        transport.attachCommands.clear()
        transport.attachIdentities.clear()

        val error = assertThrows(IllegalArgumentException::class.java) {
            runBlocking { controller.ensureTab(WORKSPACE, WORKSPACE) }
        }

        assertTrue(error.message.orEmpty().contains("unknown workspace leg"))
        assertTrue(transport.attachSessionCommands.isEmpty())
        assertTrue(transport.attachCommands.isEmpty())
        assertEquals(2, controller.state()?.attachedCount)
        assertEquals(0, transport.closeCount)
    }

    @Test
    fun missingAttachReadyAllowsListingButFailsBeforeMutation() {
        val transport = FakeTransport(pingText = PING_WITHOUT_READY)
        val controller = WorkspaceController(transport)

        val workspaces = runBlocking { controller.listWorkspaces() }
        assertEquals(listOf(WORKSPACE, "workspace-two"), workspaces.map { it.workspace })
        transport.events.clear()

        val error = assertThrows(IllegalStateException::class.java) {
            runBlocking { controller.takeover(WORKSPACE, ROUTE) }
        }

        assertTrue(error.message.orEmpty().contains("attach-ready"))
        assertEquals(listOf("exec:${DenCommand.ping()}"), transport.events)
        assertTrue(transport.attachCommands.isEmpty())
        assertEquals(0, transport.closeCount)
    }

    @Test
    fun missingCapabilityFailsBeforeMutation() {
        val transport = FakeTransport(pingText = PING_WITHOUT_CAPABILITY)
        val controller = WorkspaceController(transport)

        val error = assertThrows(IllegalStateException::class.java) {
            runBlocking { controller.listWorkspaces() }
        }

        assertTrue(error.message.orEmpty().contains("capability"))
        assertEquals(listOf("exec:${DenCommand.ping()}"), transport.events)
        assertTrue(transport.attachCommands.isEmpty())
        assertEquals(0, transport.closeCount)
    }
}
