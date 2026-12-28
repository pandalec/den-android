package de.pandale.den.android.core

import java.io.IOException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val PICKER = "ssh-newworkspace-42"
private const val WORKSPACE = "workspace-new"
private val ROOT = SessionIdentity(WORKSPACE, 50, 2000)
private val TAB = SessionIdentity("$WORKSPACE:editor", 51, 2001)
private val ROUTE = ViewerRoute("/run/user/1000/den/picker-one.sock", "android-one")
private val ROUTE_TWO = ViewerRoute("/run/user/1000/den/picker-two.sock", "android-one")
private const val PING =
    """{"protocol_version":2,"protocol_min":2,"version":"0.10.9","backend":"niri","compositor":true,"capabilities":48}"""

private class PickerLeg(override val identity: SessionIdentity) : AttachLeg {
    override val output = Channel<ByteArray>(Channel.UNLIMITED)
    val inputs = mutableListOf<ByteArray>()
    var closed = false
    var readyCalls = 0

    override suspend fun awaitReady() {
        readyCalls += 1
    }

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
        output.close()
    }
}

private class PickerTransport : WorkspaceTransport {
    val execCommands = mutableListOf<String>()
    val attachCommands = mutableListOf<String>()
    val sessionAttachCommands = mutableListOf<String>()
    val legs = mutableListOf<PickerLeg>()
    private val rows = mutableListOf<String>()
    private val zmxNames = mutableSetOf<String>()
    var failSessionAttach: String? = null
    var hangSessionAttach: String? = null
    var listPickerSession = true
    var pickerHost: String? = null
    var pickerRemote: Boolean? = null
    var pickerViewedFrom: String? = null
    var closeCount = 0

    override suspend fun exec(command: String): CommandResult {
        execCommands += command
        val stdout = when (command) {
            DenCommand.ping() -> PING
            DenCommand.list() -> rows.joinToString(",\n", "[\n", "\n]")
            DenCommand.zmxList() -> if (zmxNames.isEmpty()) {
                ""
            } else {
                zmxNames.joinToString("\n", postfix = "\n")
            }
            else -> ""
        }
        return CommandResult(command, 0, stdout, "")
    }

    override suspend fun attach(command: String, identity: SessionIdentity): AttachLeg {
        attachCommands += command
        return PickerLeg(identity).also { legs += it }
    }

    override suspend fun attachSession(command: String, identity: SessionIdentity): AttachLeg {
        sessionAttachCommands += command
        if (identity.name == failSessionAttach) {
            throw IOException("picker attach failure")
        }
        if (identity.name == hangSessionAttach) {
            awaitCancellation()
        }
        val leg = PickerLeg(identity).also { legs += it }
        when (identity.name) {
            ROOT.name -> addRow(ROOT, "workspace", null, "new")
            TAB.name -> addRow(TAB, "tab", WORKSPACE, "editor")
            else -> if (listPickerSession && WorkspacePicker.isPicker(identity.name)) {
                addRow(
                    identity,
                    "ssh",
                    null,
                    identity.name,
                    host = pickerHost,
                    remote = pickerRemote,
                    viewedFrom = pickerViewedFrom,
                )
            }
        }
        return leg
    }

    override suspend fun close() {
        closeCount += 1
    }

    private fun addRow(
        identity: SessionIdentity,
        kind: String,
        workspace: String?,
        display: String,
        host: String? = null,
        remote: Boolean? = null,
        viewedFrom: String? = null,
    ) {
        val workspaceJson = workspace?.let { "\"$it\"" } ?: "null"
        val fields = buildString {
            if (host != null) append(",\"host\":\"").append(host).append('"')
            if (remote != null) append(",\"remote\":").append(remote)
            if (viewedFrom != null) append(",\"viewed_from\":\"").append(viewedFrom).append('"')
        }
        rows += """{"name":"${identity.name}","kind":"$kind","display":"$display","workspace":$workspaceJson,"created":${identity.created},"pid":${identity.pid}$fields}"""
        zmxNames += identity.name
    }
}

