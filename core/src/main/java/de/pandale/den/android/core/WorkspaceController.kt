package de.pandale.den.android.core

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

private const val LEGACY_CLEANUP_TIMEOUT_MS = 5_000L
private const val CREATE_WORKSPACE_TIMEOUT_MS = 10_000L
private const val PICKER_HANDOFF_TIMEOUT_MS = 12_000L
private const val PICKER_READY_TIMEOUT_MS = 10_000L
private const val ENSURE_TAB_TIMEOUT_MS = 5_000L

data class CommandResult(
    val command: String,
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
) {
    fun requireSuccess(): CommandResult {
        if (exitCode != 0) {
            val detail = stderr.ifBlank { stdout }.ifBlank { "no output" }
            throw IllegalStateException("command exited $exitCode: $command: $detail")
        }
        return this
    }
}

class ClaimedByOtherException(message: String) : IOException(message)

interface AttachLeg {
    val identity: SessionIdentity
    val output: ReceiveChannel<ByteArray>
    val modeHistory: ByteArray
        get() = byteArrayOf()
    suspend fun writeInput(data: ByteArray)
    suspend fun resize(widthChars: Int, heightRows: Int, widthPixels: Int, heightPixels: Int): Boolean
    suspend fun awaitReady() = Unit
    suspend fun close()
}

interface WorkspaceTransport {
    val supportsModeHistory: Boolean
        get() = false
    suspend fun exec(command: String): CommandResult
    suspend fun attach(command: String, identity: SessionIdentity): AttachLeg
    suspend fun attachSession(command: String, identity: SessionIdentity): AttachLeg = attach(command, identity)
    suspend fun close()
}

data class ControllerState(
    val plan: WorkspaceAttach,
    val selected: RenderTab,
    val route: ViewerRoute,
    val legs: List<AttachLeg>,
) {
    val attachedCount: Int
        get() = legs.size
}

