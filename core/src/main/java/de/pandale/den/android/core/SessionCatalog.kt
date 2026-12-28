package de.pandale.den.android.core

data class SessionRow(
    val name: String,
    val kind: String,
    val displayName: String,
    val workspace: String?,
    val created: Long,
    val pid: Long,
    val host: String? = null,
    val cwd: String? = null,
    val remote: Boolean = false,
)

data class SessionIdentity(
    val name: String,
    val created: Long,
    val pid: Long,
)

data class TabSession(
    val identity: SessionIdentity,
    val workspace: String,
    val displayName: String,
) {
    val title: String
        get() = displayName.ifBlank { identity.name.substringAfter(':', identity.name) }
}

object SessionCatalog {
    fun realTabs(rows: List<SessionRow>, zmxNames: Set<String>): List<TabSession> {
        val candidates = candidateRows(rows, zmxNames) {
            it.kind == "tab" && !it.workspace.isNullOrBlank()
        }
        return candidates.map { row ->
            TabSession(
                identity = SessionIdentity(row.name, row.created, row.pid),
                workspace = checkNotNull(row.workspace),
                displayName = row.displayName,
            )
        }.sortedWith(
            compareBy<TabSession> { it.workspace }
                .thenBy { it.title }
                .thenBy { it.identity.name },
        )
    }

    fun realRoot(rows: List<SessionRow>, zmxNames: Set<String>, workspace: String): SessionRow? {
        return candidateRows(rows, zmxNames) {
            it.kind == "workspace" && it.name == workspace
        }.singleOrNull()
    }

    fun byWorkspace(tabs: List<TabSession>): Map<String, List<TabSession>> {
        return tabs.groupBy { it.workspace }.toSortedMap()
    }

    fun workspaceNames(rows: List<SessionRow>, zmxNames: Set<String>): List<String> {
        val roots = candidateRows(rows, zmxNames) { it.kind == "workspace" }.map { it.name }
        return (roots + realTabs(rows, zmxNames).map { it.workspace }).distinct().sorted()
    }

    private fun candidateRows(
        rows: List<SessionRow>,
        zmxNames: Set<String>,
        predicate: (SessionRow) -> Boolean,
    ): List<SessionRow> {
        val candidates = rows.filter {
            !it.remote &&
                it.name in zmxNames &&
                it.created > 0 &&
                it.pid > 0 &&
                predicate(it)
        }
        return candidates.groupBy { it.name }.values.map { matches ->
            val distinct = matches.distinct()
            if (distinct.size != 1) {
                throw IllegalArgumentException("ambiguous session ${matches.first().name}")
            }
            distinct.single()
        }
    }
}
