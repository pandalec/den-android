package de.pandale.den.android.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import de.pandale.den.android.ssh.DenHostKeyStore
import de.pandale.den.android.ssh.SshKeyAgent
import de.pandale.den.android.ssh.SshKeyStore

class DenViewModelFactory(
    private val hostKeyStore: DenHostKeyStore,
    private val knownHostStore: KnownHostStore,
    private val themeStore: ThemeStore = InMemoryThemeStore(),
    private val reconnectStore: ReconnectStore = InMemoryReconnectStore(),
    private val clipboardPort: ClipboardPort = ClipboardPort.NO_OP,
    private val sshKeyAgent: SshKeyAgent? = null,
    private val sshKeyStore: SshKeyStore? = null,
    private val initialPage: DenPage = DenPage.CONNECT,
    private val initialPtyWidthChars: Int = 0,
    private val initialPtyHeightRows: Int = 0,
) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        return modelClass.cast(
            DenViewModel(
                hostKeyStore = hostKeyStore,
                knownHostStore = knownHostStore,
                themeStore = themeStore,
                reconnectStore = reconnectStore,
                clipboardPort = clipboardPort,
                sshKeyAgent = sshKeyAgent,
                sshKeyStore = sshKeyStore,
                initialPage = initialPage,
                initialPtyWidthChars = initialPtyWidthChars,
                initialPtyHeightRows = initialPtyHeightRows,
            ),
        )!!
    }
}
