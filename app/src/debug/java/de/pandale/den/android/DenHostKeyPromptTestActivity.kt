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
import de.pandale.den.android.ssh.InMemoryDenHostKeyStore
import de.pandale.den.android.ssh.OpenSshPublicKey
import de.pandale.den.android.ssh.SshHostKeyUnknownException
import de.pandale.den.android.ui.DenAppTheme
import de.pandale.den.android.ui.DenScreen
import de.pandale.den.android.ui.DenViewModel

class DenHostKeyPromptTestActivity : ComponentActivity() {
    val presentedKey = OpenSshPublicKey.parse(KEY_LINE)
    val hostKeyStore = InMemoryDenHostKeyStore()

    @Volatile
    var attempts: Int = 0
        private set

    val viewModel: DenViewModel by lazy {
        val factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return modelClass.cast(
                    DenViewModel(
                        hostKeyStore = hostKeyStore,
                        transportFactory = {
                            attempts += 1
                            if (attempts == 1) {
                                throw SshHostKeyUnknownException(presentedKey)
                            }
                            PromptFailingTransport
                        },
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

private object PromptFailingTransport : RouteBridgeTransport {
    override suspend fun exec(command: String): CommandResult {
        throw IllegalStateException("stop")
    }

    override suspend fun attach(command: String, identity: SessionIdentity): AttachLeg {
        throw IllegalStateException("stop")
    }

    override suspend fun openRouteBridge(command: String): RouteBridge {
        throw IllegalStateException("stop")
    }

    override suspend fun close() = Unit
}

private const val KEY_LINE =
    "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIMuE/9Eu5hFyPfJKfZmcV2TdbgDvDcKrw9HkVEFRwZ8h"
