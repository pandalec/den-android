package de.pandale.den.android.ui

import de.pandale.den.android.ssh.DenSshConfig
import de.pandale.den.android.ssh.OpenSshPublicKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReconnectCodecTest {
    @Test
    fun privateKeyRequestRoundTrips() {
        val config = DenSshConfig(
            host = "10.10.10.12",
            username = "panda",
            privateKeyData = "synthetic-private-key",
            hostKey = OpenSshPublicKey.parse(KEY_LINE),
            port = 2222,
            passphrase = "synthetic-passphrase",
        )
        val request = ReconnectRequest("ws-one", "ws-one:editor", config)

        val decoded = ReconnectCodec.decode(ReconnectCodec.encode(request))

        requireNotNull(decoded)
        assertEquals(request.workspace, decoded.workspace)
        assertEquals(request.selectedTab, decoded.selectedTab)
        assertTrue(decoded.restoreOnLaunch)
        assertEquals(config.host, decoded.config.host)
        assertEquals(config.port, decoded.config.port)
        assertEquals(config.username, decoded.config.username)
        assertEquals(config.privateKeyData, decoded.config.privateKeyData)
        assertEquals(config.passphrase, decoded.config.passphrase)
        assertEquals(OpenSshPublicKey.format(config.hostKey!!), OpenSshPublicKey.format(decoded.config.hostKey!!))
        assertNull(decoded.config.password)
    }

    @Test
    fun passwordRequestRoundTripsWithoutHostKey() {
        val config = DenSshConfig(
            host = "192.168.1.20",
            username = "panda",
            hostKey = null,
            password = "synthetic-password",
        )
        val request = ReconnectRequest("ws-two", "ws-two", config)

        val decoded = ReconnectCodec.decode(ReconnectCodec.encode(request))

        requireNotNull(decoded)
        assertEquals(config.password, decoded.config.password)
        assertEquals("", decoded.config.privateKeyData)
        assertNull(decoded.config.hostKey)
        assertNull(decoded.config.passphrase)
    }

    @Test
    fun missingOrDisabledLaunchMarkerDoesNotRestore() {
        val legacy = ReconnectCodec.decode(
            """{"workspace":"ws","selectedTab":"ws","host":"10.0.0.1","port":22,"username":"p","privateKey":"","passphrase":"","password":"pw","hostKey":""}""",
        )
        requireNotNull(legacy)
        assertFalse(legacy.restoreOnLaunch)

        val disabled = legacy.copy(restoreOnLaunch = false)
        val decoded = ReconnectCodec.decode(ReconnectCodec.encode(disabled))
        requireNotNull(decoded)
        assertFalse(decoded.restoreOnLaunch)
    }

    @Test
    fun invalidRecordIsRejected() {
        assertNull(ReconnectCodec.decode("not-json"))
        assertNull(
            ReconnectCodec.decode(
                """{"workspace":"ws","selectedTab":"ws","host":"10.0.0.1","port":70000,"username":"p","privateKey":"k","passphrase":"","password":"","hostKey":""}""",
            ),
        )
    }

    private companion object {
        const val KEY_LINE =
            "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIMuE/9Eu5hFyPfJKfZmcV2TdbgDvDcKrw9HkVEFRwZ8h"
    }
}
