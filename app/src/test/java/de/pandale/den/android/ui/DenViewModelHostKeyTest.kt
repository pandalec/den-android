package de.pandale.den.android.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import de.pandale.den.android.client.RouteBridge
import de.pandale.den.android.client.RouteBridgeTransport
import de.pandale.den.android.core.AttachLeg
import de.pandale.den.android.core.CommandResult
import de.pandale.den.android.core.SessionIdentity
import de.pandale.den.android.ssh.DenHostKeyStore
import de.pandale.den.android.ssh.DenSshConfig
import de.pandale.den.android.ssh.InMemoryDenHostKeyStore
import de.pandale.den.android.ssh.KeyguardKeyEntry
import de.pandale.den.android.ssh.OpenSshPublicKey
import de.pandale.den.android.ssh.SshHostKeyUnknownException
import de.pandale.den.android.ssh.SshTransportException
import java.util.Collections
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private const val HOST = "10.10.10.12"
private const val PORT = 22
private const val KEY_LINE =
    "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIMuE/9Eu5hFyPfJKfZmcV2TdbgDvDcKrw9HkVEFRwZ8h"
private const val FINGERPRINT = "SHA256:QAV4uirSCZyNKQdNdEDooLfbsf1QtIMRJRXI1GzOef8"

class DenViewModelHostKeyTest {
    @Test
    fun acknowledgmentPersistsKeyAndNextConnectionUsesIt() = runBlocking {
        val presented = OpenSshPublicKey.parse(KEY_LINE)
        val hostKeys = InMemoryDenHostKeyStore()
        val configs = Collections.synchronizedList(mutableListOf<DenSshConfig>())
        val firstStore = ViewModelStore()
        val first = viewModel(firstStore, hostKeys) { config ->
            configs.add(config)
            if (configs.size == 1) {
                throw SshHostKeyUnknownException(presented)
            }
            FailingTransport
        }
        try {
            fillForm(first)
            first.connect()
            awaitUntil { first.state.value.hostKeyPrompt != null && !first.state.value.busy }

            val prompt = first.state.value.hostKeyPrompt
            assertEquals(HOST, prompt?.host)
            assertEquals(PORT, prompt?.port)
            assertEquals("ssh-ed25519", prompt?.keyType)
            assertEquals(FINGERPRINT, prompt?.fingerprint)
            assertNull(configs.single().hostKey)

            first.acknowledgeHostKey()
            awaitUntil { first.state.value.connectError == "stop" && !first.state.value.busy }

            assertEquals(2, configs.size)
            assertEquals(presented, configs[1].hostKey)
            assertEquals(presented, hostKeys.load(HOST, PORT))
            assertNull(hostKeys.load(HOST, PORT + 1))
            assertNull(first.state.value.hostKeyPrompt)
        } finally {
            firstStore.clear()
        }

        val secondConfigs = Collections.synchronizedList(mutableListOf<DenSshConfig>())
        val secondStore = ViewModelStore()
        val second = viewModel(secondStore, hostKeys) { config ->
            secondConfigs.add(config)
            throw IllegalStateException("stop")
        }
        try {
            fillForm(second)
            second.connect()
            awaitUntil { second.state.value.connectError == "stop" && !second.state.value.busy }

            assertEquals(1, secondConfigs.size)
            assertEquals(presented, secondConfigs.single().hostKey)
            assertNull(second.state.value.hostKeyPrompt)
        } finally {
            secondStore.clear()
        }
    }

    @Test
    fun cancelPromptDoesNotSaveKeyOrRetry() = runBlocking {
        val presented = OpenSshPublicKey.parse(KEY_LINE)
        val hostKeys = InMemoryDenHostKeyStore()
        val configs = Collections.synchronizedList(mutableListOf<DenSshConfig>())
        val store = ViewModelStore()
        val target = viewModel(store, hostKeys) { config ->
            configs.add(config)
            throw SshHostKeyUnknownException(presented)
        }
        try {
            fillForm(target)
            target.connect()
            awaitUntil { target.state.value.hostKeyPrompt != null && !target.state.value.busy }

            target.cancelHostKeyAcknowledgment()

            assertNull(target.state.value.hostKeyPrompt)
            assertNull(hostKeys.load(HOST, PORT))
            assertEquals(1, configs.size)
        } finally {
            store.clear()
        }
    }

