package de.pandale.den.android.core

data class WorkspaceAttach(
    val workspace: String,
    val root: SessionIdentity?,
    val tabs: List<TabSession>,
) {
    val legs: List<SessionIdentity>
        get() = listOfNotNull(root) + tabs.map { it.identity }
}

object AttachPlan {
    fun all(rows: List<SessionRow>, zmxNames: Set<String>): List<WorkspaceAttach> {
        return SessionCatalog.workspaceNames(rows, zmxNames).map { workspace ->
            forWorkspace(rows, zmxNames, workspace)
        }
    }

    fun forWorkspace(
        rows: List<SessionRow>,
        zmxNames: Set<String>,
        workspace: String,
    ): WorkspaceAttach {
        SessionName.requireValid(workspace)
        val rootRow = SessionCatalog.realRoot(rows, zmxNames, workspace)
        val root = rootRow?.let { SessionIdentity(it.name, it.created, it.pid) }
        val tabs = SessionCatalog.realTabs(rows, zmxNames).filter { it.workspace == workspace }
        require(root != null || tabs.isNotEmpty()) { "workspace has no real sessions" }
        return WorkspaceAttach(workspace, root, tabs)
    }

    fun validateReconnect(
        previous: WorkspaceAttach,
        rows: List<SessionRow>,
        zmxNames: Set<String>,
    ): WorkspaceAttach {
        val fresh = forWorkspace(rows, zmxNames, previous.workspace)
        require(previous.legs == fresh.legs) { "workspace identity changed" }
        return fresh
    }
}
