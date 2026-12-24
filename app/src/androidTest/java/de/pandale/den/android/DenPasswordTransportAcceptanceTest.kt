package de.pandale.den.android

import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.pandale.den.android.core.ShellQuote
import de.pandale.den.android.ssh.CbsshWorkspaceTransport
import de.pandale.den.android.ssh.DenSshConfig
import de.pandale.den.android.ssh.OpenSshPublicKey
import de.pandale.den.android.ssh.SshHostKeyUnknownException
import de.pandale.den.android.ssh.SshTransportException
import java.io.File
import java.util.Properties
import kotlinx.coroutines.runBlocking
import org.connectbot.sshlib.PublicKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DenPasswordTransportAcceptanceTest {
    private lateinit var config: PasswordEmuConfig

    @Before
    fun loadConfig() {
        config = PasswordEmuConfig.load()
    }

    @Test
    fun passwordAuthenticationConnectsAndRejectsWrongPassword() {
        val transport = runBlocking {
            CbsshWorkspaceTransport.connect(config(config.password))
        }
        try {
            val result = runBlocking {
                transport.exec(ShellQuote.command(listOf("printf", "android-password-ok")))
            }

            assertEquals(0, result.exitCode)
            assertEquals("android-password-ok", result.stdout)
        } finally {
            runBlocking { transport.close() }
        }

        val error = assertThrows(SshTransportException::class.java) {
            runBlocking {
                CbsshWorkspaceTransport.connect(config(config.password + "-wrong")).close()
            }
        }
        assertTrue(error.message.orEmpty().contains("SSH password authentication"))
    }

    @Test
    fun unknownHostKeyIsReturnedThenAcceptedExplicitly() {
        val presented = config.hostKey
        val error = assertThrows(SshHostKeyUnknownException::class.java) {
            runBlocking {
                CbsshWorkspaceTransport.connect(config(config.password, null)).close()
            }
        }
        assertEquals(presented, error.key)

        val transport = runBlocking {
            CbsshWorkspaceTransport.connect(config(config.password, error.key))
        }
        try {
            val result = runBlocking {
                transport.exec(ShellQuote.command(listOf("printf", "android-acknowledged-ok")))
            }

            assertEquals(0, result.exitCode)
            assertEquals("android-acknowledged-ok", result.stdout)
        } finally {
            runBlocking { transport.close() }
        }
    }

    @Test
    fun changedHostKeyIsRejectedWithPasswordAuth() {
        val original = config.hostKey
        val encoded = original.encoded.copyOf()
        encoded[0] = (encoded[0] + 1).toByte()
        val wrong = PublicKey(original.type, encoded)

        val error = assertThrows(SshTransportException::class.java) {
            runBlocking {
                CbsshWorkspaceTransport.connect(config(config.password, wrong)).close()
            }
        }
        assertTrue(error.message.orEmpty().contains("SSH host key rejected"))
    }

    private fun config(
        password: String,
        hostKey: PublicKey? = config.hostKey,
    ): DenSshConfig {
        return DenSshConfig(
            host = config.host,
            username = config.username,
            privateKeyData = "",
            hostKey = hostKey,
            port = config.port,
            password = password,
        )
    }
}

private class PasswordEmuConfig(
    val host: String,
    val port: Int,
    val username: String,
    val password: String,
    val hostKey: PublicKey,
) {
    companion object {
        fun load(): PasswordEmuConfig {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val file = File(context.filesDir, "den-password-e2e.properties")
            if (!file.isFile) {
                throw IllegalStateException("missing password emulator test config")
            }
            val properties = Properties()
            file.inputStream().use { input -> properties.load(input) }
            fun required(key: String): String {
                val value = properties.getProperty(key)?.trim()
                if (value.isNullOrEmpty()) {
                    throw IllegalStateException("missing password emulator config key: $key")
                }
                return value
            }
            val port = required("port").toIntOrNull()
                ?: throw IllegalStateException("invalid password emulator config port")
            val password = String(
                Base64.decode(required("passwordBase64"), Base64.DEFAULT),
                Charsets.UTF_8,
            )
            return PasswordEmuConfig(
                host = required("host"),
                port = port,
                username = required("username"),
                password = password,
                hostKey = OpenSshPublicKey.parse(required("hostKey")),
            )
        }
    }
}