    @Test
    fun cancelManualPromptKeepsPreviousReconnect() = runBlocking {
        val presented = OpenSshPublicKey.parse(KEY_LINE)
        val hostKeys = InMemoryDenHostKeyStore()
        val reconnectStore = InMemoryReconnectStore()
        val previous = ReconnectRequest(
            "ws-one",
            "ws-one:editor",
            DenSshConfig(
                host = HOST,
                username = "panda",
                hostKey = null,
                password = "previous",
            ),
        )
        reconnectStore.save(previous)
        val store = ViewModelStore()
        val target = viewModel(store, hostKeys, reconnectStore) {
            throw SshHostKeyUnknownException(presented)
        }
        try {
            fillForm(target)
            target.connect()
            awaitUntil { target.state.value.hostKeyPrompt != null && !target.state.value.busy }

            target.cancelHostKeyAcknowledgment()

            assertNull(target.state.value.hostKeyPrompt)
            assertEquals(previous, reconnectStore.load())
        } finally {
            store.clear()
        }
    }

    @Test
    fun cancelRestorePromptClearsSavedRequest() = runBlocking {
        val presented = OpenSshPublicKey.parse(KEY_LINE)
        val hostKeys = InMemoryDenHostKeyStore()
        val reconnectStore = InMemoryReconnectStore()
        reconnectStore.save(
            ReconnectRequest(
                "ws-one",
                "ws-one:editor",
                DenSshConfig(
                    host = HOST,
                    username = "panda",
                    hostKey = null,
                    password = "previous",
                ),
            ),
        )
        val store = ViewModelStore()
        val target = viewModel(store, hostKeys, reconnectStore) {
            throw SshHostKeyUnknownException(presented)
        }
        try {
            target.restoreReconnect()
            awaitUntil { target.state.value.hostKeyPrompt != null && !target.state.value.busy }

            target.cancelHostKeyAcknowledgment()

            assertNull(target.state.value.hostKeyPrompt)
            assertNull(reconnectStore.load())
        } finally {
            store.clear()
        }
    }

    @Test
    fun failedAcknowledgmentDoesNotPersistKey() = runBlocking {
        val presented = OpenSshPublicKey.parse(KEY_LINE)
        val hostKeys = InMemoryDenHostKeyStore()
        val configs = Collections.synchronizedList(mutableListOf<DenSshConfig>())
        val store = ViewModelStore()
        val target = viewModel(store, hostKeys) { config ->
            configs.add(config)
            if (configs.size == 1) {
                throw SshHostKeyUnknownException(presented)
            }
            throw SshTransportException("SSH password authentication rejected")
        }
        try {
            fillForm(target)
            target.connect()
            awaitUntil { target.state.value.hostKeyPrompt != null && !target.state.value.busy }

            target.acknowledgeHostKey()
            awaitUntil {
                target.state.value.connectError == "SSH password authentication rejected" &&
                    !target.state.value.busy
            }

            assertNull(hostKeys.load(HOST, PORT))
            assertNull(target.state.value.hostKeyPrompt)
            assertEquals(2, configs.size)
        } finally {
            store.clear()
        }
    }

