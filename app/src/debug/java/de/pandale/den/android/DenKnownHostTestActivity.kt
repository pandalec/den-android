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
import de.pandale.den.android.core.DenCommand
import de.pandale.den.android.core.SessionIdentity
import de.pandale.den.android.ssh.InMemoryDenHostKeyStore
import de.pandale.den.android.ui.DenAppTheme
import de.pandale.den.android.ui.DenScreen
import de.pandale.den.android.ui.DenViewModel
import de.pandale.den.android.ui.SharedPreferencesKnownHostStore

class DenKnownHostTestActivity : ComponentActivity() {
    val knownHostStore: SharedPreferencesKnownHostStore by lazy {
        SharedPreferencesKnownHostStore(applicationContext)
    }

    val viewModel: DenViewModel by lazy {
        val factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return modelClass.cast(
                    DenViewModel(
                        hostKeyStore = InMemoryDenHostKeyStore(),
                        knownHostStore = knownHostStore,
                        transportFactory = { KnownHostListingTransport() },
                    ),
                )!!
            }
        }
        ViewModelProvider(this, factory)[DenViewModel::class.java]
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            DenAppTheme(viewModel) {
                DenScreen(viewModel)
            }
        }
    }
}

private class KnownHostListingTransport : RouteBridgeTransport {
    override suspend fun exec(command: String): CommandResult {
        val stdout = when (command) {
            DenCommand.ping() -> PING
            DenCommand.list() -> ROWS
            DenCommand.zmxList() -> ZMX
            else -> ""
        }
        return CommandResult(command, 0, stdout, "")
    }

    override suspend fun attach(command: String, identity: SessionIdentity): AttachLeg {
        throw IllegalStateException("unexpected attach")
    }

    override suspend fun openRouteBridge(command: String): RouteBridge {
        throw IllegalStateException("unexpected route")
    }

    override suspend fun close() = Unit
}

private const val PING =
    """{"protocol_version":2,"protocol_min":2,"version":"0.10.9","backend":"niri","compositor":true,"capabilities":48}"""
private const val ROWS =
    """[{"name":"ws-one","kind":"workspace","display":"one","workspace":null,"created":40,"pid":1000}]"""
private const val ZMX = "ws-one\n"
