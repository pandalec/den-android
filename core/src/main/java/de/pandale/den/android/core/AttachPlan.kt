package de.pandale.den.android.core

data class RenderTab(
    val identity: SessionIdentity,
    val title: String,
)

data class WorkspaceAttach(
    val workspace: String,
    val root: SessionIdentity?,
    val tabs: List<TabSession>,
) {
    val legs: List<SessionIdentity>
        get() = listOfNotNull(root) + tabs.map { it.identity }

    val renderTabs: List<RenderTab>
        get() = listOfNotNull(root?.let { RenderTab(it, workspace) }) +
            tabs.map { RenderTab(it.identity, it.title) }

    fun selected(session: String? = null): RenderTab {
        if (session != null) {
            SessionName.requireValid(session)
            return renderTabs.singleOrNull { it.identity.name == session }
                ?: throw IllegalArgumentException("unknown workspace leg")
        }
        return tabs.firstOrNull()?.let { RenderTab(it.identity, it.title) }
            ?: RenderTab(checkNotNull(root) { "workspace has no real sessions" }, workspace)
    }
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
