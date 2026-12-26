package de.pandale.den.android.ssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SshInstallCommandTest {
    private val keyLine = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAITest panda@android"

    @Test
    fun buildsCommandWithUserHostAndDefaultPort() {
        val command = SshInstallCommand.build(keyLine, "panda", "pndpc", "22")
        assertEquals(
            "echo '$keyLine' | ssh panda@pndpc " +
                "'umask 077; mkdir -p .ssh; cat >> .ssh/authorized_keys'",
            command,
        )
    }

    @Test
    fun addsPortFlagForNonDefaultPort() {
        val command = SshInstallCommand.build(keyLine, "panda", "pndpc", "2222")
        assertTrue(command.contains("ssh -p 2222 panda@pndpc"))
    }

    @Test
    fun omitsUserWhenBlank() {
        val command = SshInstallCommand.build(keyLine, "", "pndpc", "22")
        assertTrue(command.contains("| ssh pndpc "))
    }

    @Test
    fun escapesSingleQuotesInTheKeyLine() {
        val command = SshInstallCommand.build("ssh-ed25519 AAAA it's", "p", "h", "22")
        assertTrue(command.contains("'ssh-ed25519 AAAA it'\\''s'"))
    }

    @Test
    fun rejectsBlankHost() {
        assertThrows(IllegalArgumentException::class.java) {
            SshInstallCommand.build(keyLine, "panda", "", "22")
        }
    }

    @Test
    fun rejectsBlankKeyLine() {
        assertThrows(IllegalArgumentException::class.java) {
            SshInstallCommand.build("", "panda", "pndpc", "22")
        }
    }
}
