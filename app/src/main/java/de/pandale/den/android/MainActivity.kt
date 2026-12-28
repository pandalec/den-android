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
import de.pandale.den.android.ssh.SshKeyAgent
import de.pandale.den.android.ssh.SshKeyStore
import de.pandale.den.android.ssh.SharedPreferencesDenHostKeyStore
import de.pandale.den.android.ui.AndroidClipboardPort
import de.pandale.den.android.ui.ConnectFormResult
import de.pandale.den.android.ui.ConnectFormValidator
import de.pandale.den.android.ui.DenAppTheme
import de.pandale.den.android.ui.DenPage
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
        val metrics = resources.displayMetrics
        val density = metrics.density.takeIf { it > 0f } ?: 1f
        val widthDp = metrics.widthPixels / density
        val heightDp = metrics.heightPixels / density
        val factory = DenViewModelFactory(
            hostKeyStore = SharedPreferencesDenHostKeyStore(applicationContext),
            knownHostStore = SharedPreferencesKnownHostStore(applicationContext),
            themeStore = SharedPreferencesThemeStore(applicationContext),
            reconnectStore = reconnectStore,
            clipboardPort = AndroidClipboardPort(applicationContext),
            sshKeyAgent = SshKeyAgent(applicationContext),
            sshKeyStore = SshKeyStore(applicationContext),
            initialPage = DenPage.CONNECT,
            initialPtyWidthChars = (widthDp / 9f).toInt().coerceIn(40, 220),
            initialPtyHeightRows = ((heightDp * 0.45f) / 21f).toInt().coerceIn(12, 60),
        )
        ViewModelProvider(this, factory)[DenViewModel::class.java]
    }

    private val sshKeyLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result: ActivityResult ->
        val data = result.data
        val keyId = try {
            data?.setExtrasClassLoader(classLoader)
            data?.getStringExtra("key_id")
        } catch (error: RuntimeException) {
            viewModel.onSshKeyResultUnreadable(error.message ?: "unknown error")
            null
        }
        val description = try {
            data?.getStringExtra("key_description") ?: ""
        } catch (error: RuntimeException) {
            ""
        }
        viewModel.onSshKeyActivityResult(
            result.resultCode == Activity.RESULT_OK,
            keyId,
            description,
        )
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
            viewModel.sshKeyInteraction.collect { pendingIntent ->
                try {
                    sshKeyLauncher.launch(
                        androidx.activity.result.IntentSenderRequest.Builder(pendingIntent).build(),
                    )
                } catch (error: IntentSender.SendIntentException) {
                    viewModel.onSshKeyResultUnreadable(error.message ?: "unknown error")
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
