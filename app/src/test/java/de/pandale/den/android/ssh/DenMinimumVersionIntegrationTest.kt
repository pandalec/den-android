package de.pandale.den.android.ssh

import de.pandale.den.android.core.DenCommand
import de.pandale.den.android.core.DenListJson
import de.pandale.den.android.core.DenPingJson
import de.pandale.den.android.core.SessionCatalog
import de.pandale.den.android.core.ShellQuote
import de.pandale.den.android.core.ZmxList
import java.io.File
import java.util.Base64
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.connectbot.sshlib.PublicKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DenMinimumVersionIntegrationTest {
    @Test
    fun pingListAndLocalCandidateMatchFixtureVersion() = runBlocking {
        val transport = CbsshWorkspaceTransport.connect(config())
        val workspace = "android-version-contract-${System.nanoTime()}"
        val prefix = commandPrefix()
        try {
            val ping = DenPingJson.parse(
                transport.exec(prefix + DenCommand.ping()).requireSuccess().stdout,
            )
            assertEquals(expectedVersion(), ping.version)
            assertEquals(2, ping.protocolVersion)
            assertFalse(ping.compositor)
            transport.exec(
                prefix + ShellQuote.command(listOf("zmx", "run", workspace, "-d", "sleep", "300")),
            ).requireSuccess()
            transport.exec(
                prefix + ShellQuote.command(listOf("zmx", "set", workspace, "kind=workspace")),
            ).requireSuccess()

            val (rows, names) = withTimeout(15_000) {
                while (true) {
                    val rows = DenListJson.parse(
                        transport.exec(prefix + DenCommand.list()).requireSuccess().stdout,
                    )
                    val names = ZmxList.parseNames(
                        transport.exec(
                            prefix + ShellQuote.command(listOf("zmx", "list", "--short")),
                        ).requireSuccess().stdout,
                    )
                    if (rows.any { it.name == workspace } && workspace in names) {
                        return@withTimeout rows to names
                    }
                    delay(100)
                }
                throw IllegalStateException("unreachable")
            }
            val row = rows.single { it.name == workspace }

            assertFalse(row.remote)
            assertEquals(workspace, SessionCatalog.realRoot(rows, names, workspace)?.name)
        } finally {
            try {
                transport.exec(
                    prefix + ShellQuote.command(listOf("zmx", "kill", workspace, "--force")),
                )
            } catch (_: Throwable) {
            }
            transport.close()
        }
    }

    private fun commandPrefix(): String {
        val runtime = required("DEN_SSH_TEST_RUNTIME")
        val bin = required("DEN_SSH_TEST_BIN")
        return ShellQuote.command(
            listOf(
                "env",
                "PATH=$bin:/usr/local/bin:/usr/bin:/bin",
                "XDG_RUNTIME_DIR=$runtime",
                "ZMX_DIR=$runtime/zmx",
                "XDG_CONFIG_HOME=$runtime/config",
                "XDG_STATE_HOME=$runtime/state",
                "XDG_CACHE_HOME=$runtime/cache",
            ),
        ) + " "
    }

    private fun config(): DenSshConfig {
        return DenSshConfig(
            host = required("DEN_SSH_TEST_HOST"),
            username = required("DEN_SSH_TEST_USERNAME"),
            privateKeyData = File(required("DEN_SSH_TEST_KEY")).readText(),
            hostKey = PublicKey(
                required("DEN_SSH_TEST_HOST_KEY_TYPE"),
                Base64.getDecoder().decode(required("DEN_SSH_TEST_HOST_KEY")),
            ),
            port = required("DEN_SSH_TEST_PORT").toInt(),
            passphrase = System.getenv("DEN_SSH_TEST_PASSPHRASE")?.takeIf { it.isNotEmpty() },
        )
    }

    private fun expectedVersion(): String {
        return System.getenv("DEN_SSH_TEST_EXPECTED_VERSION")?.takeIf { it.isNotBlank() }
            ?: "0.11.0"
    }

    private fun required(name: String): String {
        return System.getenv(name)?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("missing $name")
    }
}