private data class PickerPolicy(
    val name: String,
    val host: String? = null,
    val remote: Boolean? = null,
    val viewedFrom: String? = null,
)

private val LOCAL_PICKER_POLICIES = listOf(
    PickerPolicy("host-absent-remote-absent"),
    PickerPolicy("host-present-remote-absent", host = "desktop"),
    PickerPolicy("host-present-remote-false", host = "desktop", remote = false),
    PickerPolicy("viewed-from", viewedFrom = "notebook"),
)

private val REMOTE_PICKER_POLICIES = listOf(
    PickerPolicy("host-present", host = "desktop", remote = true),
    PickerPolicy("host-absent", remote = true),
    PickerPolicy("viewed-from", remote = true, viewedFrom = "notebook"),
)

private fun PickerTransport.applyPolicy(policy: PickerPolicy): PickerTransport {
    pickerHost = policy.host
    pickerRemote = policy.remote
    pickerViewedFrom = policy.viewedFrom
    return this
}

class WorkspacePickerControllerTest {
    @Test
    fun pickerNamesMatchTheDenContract() {
        assertTrue(WorkspacePicker.isPicker("ssh-newworkspace-0"))
        assertTrue(WorkspacePicker.isPicker(PICKER))
        assertTrue(WorkspacePicker.isPicker("ssh-newworkspace-4294967295"))
        assertFalse(WorkspacePicker.isPicker("ssh-newworkspace-"))
        assertFalse(WorkspacePicker.isPicker("ssh-newworkspace-12x"))
        assertTrue(WorkspacePicker.isPicker("ssh-newworkspace-4294967296"))
        assertFalse(WorkspacePicker.isPicker("ssh-newworkspace-42:tool"))
        assertFalse(WorkspacePicker.isPicker(WORKSPACE))
        assertEquals(
            "ssh-newworkspace-19088743",
            WorkspacePicker.fromNonce("0123456789abcdef0123456789abcdef"),
        )
    }

    @Test
    fun openPickerUsesCreateOnDemandAttachSession() = runBlocking {
        val transport = PickerTransport()
        val controller = WorkspaceController(transport)

        val state = controller.openPicker(PICKER, ROUTE)

        assertEquals(PICKER, state.plan.workspace)
        assertEquals(PICKER, state.selected.identity.name)
        assertEquals(listOf(DenCommand.attachSession(PICKER, ROUTE)), transport.sessionAttachCommands)
        assertTrue(transport.attachCommands.isEmpty())
        assertTrue(transport.execCommands.contains(DenCommand.fzfAvailable()))
        assertFalse(transport.execCommands.contains(DenCommand.detachAllClients(PICKER)))
        assertEquals(1, state.attachedCount)
        assertEquals(1, transport.legs.single().readyCalls)
        controller.detach()
    }

    @Test
    fun pickerReadyRejectsPrintedErrorWithoutASession() = runBlocking {
        val transport = PickerTransport()
        transport.listPickerSession = false
        val controller = WorkspaceController(transport, pickerReadyTimeoutMs = 50)

        val error = try {
            controller.openPicker(PICKER, ROUTE)
            null
        } catch (error: Throwable) {
            error
        }

        assertTrue("error=$error", error is TimeoutCancellationException)
        assertEquals(null, controller.state())
        assertTrue(transport.legs.single().closed)
    }

