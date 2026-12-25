package de.pandale.den.android

import android.app.Activity
import android.content.Intent
import android.content.IntentSender
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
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
import kotlinx.coroutines.launch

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

    private val keyguardLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result: ActivityResult ->
        if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data
            val keyId = try {
                data?.setExtrasClassLoader(classLoader)
                data?.getStringExtra("key_id")
            } catch (error: RuntimeException) {
                viewModel.onKeyguardResultUnreadable(error.message ?: "unknown error")
                null
            }
            val description = try {
                data?.getStringExtra("key_description") ?: ""
            } catch (error: RuntimeException) {
                ""
            }
            if (keyId != null) {
                viewModel.onKeyguardKeySelected(keyId, description)
            }
        }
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
        lifecycleScope.launch {
            viewModel.keyguardInteraction.collect { pendingIntent ->
                try {
                    keyguardLauncher.launch(
                        androidx.activity.result.IntentSenderRequest.Builder(pendingIntent).build(),
                    )
                } catch (error: IntentSender.SendIntentException) {
                    // PendingIntent is no longer valid
                }
            }
        }
        lifecycleScope.launch {
            viewModel.linkEvents.collect { url ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
                } catch (error: android.content.ActivityNotFoundException) {
                    viewModel.onLinkOpenFailed(url)
                }
            }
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

    private fun connectToHost() {
        if (ConnectFormValidator.validate(viewModel.state.value.form.toInput()) is ConnectFormResult.Invalid) {
            viewModel.connect()
            return
        }
        reconnectLauncher.connect { viewModel.connect() }
    }
}