class WorkspaceController(
    private var transport: WorkspaceTransport,
    private val pickerHandoffTimeoutMs: Long = PICKER_HANDOFF_TIMEOUT_MS,
    private val cleanupTimeoutMs: Long = LEGACY_CLEANUP_TIMEOUT_MS,
    private val pickerReadyTimeoutMs: Long = PICKER_READY_TIMEOUT_MS,
    private val ensureTabTimeoutMs: Long = ENSURE_TAB_TIMEOUT_MS,
) {
    init {
        require(pickerHandoffTimeoutMs > 0)
        require(cleanupTimeoutMs > 0)
        require(pickerReadyTimeoutMs > 0)
        require(ensureTabTimeoutMs > 0)
    }

    private val mutex = Mutex()
    private var currentPlan: WorkspaceAttach? = null
    private var currentSelection: RenderTab? = null
    private var currentRoute: ViewerRoute? = null
    private var attempted: List<SessionIdentity> = emptyList()
    private var legs: List<AttachLeg> = emptyList()
    private var closed = false

    suspend fun listWorkspaces(): List<WorkspaceAttach> = withLock {
        check(!closed) { "controller is closed; create a new controller for a new transport" }
        val snapshot = readSnapshot()
        AttachPlan.all(snapshot.rows, snapshot.zmxNames)
    }

    suspend fun openPicker(workspace: String, route: ViewerRoute): ControllerState = withLock {
        check(!closed) { "controller is closed; create a new controller for a new transport" }
        check(currentPlan == null && currentRoute == null && attempted.isEmpty() && legs.isEmpty()) {
            "workspace already attached"
        }
        WorkspacePicker.requireValid(workspace)
        currentRoute = route
        val identity = WorkspacePicker.identity(workspace)
        try {
            transport.exec(DenCommand.fzfAvailable()).requireSuccess()
            attempted += identity
            legs += attachPickerLeg(transport, DenCommand.attachSession(workspace, route), identity)
            currentPlan = WorkspacePicker.plan(workspace)
            currentSelection = checkNotNull(currentPlan).selected()
            stateLocked()
        } catch (error: Throwable) {
            withContext(NonCancellable) { compensate(workspace, route, error) }
            throw error
        }
    }

    suspend fun takeover(workspace: String, route: ViewerRoute): ControllerState = withLock {
        check(!closed) { "controller is closed; create a new controller for a new transport" }
        check(currentPlan == null && currentRoute == null && attempted.isEmpty() && legs.isEmpty()) {
            "workspace already attached"
        }
        val snapshot = readSnapshot(requireAttachReady = true)
        val fresh = AttachPlan.forWorkspace(snapshot.rows, snapshot.zmxNames, workspace)
        currentRoute = route
        try {
            transport.exec(DenCommand.claim(workspace)).requireSuccess()
            for (identity in fresh.legs) {
                attempted += identity
                transport.exec(DenCommand.detachAllClients(identity.name)).requireSuccess()
                val leg = attachLeg(transport, DenCommand.attachExisting(identity, route), identity)
                legs += leg
            }
            currentPlan = fresh
            currentSelection = fresh.selected()
            stateLocked()
        } catch (error: Throwable) {
            withContext(NonCancellable) { compensate(workspace, route, error) }
            throw error
        }
    }

    suspend fun reconnect(
        workspace: String,
        route: ViewerRoute,
        newTransport: WorkspaceTransport,
    ): ControllerState = withLock {
        check(!closed) { "controller is closed; create a new controller for a new transport" }
        val previous = currentPlan ?: throw IllegalStateException("no workspace attached")
        val previousRoute = checkNotNull(currentRoute)
        val previousSelection = currentSelection?.identity?.name
        check(workspace == previous.workspace) { "workspace does not match the attached plan" }
        check(route.path != previousRoute.path) { "reconnect requires a fresh route" }
        check(newTransport !== transport) { "reconnect requires a new transport" }
        if (WorkspacePicker.isPicker(previous.workspace)) {
            return@withLock reconnectPicker(
                previous,
                previousRoute,
                previousSelection,
                route,
                newTransport,
            )
        }
        val fresh = try {
            val snapshot = readSnapshot(newTransport, requireAttachReady = true)
            AttachPlan.validateReconnect(previous, snapshot.rows, snapshot.zmxNames)
        } catch (error: Throwable) {
            try {
                newTransport.close()
            } catch (closeError: Throwable) {
                suppress(error, closeError)
            }
            throw error
        }
        val oldLegs = legs
        val oldTransport = transport
        transport = newTransport
        withContext(NonCancellable) {
            try {
                withTimeoutOrNull(cleanupTimeoutMs) {
                    closeLegacy(oldLegs, oldTransport, attempted, previousRoute)
                }
            } finally {
                try {
                    oldTransport.close()
                } catch (_: Throwable) {
                }
            }
        }
        reset()
        currentRoute = route
        try {
            var claimed = false
            for (identity in fresh.legs) {
                attempted += identity
                transport.exec(DenCommand.detachAllClients(identity.name)).requireSuccess()
                while (true) {
                    try {
                        val leg = attachLeg(transport, DenCommand.attachExisting(identity, route), identity)
                        legs += leg
                        break
                    } catch (error: ClaimedByOtherException) {
                        if (claimed) throw error
                        transport.exec(DenCommand.claim(workspace)).requireSuccess()
                        claimed = true
                    }
                }
            }
            currentPlan = fresh
            currentSelection = if (previousSelection != null &&
                fresh.legs.any { it.name == previousSelection }
            ) {
                fresh.selected(previousSelection)
            } else {
                fresh.selected()
            }
            stateLocked()
        } catch (error: Throwable) {
            withContext(NonCancellable) { compensate(workspace, route, error) }
            throw error
        }
    }

    private suspend fun reconnectPicker(
        previous: WorkspaceAttach,
        previousRoute: ViewerRoute,
        previousSelection: String?,
        route: ViewerRoute,
        newTransport: WorkspaceTransport,
    ): ControllerState {
        try {
            newTransport.exec(DenCommand.fzfAvailable()).requireSuccess()
        } catch (error: Throwable) {
            try {
                newTransport.close()
            } catch (closeError: Throwable) {
                suppress(error, closeError)
            }
            throw error
        }
        val oldLegs = legs
        val oldTransport = transport
        transport = newTransport
        withContext(NonCancellable) {
            try {
                withTimeoutOrNull(cleanupTimeoutMs) {
                    closeLegacy(oldLegs, oldTransport, attempted, previousRoute)
                }
            } finally {
                try {
                    oldTransport.close()
                } catch (_: Throwable) {
                }
            }
        }
        reset()
        currentRoute = route
        val identity = WorkspacePicker.identity(previous.workspace)
        return try {
            attempted += identity
            legs += attachPickerLeg(
                transport,
                DenCommand.attachSession(identity.name, route),
                identity,
            )
            currentPlan = previous
            currentSelection = previous.selected(previousSelection)
            stateLocked()
        } catch (error: Throwable) {
            withContext(NonCancellable) { compensate(previous.workspace, route, error) }
            throw error
        }
    }

    suspend fun select(session: String): RenderTab = withLock {
        val plan = currentPlan ?: throw IllegalStateException("no workspace attached")
        val next = plan.selected(session)
        currentSelection = next
        next
    }

    suspend fun ensureTab(workspace: String, session: String): ControllerState = withLock {
        check(!closed) { "controller is closed; create a new controller for a new transport" }
        val previous = currentPlan ?: throw IllegalStateException("no workspace attached")
        check(workspace == previous.workspace) { "workspace does not match the attached plan" }
        SessionName.requireValid(session)
        val previousState = stateLocked()
        val route = checkNotNull(currentRoute)
        val snapshot = readSnapshot(requireAttachReady = true)
        var fresh = AttachPlan.forWorkspace(snapshot.rows, snapshot.zmxNames, workspace)
        verifyPreviousLegs(previous, fresh)
        val pending = fresh.legs.none { it.name == session }
        if (pending) {
            require(session != workspace && ClientRequestParser.isMemberName(session, workspace)) {
                "unknown workspace leg"
            }
        }
        val addedLegs = mutableListOf<AttachLeg>()
        val attemptedNew = mutableListOf<SessionIdentity>()
        try {
            if (pending) {
                val placeholder = SessionIdentity(session, 1, 1)
                attemptedNew += placeholder
                val leg = transport.attachSession(DenCommand.attachSession(session, route), placeholder)
                addedLegs += leg
                val resolved = awaitPendingTab(workspace, session, previous)
                fresh = resolved.first
                addedLegs[addedLegs.lastIndex] =
                    identifiedLeg(leg, resolved.second, readModeHistory(transport, resolved.second))
            }
            val previousNames = previous.legs.mapTo(HashSet()) { it.name }
            val missing = fresh.legs.filter { identity ->
                identity.name !in previousNames && addedLegs.none { added -> added.identity.name == identity.name }
            }
            for (identity in missing) {
                attemptedNew += identity
                transport.exec(DenCommand.detachAllClients(identity.name)).requireSuccess()
                addedLegs += attachLeg(transport, DenCommand.attachExisting(identity, route), identity)
            }
        } catch (error: Throwable) {
            withContext(NonCancellable) {
                for (leg in addedLegs.asReversed()) {
                    try {
                        leg.close()
                    } catch (closeError: Throwable) {
                        suppress(error, closeError)
                    }
                }
                for (identity in attemptedNew.asReversed()) {
                    try {
                        transport.exec(DenCommand.detachViewer(identity.name, route)).requireSuccess()
                    } catch (cleanupError: Throwable) {
                        suppress(error, cleanupError)
                    }
                }
            }
            throw error
        }
        val attached = (previousState.legs + addedLegs).associateBy { it.identity }
        legs = fresh.legs.map { identity -> checkNotNull(attached[identity]) }
        attempted = fresh.legs
        currentPlan = fresh
        currentSelection = fresh.selected(session)
        stateLocked()
    }

    private fun verifyPreviousLegs(previous: WorkspaceAttach, fresh: WorkspaceAttach) {
        val freshIdentities = fresh.legs.associateBy { it.name }
        for (identity in previous.legs) {
            require(freshIdentities[identity.name] == identity) { "workspace identity changed" }
        }
    }

    private suspend fun awaitPendingTab(
        workspace: String,
        session: String,
        previous: WorkspaceAttach,
    ): Pair<WorkspaceAttach, SessionIdentity> {
        val deadline = System.nanoTime() + ensureTabTimeoutMs * 1_000_000L
        var lastError: Exception? = null
        while (true) {
            val fresh = try {
                val snapshot = readSnapshot(requireAttachReady = true)
                AttachPlan.forWorkspace(snapshot.rows, snapshot.zmxNames, workspace)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                lastError = error
                null
            }
            if (fresh != null) {
                // Publication uses this snapshot, so previous legs must still match it, not only the first one.
                verifyPreviousLegs(previous, fresh)
                val identity = fresh.legs.firstOrNull { it.name == session }
                if (identity != null) {
                    return fresh to identity
                }
                lastError = IllegalStateException("pending tab is not listed yet: $session")
            }
            if (System.nanoTime() >= deadline) {
                val failure = IllegalArgumentException("pending tab did not appear after attach: $session")
                lastError?.let { failure.addSuppressed(it) }
                throw failure
            }
            delay(50)
        }
    }

    suspend fun openWorkspaceFromPicker(
        workspace: String,
        members: List<String>,
        from: String?,
    ): ControllerState = withLock {
        check(!closed) { "controller is closed; create a new controller for a new transport" }
        val previous = currentPlan ?: throw IllegalStateException("no workspace attached")
        val previousRoute = checkNotNull(currentRoute)
        check(WorkspacePicker.isPicker(previous.workspace)) { "active workspace is not a picker" }
        check(from == previous.workspace) { "open-workspace did not come from the active picker" }
        SessionName.requireValid(workspace)
        require(members.isNotEmpty()) { "workspace has no members" }
        require(members.size == members.toSet().size) { "workspace members are duplicated" }
        require(members.all { it == workspace || it.startsWith("$workspace:") }) {
            "workspace member has a different workspace"
        }
        val previousAttempted = attempted
        val newLegs = mutableListOf<AttachLeg>()
        val attemptedNew = mutableListOf<SessionIdentity>()
        withTimeout(pickerHandoffTimeoutMs) {
            try {
                for (member in members) {
                    SessionName.requireValid(member)
                    val pendingIdentity = SessionIdentity(member, 1, 1)
                    attemptedNew += pendingIdentity
                    newLegs += transport.attachSession(
                        DenCommand.attachSession(member, previousRoute),
                        pendingIdentity,
                    )
                }
                val fresh = readCreatedWorkspace(workspace, members)
                val selection = fresh.selected(members.first())
                val readyLegs = fresh.legs.map { identity ->
                    val leg = newLegs[members.indexOf(identity.name)]
                    identifiedLeg(leg, identity, readModeHistory(transport, identity))
                }
                legs = readyLegs
                attempted = (fresh.legs + previousAttempted).distinct()
                currentPlan = fresh
                currentSelection = selection
                stateLocked()
            } catch (error: Throwable) {
                withContext(NonCancellable) {
                    withTimeoutOrNull(cleanupTimeoutMs) {
                        for (leg in newLegs.asReversed()) {
                            try {
                                leg.close()
                            } catch (cleanupError: CancellationException) {
                                throw cleanupError
                            } catch (cleanupError: Throwable) {
                                suppress(error, cleanupError)
                            }
                        }
                        for (identity in attemptedNew.asReversed()) {
                            try {
                                transport.exec(DenCommand.detachViewer(identity.name, previousRoute)).requireSuccess()
                            } catch (cleanupError: CancellationException) {
                                throw cleanupError
                            } catch (cleanupError: Throwable) {
                                suppress(error, cleanupError)
                            }
                        }
                    }
                }
                throw error
            }
        }
    }

    suspend fun state(): ControllerState? = withLock {
        val plan = currentPlan
        if (plan == null) {
            null
        } else {
            ControllerState(
                plan = plan,
                selected = checkNotNull(currentSelection),
                route = checkNotNull(currentRoute),
                legs = legs.toList(),
            )
        }
    }

    suspend fun detach() {
        withContext(NonCancellable) {
            withLock { detachLocked() }
        }
    }

    suspend fun releaseWorkspace() {
        withContext(NonCancellable) {
            withLock { releaseWorkspaceLocked() }
        }
    }

    private suspend fun releaseWorkspaceLocked() {
        val route = currentRoute ?: return
        var failure: Throwable? = null
        for (leg in legs.asReversed()) {
            try {
                leg.close()
            } catch (error: Throwable) {
                failure = record(failure, error)
            }
        }
        for (identity in attempted.asReversed()) {
            try {
                transport.exec(DenCommand.detachViewer(identity.name, route)).requireSuccess()
            } catch (error: Throwable) {
                failure = record(failure, error)
            }
        }
        reset()
        failure?.let { throw it }
    }

    private suspend fun detachLocked() {
        val route = currentRoute ?: return
        closed = true
        var failure: Throwable? = null
        for (leg in legs.asReversed()) {
            try {
                leg.close()
            } catch (error: Throwable) {
                failure = record(failure, error)
            }
        }
        for (identity in attempted.asReversed()) {
            try {
                transport.exec(DenCommand.detachViewer(identity.name, route)).requireSuccess()
            } catch (error: Throwable) {
                failure = record(failure, error)
            }
        }
        try {
            transport.close()
        } catch (error: Throwable) {
            failure = record(failure, error)
        }
        reset()
        failure?.let { throw it }
    }

    private suspend fun closeLegsOnly(legs: List<AttachLeg>) {
        for (leg in legs.asReversed()) {
            try {
                leg.close()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
            }
        }
    }

    private suspend fun closeLegacy(
        legs: List<AttachLeg>,
        transport: WorkspaceTransport,
        identities: List<SessionIdentity>,
        route: ViewerRoute,
    ) {
        closeLegsOnly(legs)
        for (identity in identities.asReversed()) {
            try {
                transport.exec(DenCommand.detachViewer(identity.name, route)).requireSuccess()
            } catch (_: Throwable) {
            }
        }
    }

    private suspend fun attachPickerLeg(
        transport: WorkspaceTransport,
        command: String,
        identity: SessionIdentity,
    ): AttachLeg {
        val leg = transport.attachSession(command, identity)
        try {
            withTimeout(pickerReadyTimeoutMs) {
                leg.awaitReady()
                awaitPickerSession(transport, identity.name)
            }
            return leg
        } catch (error: Throwable) {
            try {
                leg.close()
            } catch (closeError: Throwable) {
                suppress(error, closeError)
            }
            throw error
        }
    }

    private suspend fun awaitPickerSession(
        transport: WorkspaceTransport,
        name: String,
    ) {
        while (true) {
            val snapshot = readSnapshot(transport)
            if (snapshot.rows.any { it.name == name && !it.remote } && name in snapshot.zmxNames) {
                return
            }
            delay(50)
        }
    }

    private suspend fun readModeHistory(
        transport: WorkspaceTransport,
        identity: SessionIdentity,
    ): ByteArray {
        if (!transport.supportsModeHistory) {
            return byteArrayOf()
        }
        return try {
            coroutineScope {
                transport.exec(DenCommand.zmxHistory(identity.name)).requireSuccess().stdout.toByteArray()
            }
        } catch (error: TimeoutCancellationException) {
            if (!currentCoroutineContext().isActive) {
                throw error
            }
            byteArrayOf()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            byteArrayOf()
        }
    }

    private fun identifiedLeg(
        leg: AttachLeg,
        identity: SessionIdentity,
        history: ByteArray,
    ): AttachLeg {
        if (leg.identity == identity && history.isEmpty()) {
            return leg
        }
        return object : AttachLeg by leg {
            override val identity: SessionIdentity = identity
            override val modeHistory: ByteArray = history
        }
    }

    private suspend fun attachLeg(
        transport: WorkspaceTransport,
        command: String,
        identity: SessionIdentity,
    ): AttachLeg {
        val history = readModeHistory(transport, identity)
        val leg = transport.attach(command, identity)
        return identifiedLeg(leg, identity, history)
    }

    private suspend fun compensate(workspace: String, route: ViewerRoute, cause: Throwable) {
        closed = true
        for (leg in legs.asReversed()) {
            try {
                leg.close()
            } catch (error: Throwable) {
                suppress(cause, error)
            }
        }
        for (identity in attempted.asReversed()) {
            try {
                transport.exec(DenCommand.detachViewer(identity.name, route)).requireSuccess()
            } catch (error: Throwable) {
                suppress(cause, error)
            }
        }
        if (!WorkspacePicker.isPicker(workspace)) {
            try {
                transport.exec(DenCommand.focus(workspace)).requireSuccess()
            } catch (error: Throwable) {
                suppress(cause, error)
            }
        }
        try {
            transport.close()
        } catch (error: Throwable) {
            suppress(cause, error)
        }
        reset()
    }

    private suspend fun readCreatedWorkspace(
        workspace: String,
        members: List<String>,
    ): WorkspaceAttach {
        val deadline = System.nanoTime() + CREATE_WORKSPACE_TIMEOUT_MS * 1_000_000L
        var lastError: Exception? = null
        while (true) {
            try {
                val snapshot = readSnapshot()
                val fresh = AttachPlan.forWorkspace(snapshot.rows, snapshot.zmxNames, workspace)
                if (fresh.legs.map { it.name }.toSet() == members.toSet()) {
                    return fresh
                }
                lastError = IllegalStateException("workspace members changed during attach")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                lastError = error
            }
            if (System.nanoTime() >= deadline) {
                val failure = IllegalStateException("workspace did not appear after attach: $workspace")
                lastError.let { failure.addSuppressed(it) }
                throw failure
            }
            delay(50)
        }
    }

    private suspend fun readSnapshot(
        source: WorkspaceTransport = transport,
        requireAttachReady: Boolean = false,
    ): Snapshot {
        val ping = DenPingJson.parse(source.exec(DenCommand.ping()).requireSuccess().stdout)
        check(ping.supportsAttachExisting()) { "host lacks attach-existing capability" }
        if (requireAttachReady) {
            check(ping.supportsAttachReady()) { "host lacks attach-ready capability" }
        }
        val rows = DenListJson.parse(source.exec(DenCommand.list()).requireSuccess().stdout)
        val zmxNames = ZmxList.parseNames(source.exec(DenCommand.zmxList()).requireSuccess().stdout)
        return Snapshot(rows, zmxNames)
    }

    private fun stateLocked(): ControllerState {
        return ControllerState(
            plan = checkNotNull(currentPlan),
            selected = checkNotNull(currentSelection),
            route = checkNotNull(currentRoute),
            legs = legs.toList(),
        )
    }

    private fun reset() {
        currentPlan = null
        currentSelection = null
        currentRoute = null
        attempted = emptyList()
        legs = emptyList()
    }

    private fun record(first: Throwable?, next: Throwable): Throwable {
        if (first == null) return next
        suppress(first, next)
        return first
    }

    private fun suppress(first: Throwable, next: Throwable) {
        if (first !== next) first.addSuppressed(next)
    }

    private suspend fun <T> withLock(block: suspend () -> T): T {
        mutex.lock()
        try {
            return block()
        } finally {
            mutex.unlock()
        }
    }

    private data class Snapshot(
        val rows: List<SessionRow>,
        val zmxNames: Set<String>,
    )
}
