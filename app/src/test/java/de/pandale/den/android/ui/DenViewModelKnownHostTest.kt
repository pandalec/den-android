package de.pandale.den.android.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import de.pandale.den.android.client.RouteBridge
import de.pandale.den.android.client.RouteBridgeTransport
import de.pandale.den.android.core.AttachLeg
import de.pandale.den.android.core.CommandResult
import de.pandale.den.android.core.DenCommand
import de.pandale.den.android.core.SessionIdentity
import de.pandale.den.android.ssh.InMemoryDenHostKeyStore
import java.util.Collections
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val HOST = "10.10.10.12"
private const val PORT = 22
private const val KEY_LINE =
    "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIMuE/9Eu5hFyPfJKfZmcV2TdbgDvDcKrw9HkVEFRwZ8h"
private const val PING =
    """{"protocol_version":2,"protocol_min":2,"version":"0.10.9","backend":"niri","compositor":true,"capabilities":48}"""
private const val ROWS =
    """[{"name":"ws-one","kind":"workspace","display":"one","workspace":null,"created":40,"pid":1000}]"""
private const val ZMX = "ws-one\n"

class DenViewModelKnownHostTest {
    private class ListingTransport : RouteBridgeTransport {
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
            throw IllegalStateException("stop")
        }

        override suspend fun openRouteBridge(command: String): RouteBridge {
            throw IllegalStateException("stop")
        }

        override suspend fun close() = Unit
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

    @Test
    fun knownHostsLoadAtInitAndSelectFillsFormWithoutCredentials() {
        val store = InMemoryKnownHostStore()
        val entry = KnownHost(HOST, PORT, "panda", ConnectAuthMethod.PASSWORD, KEY_LINE)
        store.save(entry)
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, store) { FailingTransport }
        try {
            assertEquals(listOf(entry), target.state.value.knownHosts)

            target.onPrivateKeyChange("secret-key")
            target.onPasswordChange("secret-password")
            target.onPassphraseChange("secret-passphrase")
            target.selectKnownHost(entry)

            val form = target.state.value.form
            assertEquals(HOST, form.host)
            assertEquals(PORT.toString(), form.port)
            assertEquals("panda", form.username)
            assertEquals(ConnectAuthMethod.PASSWORD, form.authMethod)
            assertEquals(KEY_LINE, form.hostKey)
            assertEquals("", form.privateKey)
            assertEquals("", form.password)
            assertEquals("", form.passphrase)
            assertTrue(form.errors.isEmpty())
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun deleteKnownHostRemovesEntryFromStoreAndState() {
        val store = InMemoryKnownHostStore()
        val entry = KnownHost(HOST, PORT, "panda", ConnectAuthMethod.PASSWORD, KEY_LINE)
        store.save(entry)
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, store) { FailingTransport }
        try {
            target.deleteKnownHost(entry)

            assertTrue(target.state.value.knownHosts.isEmpty())
            assertTrue(store.loadAll().isEmpty())
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun successfulConnectRemembersKnownHost() = runBlocking {
        val store = InMemoryKnownHostStore()
        val configs = Collections.synchronizedList(mutableListOf<de.pandale.den.android.ssh.DenSshConfig>())
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, store) { config ->
            configs.add(config)
            ListingTransport()
        }
        try {
            fillForm(target)
            target.connect()
            awaitUntil { target.state.value.page == DenPage.WORKSPACES && !target.state.value.busy }

            val remembered = target.state.value.knownHosts
            assertEquals(1, remembered.size)
            val entry = remembered.single()
            assertEquals(HOST, entry.host)
            assertEquals(PORT, entry.port)
            assertEquals("panda", entry.username)
            assertEquals(ConnectAuthMethod.PASSWORD, entry.authMethod)
            assertEquals(KEY_LINE, entry.hostKey)
            assertEquals(listOf(entry), store.loadAll())
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun failedConnectDoesNotRememberKnownHost() = runBlocking {
        val store = InMemoryKnownHostStore()
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, store) { FailingTransport }
        try {
            fillForm(target)
            target.connect()
            awaitUntil { target.state.value.connectError == "stop" && !target.state.value.busy }

            assertTrue(target.state.value.knownHosts.isEmpty())
            assertTrue(store.loadAll().isEmpty())
            assertNull(target.state.value.hostKeyPrompt)
        } finally {
            viewModelStore.clear()
        }
    }

    private fun viewModel(
        store: ViewModelStore,
        knownHosts: KnownHostStore,
        transportFactory: suspend (de.pandale.den.android.ssh.DenSshConfig) -> RouteBridgeTransport,
    ): DenViewModel {
        val factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return modelClass.cast(
                    DenViewModel(
                        hostKeyStore = InMemoryDenHostKeyStore(),
                        knownHostStore = knownHosts,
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
        target.onHostKeyChange(KEY_LINE)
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
