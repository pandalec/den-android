package de.pandale.den.android.ssh

import org.connectbot.sshlib.PublicKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class DenSshConfigTest {
    @Test
    fun acceptsPrivateLanIpv4Literals() {
        val hosts = listOf(
            "10.0.0.1",
            "10.10.10.12",
            "172.16.0.1",
            "172.31.255.254",
            "192.168.1.20",
            "169.254.10.20",
        )

        for (host in hosts) {
            config(host)
        }
    }

    @Test
    fun rejectsNonLanAndAmbiguousEndpoints() {
        val hosts = listOf(
            "8.8.8.8",
            "172.15.0.1",
            "172.32.0.1",
            "192.167.1.1",
            "192.169.1.1",
            "127.0.0.1",
            "localhost",
            "den-c",
            "::1",
            "fd00::1",
            "010.10.10.12",
            "10.10.10",
            "10.10.10.256",
            "10.10.10.-1",
            "10.10.10.1\n",
        )

        for (host in hosts) {
            assertThrows("host: $host", IllegalArgumentException::class.java) {
                config(host)
            }
        }
    }

    @Test
    fun acceptsPasswordWithoutPrivateKey() {
        config(host = "10.0.0.1", privateKeyData = "", hostKey = null, password = "secret")
    }

    @Test
    fun privateKeyWithoutPinnedHostKeyIsAllowedForTrustOnFirstUse() {
        val config = config(host = "10.0.0.1", hostKey = null)

        assertNull(config.hostKey)
        assertEquals("key", config.privateKeyData)
    }

    @Test
    fun rejectsMissingEmptyAndAmbiguousAuthentication() {
        assertThrows(IllegalArgumentException::class.java) {
            config(host = "10.0.0.1", privateKeyData = " ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            config(host = "10.0.0.1", privateKeyData = "", password = "")
        }
        assertThrows(IllegalArgumentException::class.java) {
            config(host = "10.0.0.1", password = "secret")
        }
        assertThrows(IllegalArgumentException::class.java) {
            config(host = "10.0.0.1", privateKeyData = "", password = "secret", passphrase = "x")
        }
    }

    private fun config(
        host: String,
        privateKeyData: String = "key",
        hostKey: PublicKey? = PublicKey("ssh-ed25519", byteArrayOf(1)),
        password: String? = null,
        passphrase: String? = null,
    ): DenSshConfig {
        return DenSshConfig(
            host = host,
            username = "panda",
            privateKeyData = privateKeyData,
            hostKey = hostKey,
            passphrase = passphrase,
            password = password,
        )
    }
}