    @Test
    fun pickerHandoffCreatesRealIdentitiesAndRetiresOnlyThePicker() = runBlocking {
        val transport = PickerTransport()
        val controller = WorkspaceController(transport)
        controller.openPicker(PICKER, ROUTE)
        val pickerLeg = transport.legs.single()

        val state = controller.openWorkspaceFromPicker(
            WORKSPACE,
            listOf(ROOT.name, TAB.name),
            PICKER,
        )

        assertEquals(WORKSPACE, state.plan.workspace)
        assertEquals(listOf(ROOT, TAB), state.plan.legs)
        assertEquals(listOf(ROOT, TAB), state.legs.map { it.identity })
        assertEquals(ROOT, state.selected.identity)
        assertFalse(pickerLeg.closed)
        assertTrue(transport.legs.filter { it !== pickerLeg }.all { !it.closed })
        assertTrue(transport.legs.filter { it !== pickerLeg }.all { it.readyCalls == 0 })
        assertEquals(
            listOf(
                DenCommand.attachSession(PICKER, ROUTE),
                DenCommand.attachSession(ROOT.name, ROUTE),
                DenCommand.attachSession(TAB.name, ROUTE),
            ),
            transport.sessionAttachCommands,
        )
        assertTrue(transport.attachCommands.isEmpty())
        assertFalse(transport.execCommands.contains(DenCommand.detachAllClients(ROOT.name)))
        assertFalse(transport.execCommands.contains(DenCommand.detachAllClients(TAB.name)))
        assertFalse(transport.execCommands.contains(DenCommand.detachViewer(PICKER, ROUTE)))

        val rootLeg = transport.legs.single { it.identity.name == ROOT.name }
        state.legs.single { it.identity == ROOT }.writeInput(byteArrayOf(7, 8))
        assertTrue(rootLeg.inputs.single().contentEquals(byteArrayOf(7, 8)))
        controller.detach()
        assertTrue(transport.execCommands.contains(DenCommand.detachViewer(PICKER, ROUTE)))
    }

    @Test
    fun failedHandoffKeepsPickerAndCleansPartialCreation() = runBlocking {
        val transport = PickerTransport()
        val controller = WorkspaceController(transport)
        controller.openPicker(PICKER, ROUTE)
        val pickerLeg = transport.legs.single()
        transport.failSessionAttach = TAB.name

        val error = try {
            controller.openWorkspaceFromPicker(WORKSPACE, listOf(ROOT.name, TAB.name), PICKER)
            null
        } catch (error: Throwable) {
            error
        }

        assertNotNull(error)
        assertEquals(PICKER, controller.state()?.plan?.workspace)
        assertFalse(pickerLeg.closed)
        assertTrue(transport.legs.single { it.identity.name == ROOT.name }.closed)
        assertTrue(transport.execCommands.contains(DenCommand.detachViewer(ROOT.name, ROUTE)))
        assertFalse(transport.execCommands.contains(DenCommand.focus(WORKSPACE)))
        controller.detach()
    }

    @Test
    fun handoffFromAnotherSessionHasNoSideEffects() = runBlocking {
        val transport = PickerTransport()
        val controller = WorkspaceController(transport)
        controller.openPicker(PICKER, ROUTE)
        val commandCount = transport.execCommands.size
        val legCount = transport.legs.size

        val error = try {
            controller.openWorkspaceFromPicker(WORKSPACE, listOf(ROOT.name), "ssh-newworkspace-43")
            null
        } catch (error: Throwable) {
            error
        }

        assertNotNull(error)
        assertEquals(PICKER, controller.state()?.plan?.workspace)
        assertEquals(commandCount, transport.execCommands.size)
        assertEquals(legCount, transport.legs.size)
        controller.detach()
    }

    @Test
    fun handoffTimeoutIsBoundedAndKeepsPicker() = runBlocking {
        val transport = PickerTransport()
        val controller = WorkspaceController(transport, pickerHandoffTimeoutMs = 50, cleanupTimeoutMs = 10)
        controller.openPicker(PICKER, ROUTE)
        val pickerLeg = transport.legs.single()
        transport.hangSessionAttach = ROOT.name
        val started = System.nanoTime()

        val error = try {
            controller.openWorkspaceFromPicker(WORKSPACE, listOf(ROOT.name), PICKER)
            null
        } catch (error: Throwable) {
            error
        }

        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(error is TimeoutCancellationException)
        assertTrue("handoff took ${elapsedMs}ms", elapsedMs < 5_000)
        assertEquals(PICKER, controller.state()?.plan?.workspace)
        assertFalse(pickerLeg.closed)
        controller.detach()
    }

