package de.pandale.den.android.core

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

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

interface AttachLeg {
    val identity: SessionIdentity
    suspend fun close()
}

interface WorkspaceTransport {
    suspend fun exec(command: String): CommandResult
    suspend fun attach(command: String, identity: SessionIdentity): AttachLeg
    suspend fun close()
}

data class ControllerState(
    val plan: WorkspaceAttach,
    val selected: RenderTab,
    val route: ViewerRoute,
    val attachedCount: Int,
)

class WorkspaceController(
    private val transport: WorkspaceTransport,
) {
    private val mutex = Mutex()
    private var currentPlan: WorkspaceAttach? = null
    private var currentSelection: RenderTab? = null
    private var currentRoute: ViewerRoute? = null
    private var attempted: List<SessionIdentity> = emptyList()
    private var legs: List<AttachLeg> = emptyList()

    suspend fun listWorkspaces(): List<WorkspaceAttach> = withLock {
        val snapshot = readSnapshot()
        AttachPlan.all(snapshot.rows, snapshot.zmxNames)
    }

    suspend fun takeover(workspace: String, route: ViewerRoute): ControllerState = withLock {
        check(currentPlan == null && currentRoute == null && attempted.isEmpty() && legs.isEmpty()) {
            "workspace already attached"
        }
        val snapshot = readSnapshot()
        val fresh = AttachPlan.forWorkspace(snapshot.rows, snapshot.zmxNames, workspace)
        currentRoute = route
        try {
            transport.exec(DenCommand.claim(workspace)).requireSuccess()
            for (identity in fresh.legs) {
                attempted += identity
                val leg = transport.attach(DenCommand.attachExisting(identity, route), identity)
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

    suspend fun select(session: String): RenderTab = withLock {
        val plan = currentPlan ?: throw IllegalStateException("no workspace attached")
        val next = plan.selected(session)
        currentSelection = next
        next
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
                attachedCount = legs.size,
            )
        }
    }

    suspend fun detach() {
        withContext(NonCancellable) {
            withLock { detachLocked() }
        }
    }

    private suspend fun detachLocked() {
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
        try {
            transport.close()
        } catch (error: Throwable) {
            failure = record(failure, error)
        }
        reset()
        failure?.let { throw it }
    }

    private suspend fun compensate(workspace: String, route: ViewerRoute, cause: Throwable) {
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

    private suspend fun readSnapshot(): Snapshot {
        val ping = DenPingJson.parse(transport.exec(DenCommand.ping()).requireSuccess().stdout)
        check(ping.supportsAttachExisting()) { "host lacks attach-existing capability" }
        val rows = DenListJson.parse(transport.exec(DenCommand.list()).requireSuccess().stdout)
        val zmxNames = ZmxList.parseNames(transport.exec(DenCommand.zmxList()).requireSuccess().stdout)
        return Snapshot(rows, zmxNames)
    }

    private fun stateLocked(): ControllerState {
        return ControllerState(
            plan = checkNotNull(currentPlan),
            selected = checkNotNull(currentSelection),
            route = checkNotNull(currentRoute),
            attachedCount = legs.size,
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
