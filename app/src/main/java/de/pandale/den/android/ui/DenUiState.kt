package de.pandale.den.android.ui

enum class DenPage {
    CONNECT,
    WORKSPACES,
    ATTACHED,
}

data class WorkspaceRowState(
    val name: String,
    val tabTitles: List<String>,
)

data class TabRowState(
    val session: String,
    val title: String,
)

data class DenUiState(
    val page: DenPage = DenPage.CONNECT,
    val busy: Boolean = false,
    val form: ConnectFormState = ConnectFormState(),
    val connectError: String? = null,
    val workspaces: List<WorkspaceRowState> = emptyList(),
    val listError: String? = null,
    val workspace: String? = null,
    val attachedCount: Int = 0,
    val tabs: List<TabRowState> = emptyList(),
    val selectedTab: String? = null,
    val statusText: String? = null,
    val notifyText: String? = null,
    val errorText: String? = null,
    val clipboardMime: String? = null,
    val closeRequestedWorkspace: String? = null,
    val outputText: String = "",
    val inputLine: String = "",
)
