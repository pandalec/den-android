package de.pandale.den.android.ui

import de.pandale.den.android.ssh.SshKeyProvider
import org.connectbot.terminal.TerminalDimensions

enum class DenPage {
    HOME,
    CONNECT,
    ATTACHED,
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
    val connectedHost: String? = null,
    val attachedCount: Int = 0,
    val tabs: List<TabRowState> = emptyList(),
    val selectedTab: String? = null,
    val terminalDims: Map<String, TerminalDimensions> = emptyMap(),
    val terminalRefreshGeneration: Long = 0L,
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

internal fun workspaceDisplayName(name: String): String {
    val prefix = name.take(8)
    if (name.length > 9 && name[8] == '-' && prefix.all {
        it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F'
    }) {
        return name.substring(9)
    }
    return name
}
