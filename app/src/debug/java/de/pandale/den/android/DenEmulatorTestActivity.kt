package de.pandale.den.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import de.pandale.den.android.client.RouteBridge
import de.pandale.den.android.client.RouteBridgeTransport
import de.pandale.den.android.core.AttachLeg
import de.pandale.den.android.core.CommandResult
import de.pandale.den.android.core.SessionIdentity
import de.pandale.den.android.core.ShellQuote
import de.pandale.den.android.core.StdinWorkspaceTransport
import de.pandale.den.android.ssh.CbsshWorkspaceTransport
import de.pandale.den.android.ssh.SharedPreferencesDenHostKeyStore
import de.pandale.den.android.ui.AndroidClipboardPort
import de.pandale.den.android.ui.DenAppTheme
import de.pandale.den.android.ui.DenScreen
import de.pandale.den.android.ui.DenViewModel
import de.pandale.den.android.ui.SharedPreferencesReconnectStore
import de.pandale.den.android.ui.SharedPreferencesThemeStore
import java.io.File
import java.util.Properties

open class DenEmulatorTestActivity : ComponentActivity() {
    private val commandPrefix: String by lazy { readCommandPrefix() }

    val viewModel: DenViewModel by lazy {
        val factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return modelClass.cast(
                    DenViewModel(
                        hostKeyStore = SharedPreferencesDenHostKeyStore(applicationContext),
                        themeStore = SharedPreferencesThemeStore(applicationContext),
                        reconnectStore = SharedPreferencesReconnectStore(applicationContext),
                        clipboardPort = AndroidClipboardPort(applicationContext),
                    ) { config ->
                        PrefixedRouteBridgeTransport(
                            CbsshWorkspaceTransport.connect(config),
                            commandPrefix,
                        )
                    },
                )!!
            }
        }
        ViewModelProvider(this, factory)[DenViewModel::class.java]
    }

    private lateinit var reconnectLauncher: ReconnectLaunchController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        reconnectLauncher = ReconnectLaunchController(
            activity = this,
            store = SharedPreferencesReconnectStore(applicationContext),
            onRestore = { request -> viewModel.restoreReconnect(request) },
            onDenied = { viewModel.onLocalNetworkPermissionDenied() },
            onInvalid = { viewModel.onReconnectLoadFailure() },
        )
        setContent {
            DenAppTheme(viewModel) {
                DenScreen(viewModel)
            }
        }
        if (restoreOnCreate()) {
            reconnectLauncher.onCreate()
        }
    }

    override fun onPause() {
        viewModel.onHostPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        viewModel.onHostResume()
    }

    protected open fun restoreOnCreate(): Boolean =
        intent.getBooleanExtra(EXTRA_RESTORE_ON_CREATE, false)

    private fun readCommandPrefix(): String {
        val properties = Properties()
        File(filesDir, "den-e2e.properties").inputStream().use { input ->
            properties.load(input)
        }
        fun required(key: String): String {
            val value = properties.getProperty(key)?.trim()
            if (value.isNullOrEmpty()) {
                throw IllegalStateException("missing emulator test config key: $key")
            }
            return value
        }
        val runtimeDir = required("runtimeDir")
        val binDir = required("binDir")
        return ShellQuote.command(
            listOf(
                "env",
                "PATH=$binDir:/usr/local/bin:/usr/bin:/bin",
                "XDG_RUNTIME_DIR=$runtimeDir",
                "ZMX_DIR=$runtimeDir/zmx",
                "XDG_CONFIG_HOME=$runtimeDir/config",
                "XDG_STATE_HOME=$runtimeDir/state",
                "XDG_CACHE_HOME=$runtimeDir/cache",
            ),
        ) + " "
    }

    companion object {
        const val EXTRA_RESTORE_ON_CREATE = "restore_on_create"
    }
}

private class PrefixedRouteBridgeTransport(
    private val delegate: RouteBridgeTransport,
    private val prefix: String,
) : RouteBridgeTransport, StdinWorkspaceTransport {
    override val supportsModeHistory: Boolean
        get() = delegate.supportsModeHistory
    override suspend fun exec(command: String): CommandResult {
        return delegate.exec(prefix + command)
    }

    override suspend fun exec(command: String, stdin: ByteArray): CommandResult {
        val source = delegate as? StdinWorkspaceTransport
            ?: throw IllegalStateException("SSH transport does not support clipboard input")
        return source.exec(prefix + command, stdin)
    }

    override suspend fun attach(command: String, identity: SessionIdentity): AttachLeg {
        return delegate.attach(prefix + command, identity)
    }

    override suspend fun attachSession(command: String, identity: SessionIdentity): AttachLeg {
        return delegate.attachSession(prefix + command, identity)
    }

    override suspend fun openRouteBridge(command: String): RouteBridge {
        return delegate.openRouteBridge(prefix + command)
    }

    override suspend fun close() {
        delegate.close()
    }
}
