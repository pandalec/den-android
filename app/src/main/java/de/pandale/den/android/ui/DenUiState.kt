package de.pandale.den.android.ui

import de.pandale.den.android.ssh.SshKeyProvider

enum class DenPage {
    CONNECT,
    WORKSPACES,
    ATTACHED,
    TAB_OVERVIEW,
    SETTINGS,
    INFO,
}

data class WorkspaceRowState(
    val name: String,
    val tabTitles: List<String>,
)

data class TabRowState(
    val session: String,
    val title: String,
)

data class HostKeyPromptState(
    val host: String,
    val port: Int,
    val keyType: String,
    val fingerprint: String,
)

data class DenUiState(
    val page: DenPage = DenPage.CONNECT,
    val busy: Boolean = false,
    val reloading: Boolean = false,
    val form: ConnectFormState = ConnectFormState(),
    val connectError: String? = null,
    val hostKeyPrompt: HostKeyPromptState? = null,
    val knownHosts: List<KnownHost> = emptyList(),
    val theme: DenTheme = DenTheme.SYSTEM,
    val terminalTheme: TerminalTheme = TerminalTheme.DEFAULT,
    val terminalThemeMode: TerminalThemeMode = TerminalThemeMode.CUSTOM,
    val systemInDarkTheme: Boolean = true,
    val fontSizeSp: Int = DEFAULT_FONT_SIZE_SP,
    val terminalFont: TerminalFont = TerminalFont.SYSTEM,
    val extraKeys: ExtraKeysConfig = ExtraKeysConfig(),
    val settingsError: String? = null,
    val workspaces: List<WorkspaceRowState> = emptyList(),
    val listError: String? = null,
    val workspace: String? = null,
    val attachedCount: Int = 0,
    val tabs: List<TabRowState> = emptyList(),
    val selectedTab: String? = null,
    val tabPreviews: Map<String, String> = emptyMap(),
    val statusText: String? = null,
    val notifyText: String? = null,
    val errorText: String? = null,
    val clipboardMime: String? = null,
    val sshKeyProviders: List<SshKeyProvider> = emptyList(),
    val tools: List<String> = emptyList(),
    val toolsLoaded: Boolean = false,
    val toolError: String? = null,
    val closeRequestedWorkspace: String? = null,
    val outputText: String = "",
    val mouseWheel: Boolean = false,
) {
    val resolvedTerminalTheme: TerminalTheme
        get() = terminalTheme.resolve(terminalThemeMode, systemInDarkTheme)
}
