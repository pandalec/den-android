package de.pandale.den.android.ssh

import org.connectbot.sshlib.PublicKey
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

    private fun config(host: String): DenSshConfig {
        return DenSshConfig(
            host = host,
            username = "panda",
            privateKeyData = "key",
            hostKey = PublicKey("ssh-ed25519", byteArrayOf(1)),
        )
    }
}
