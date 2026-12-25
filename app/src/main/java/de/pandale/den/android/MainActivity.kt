package de.pandale.den.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModelProvider
import de.pandale.den.android.ssh.KeyguardAgent
import de.pandale.den.android.ssh.KeyguardKeyStore
import de.pandale.den.android.ssh.SharedPreferencesDenHostKeyStore
import de.pandale.den.android.ui.AndroidClipboardPort
import de.pandale.den.android.ui.ConnectFormResult
import de.pandale.den.android.ui.ConnectFormValidator
import de.pandale.den.android.ui.DenAppTheme
import de.pandale.den.android.ui.DenScreen
import de.pandale.den.android.ui.DenViewModel
import de.pandale.den.android.ui.DenViewModelFactory
import de.pandale.den.android.ui.SharedPreferencesKnownHostStore
import de.pandale.den.android.ui.SharedPreferencesReconnectStore
import de.pandale.den.android.ui.SharedPreferencesThemeStore

class MainActivity : ComponentActivity() {
    private val reconnectStore by lazy { SharedPreferencesReconnectStore(applicationContext) }

    private val viewModel: DenViewModel by lazy {
        val factory = DenViewModelFactory(
            hostKeyStore = SharedPreferencesDenHostKeyStore(applicationContext),
            knownHostStore = SharedPreferencesKnownHostStore(applicationContext),
            themeStore = SharedPreferencesThemeStore(applicationContext),
            reconnectStore = reconnectStore,
            clipboardPort = AndroidClipboardPort(applicationContext),
            keyguardAgent = KeyguardAgent(applicationContext),
            keyguardKeyStore = KeyguardKeyStore(applicationContext),
        )
        ViewModelProvider(this, factory)[DenViewModel::class.java]
    }

    private lateinit var reconnectLauncher: ReconnectLaunchController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        reconnectLauncher = ReconnectLaunchController(
            activity = this,
            store = reconnectStore,
            onRestore = { request -> viewModel.restoreReconnect(request) },
            onDenied = { viewModel.onLocalNetworkPermissionDenied() },
            onInvalid = { viewModel.onReconnectLoadFailure() },
        )
        setContent {
            DenAppTheme(viewModel) {
                DenScreen(viewModel, onConnect = ::connectToHost)
            }
        }
        reconnectLauncher.onCreate()
    }

    override fun onPause() {
        viewModel.onHostPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        viewModel.onHostResume()
    }

    private fun connectToHost() {
        if (ConnectFormValidator.validate(viewModel.state.value.form.toInput()) is ConnectFormResult.Invalid) {
            viewModel.connect()
            return
        }
        reconnectLauncher.connect { viewModel.connect() }
    }
}