    @Test
    fun manualPinReplacesRememberedKeyAfterTransportConnects() = runBlocking {
        val original = OpenSshPublicKey.parse(KEY_LINE)
        val replacementLine = "ssh-ed25519 AQID"
        val replacement = OpenSshPublicKey.parse(replacementLine)
        val hostKeys = InMemoryDenHostKeyStore()
        hostKeys.save(HOST, PORT, original)
        val mismatchStore = ViewModelStore()
        val mismatch = viewModel(mismatchStore, hostKeys) {
            throw SshTransportException("SSH host key rejected")
        }
        try {
            fillForm(mismatch)
            mismatch.connect()
            awaitUntil {
                mismatch.state.value.connectError == "SSH host key rejected" &&
                    !mismatch.state.value.busy
            }

            assertNull(mismatch.state.value.hostKeyPrompt)
            assertEquals(original, hostKeys.load(HOST, PORT))
        } finally {
            mismatchStore.clear()
        }

        val configs = Collections.synchronizedList(mutableListOf<DenSshConfig>())
        val replacementStore = ViewModelStore()
        val target = viewModel(replacementStore, hostKeys) { config ->
            configs.add(config)
            FailingTransport
        }
        try {
            fillForm(target)
            target.onHostKeyChange(replacementLine)
            target.connect()
            awaitUntil { target.state.value.connectError == "stop" && !target.state.value.busy }

            assertEquals(replacement, configs.single().hostKey)
            assertEquals(replacement, hostKeys.load(HOST, PORT))
            assertNull(target.state.value.hostKeyPrompt)
        } finally {
            replacementStore.clear()
        }
    }

    @Test
    fun keyguardAuthPromptsForUnknownHostKey() = runBlocking {
        val presented = OpenSshPublicKey.parse(KEY_LINE)
        val hostKeys = InMemoryDenHostKeyStore()
        val configs = Collections.synchronizedList(mutableListOf<DenSshConfig>())
        val store = ViewModelStore()
        val target = viewModel(store, hostKeys) { config ->
            configs.add(config)
            if (configs.size == 1) {
                throw SshHostKeyUnknownException(presented)
            }
            FailingTransport
        }
        try {
            target.onHostChange(HOST)
            target.onPortChange(PORT.toString())
            target.onUsernameChange("panda")
            target.putKeyguardEntry(
                KeyguardKeyEntry(
                    keyId = "key-1",
                    description = "okc key",
                    publicKeyType = "ssh-ed25519",
                    publicKeyBlob = byteArrayOf(1, 2, 3),
                ),
            )
            target.connect()
            awaitUntil { target.state.value.hostKeyPrompt != null && !target.state.value.busy }

            assertEquals(FINGERPRINT, target.state.value.hostKeyPrompt?.fingerprint)
            assertNull(configs.single().hostKey)
            assertEquals(ConnectAuthMethod.KEYGUARD, target.state.value.form.authMethod)

            target.acknowledgeHostKey()
            awaitUntil { target.state.value.connectError == "stop" && !target.state.value.busy }

            assertEquals(2, configs.size)
            assertEquals(presented, configs[1].hostKey)
            assertEquals(presented, hostKeys.load(HOST, PORT))
        } finally {
            store.clear()
        }
    }

    private object FailingTransport : RouteBridgeTransport {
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

    private fun viewModel(
        store: ViewModelStore,
        hostKeys: DenHostKeyStore,
        reconnectStore: ReconnectStore = InMemoryReconnectStore(),
        transportFactory: suspend (DenSshConfig) -> RouteBridgeTransport,
    ): DenViewModel {
        val factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return modelClass.cast(
                    DenViewModel(
                        hostKeyStore = hostKeys,
                        reconnectStore = reconnectStore,
                        transportFactory = transportFactory,
                    ),
                )!!
            }
        }
        return ViewModelProvider(store, factory)[DenViewModel::class.java]
    }

    private fun fillForm(target: DenViewModel) {
        target.onHostChange(HOST)
        target.onPortChange(PORT.toString())
        target.onUsernameChange("panda")
        target.onAuthMethodChange(ConnectAuthMethod.PASSWORD)
        target.onPrivateKeyChange("")
        target.onHostKeyChange("")
        target.onPasswordChange("secret")
    }

    private suspend fun awaitUntil(predicate: () -> Boolean) {
        withTimeout(5_000) {
            while (!predicate()) {
                delay(10)
            }
        }
    }
}
