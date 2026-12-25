package de.pandale.den.android.core

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val LEGACY_CLEANUP_TIMEOUT_MS = 5_000L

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
    suspend fun close()
}

interface WorkspaceTransport {
    val supportsModeHistory: Boolean
        get() = false
    suspend fun exec(command: String): CommandResult
    suspend fun attach(command: String, identity: SessionIdentity): AttachLeg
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
) {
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
                withTimeoutOrNull(LEGACY_CLEANUP_TIMEOUT_MS) {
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
            currentSelection = fresh.selected(previousSelection)
            stateLocked()
        } catch (error: Throwable) {
            withContext(NonCancellable) { compensate(workspace, route, error) }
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
        val fresh = AttachPlan.forWorkspace(snapshot.rows, snapshot.zmxNames, workspace)
        val freshIdentities = fresh.legs.associateBy { it.name }
        for (identity in previous.legs) {
            require(freshIdentities[identity.name] == identity) { "workspace identity changed" }
        }
        require(freshIdentities.containsKey(session)) { "unknown workspace leg" }
        val previousNames = previous.legs.mapTo(HashSet()) { it.name }
        val missing = fresh.legs.filter { it.name !in previousNames }
        val addedLegs = mutableListOf<AttachLeg>()
        val attemptedNew = mutableListOf<SessionIdentity>()
        try {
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

    private suspend fun closeLegacy(
        legs: List<AttachLeg>,
        transport: WorkspaceTransport,
        identities: List<SessionIdentity>,
        route: ViewerRoute,
    ) {
        for (leg in legs.asReversed()) {
            try {
                leg.close()
            } catch (_: Throwable) {
            }
        }
        for (identity in identities.asReversed()) {
            try {
                transport.exec(DenCommand.detachViewer(identity.name, route)).requireSuccess()
            } catch (_: Throwable) {
            }
        }
    }

    private suspend fun attachLeg(
        transport: WorkspaceTransport,
        command: String,
        identity: SessionIdentity,
    ): AttachLeg {
        if (!transport.supportsModeHistory) {
            return transport.attach(command, identity)
        }
        val history = try {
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
        val leg = transport.attach(command, identity)
        if (history.isEmpty()) {
            return leg
        }
        return object : AttachLeg by leg {
            override val modeHistory: ByteArray = history
        }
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
        try {
            transport.exec(DenCommand.focus(workspace)).requireSuccess()
        } catch (error: Throwable) {
            suppress(cause, error)
        }
        try {
            transport.close()
        } catch (error: Throwable) {
            suppress(cause, error)
        }
        reset()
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