    @Test
    fun pickerReadyAcceptsLocalRowsUsingRemoteDiscriminator() = runBlocking {
        for (policy in LOCAL_PICKER_POLICIES) {
            val transport = PickerTransport().applyPolicy(policy)
            val controller = WorkspaceController(transport)

            val state = controller.openPicker(PICKER, ROUTE)

            assertEquals(policy.name, PICKER, state.plan.workspace)
            controller.detach()
        }
    }

    @Test
    fun pickerReadyRejectsRemoteTableRows() = runBlocking {
        for (policy in REMOTE_PICKER_POLICIES) {
            val transport = PickerTransport().applyPolicy(policy)
            val controller = WorkspaceController(transport, pickerReadyTimeoutMs = 50)

            val error = try {
                controller.openPicker(PICKER, ROUTE)
                null
            } catch (error: Throwable) {
                error
            }

            assertTrue(policy.name, error is TimeoutCancellationException)
            assertTrue(policy.name, transport.legs.single().closed)
            assertNull(policy.name, controller.state())
        }
    }

    @Test
    fun pickerReconnectAcceptsLocalRowsUsingRemoteDiscriminator() = runBlocking {
        for (policy in LOCAL_PICKER_POLICIES) {
            val oldTransport = PickerTransport()
            val controller = WorkspaceController(oldTransport)
            controller.openPicker(PICKER, ROUTE)
            val newTransport = PickerTransport().applyPolicy(policy)

            val state = controller.reconnect(PICKER, ROUTE_TWO, newTransport)

            assertEquals(policy.name, PICKER, state.plan.workspace)
            assertEquals(policy.name, ROUTE_TWO, state.route)
            controller.detach()
        }
    }

    @Test
    fun pickerReconnectRejectsRemoteTableRows() = runBlocking {
        for (policy in REMOTE_PICKER_POLICIES) {
            val oldTransport = PickerTransport()
            val controller = WorkspaceController(oldTransport, pickerReadyTimeoutMs = 50)
            controller.openPicker(PICKER, ROUTE)
            val newTransport = PickerTransport().applyPolicy(policy)

            val error = try {
                controller.reconnect(PICKER, ROUTE_TWO, newTransport)
                null
            } catch (error: Throwable) {
                error
            }

            assertTrue(policy.name, error is TimeoutCancellationException)
            assertTrue(policy.name, newTransport.legs.single().closed)
            assertNull(policy.name, controller.state())
        }
    }

    @Test
    fun pickerReconnectReusesNameAndSessionAttach() = runBlocking {
        val oldTransport = PickerTransport()
        val controller = WorkspaceController(oldTransport)
        controller.openPicker(PICKER, ROUTE)
        val oldLeg = oldTransport.legs.single()
        val newTransport = PickerTransport()

        val state = controller.reconnect(PICKER, ROUTE_TWO, newTransport)

        assertEquals(PICKER, state.plan.workspace)
        assertEquals(ROUTE_TWO, state.route)
        assertTrue(oldLeg.closed)
        assertEquals(1, oldTransport.closeCount)
        assertEquals(
            listOf(DenCommand.attachSession(PICKER, ROUTE_TWO)),
            newTransport.sessionAttachCommands,
        )
        assertTrue(newTransport.execCommands.contains(DenCommand.list()))
        assertFalse(newTransport.execCommands.contains(DenCommand.detachAllClients(PICKER)))
        assertEquals(1, newTransport.legs.single().readyCalls)
        controller.detach()
    }
}
