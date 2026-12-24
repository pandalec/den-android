package de.pandale.den.android

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import de.pandale.den.android.ssh.SharedPreferencesDenHostKeyStore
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
    private var waitingForLocalNetworkPermission = false

    private val reconnectStore by lazy { SharedPreferencesReconnectStore(applicationContext) }

    private val viewModel: DenViewModel by lazy {
        val factory = DenViewModelFactory(
            hostKeyStore = SharedPreferencesDenHostKeyStore(applicationContext),
            knownHostStore = SharedPreferencesKnownHostStore(applicationContext),
            themeStore = SharedPreferencesThemeStore(applicationContext),
            reconnectStore = reconnectStore,
        )
        ViewModelProvider(this, factory)[DenViewModel::class.java]
    }

    private val localNetworkPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            waitingForLocalNetworkPermission = false
            if (granted) {
                viewModel.connect()
            } else {
                viewModel.onLocalNetworkPermissionDenied()
            }
        }

    private val reconnectPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            waitingForLocalNetworkPermission = false
            if (granted) {
                viewModel.restoreReconnect()
            } else {
                viewModel.onLocalNetworkPermissionDenied()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            DenAppTheme(viewModel) {
                DenScreen(viewModel, onConnect = ::connectToHost)
            }
        }
        if (reconnectStore.load() != null) {
            restoreReconnect()
        }
    }

    private fun restoreReconnect() {
        if (waitingForLocalNetworkPermission) {
            return
        }
        if (Build.VERSION.SDK_INT >= 37 &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_LOCAL_NETWORK,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            waitingForLocalNetworkPermission = true
            reconnectPermissionLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        } else {
            viewModel.restoreReconnect()
        }
    }

    private fun connectToHost() {
        if (waitingForLocalNetworkPermission) {
            return
        }
        if (ConnectFormValidator.validate(viewModel.state.value.form.toInput()) is ConnectFormResult.Invalid) {
            viewModel.connect()
            return
        }
        // Android 17 (API 37) blocks raw LAN sockets until this runtime grant exists.
        if (Build.VERSION.SDK_INT >= 37 &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_LOCAL_NETWORK,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            waitingForLocalNetworkPermission = true
            localNetworkPermissionLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        } else {
            viewModel.connect()
        }
    }
}
