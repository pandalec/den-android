package de.pandale.den.android.ssh

import de.pandale.den.android.core.ShellQuote
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.connectbot.sshlib.PublicKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CbsshPasswordIntegrationTest {
    @Test
    fun passwordAuthenticationConnectsAndRejectsWrongPassword() {
        val password = required("DEN_SSH_TEST_PASSWORD")
        val transport = runBlocking {
            CbsshWorkspaceTransport.connect(config(password))
        }
        try {
            val result = runBlocking {
                transport.exec(ShellQuote.command(listOf("printf", "password-ok")))
            }

            assertEquals(0, result.exitCode)
            assertEquals("password-ok", result.stdout)
        } finally {
            runBlocking { transport.close() }
        }

        val error = assertThrows(SshTransportException::class.java) {
            runBlocking {
                CbsshWorkspaceTransport.connect(config(password + "-wrong")).close()
            }
        }
        assertTrue(error.message.orEmpty().contains("SSH password authentication"))
    }

    @Test
    fun unknownHostKeyIsReturnedThenAcceptedExplicitly() {
        val password = required("DEN_SSH_TEST_PASSWORD")
        val presented = hostKey()
        val error = assertThrows(SshHostKeyUnknownException::class.java) {
            runBlocking {
                CbsshWorkspaceTransport.connect(config(password, null)).close()
            }
        }
        assertEquals(presented, error.key)

        val transport = runBlocking {
            CbsshWorkspaceTransport.connect(config(password, error.key))
        }
        try {
            val result = runBlocking {
                transport.exec(ShellQuote.command(listOf("printf", "acknowledged-ok")))
            }

            assertEquals(0, result.exitCode)
            assertEquals("acknowledged-ok", result.stdout)
        } finally {
            runBlocking { transport.close() }
        }
    }

    @Test
    fun changedHostKeyIsRejectedWithPasswordAuth() {
        val password = required("DEN_SSH_TEST_PASSWORD")
        val original = hostKey()
        val encoded = original.encoded.copyOf()
        encoded[0] = (encoded[0] + 1).toByte()
        val wrong = PublicKey(original.type, encoded)

        val error = assertThrows(SshTransportException::class.java) {
            runBlocking {
                CbsshWorkspaceTransport.connect(config(password, wrong)).close()
            }
        }
        assertTrue(error.message.orEmpty().contains("SSH host key rejected"))
    }

    private fun config(password: String, hostKey: PublicKey? = hostKey()): DenSshConfig {
        return DenSshConfig(
            host = required("DEN_SSH_TEST_HOST"),
            username = required("DEN_SSH_TEST_USERNAME"),
            privateKeyData = "",
            hostKey = hostKey,
            port = System.getenv("DEN_SSH_TEST_PORT")?.toInt() ?: 22,
            password = password,
        )
    }

    private fun hostKey(): PublicKey {
        return PublicKey(
            required("DEN_SSH_TEST_HOST_KEY_TYPE"),
            Base64.getDecoder().decode(required("DEN_SSH_TEST_HOST_KEY")),
        )
    }

    private fun required(name: String): String {
        return System.getenv(name)?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("missing $name")
    }
}
