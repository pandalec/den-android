package de.pandale.den.android.ssh

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import org.connectbot.sshlib.SessionExit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CbsshWorkspaceTransportTest {
    @Test
    fun cleanAttachExitRequiresZeroStatus() {
        assertTrue(isCleanAttachExit(SessionExit.Status(0L)))
        assertFalse(isCleanAttachExit(SessionExit.Status(1L)))
        assertFalse(isCleanAttachExit(SessionExit.Signal("KILL", false, "")))
        assertFalse(isCleanAttachExit(null))
    }

    @Test
    fun execStreamCapAcceptsBoundaryAndRejectsOverflow() = runBlocking {
        val exact = Channel<ByteArray>(Channel.UNLIMITED)
        exact.trySend(ByteArray(4))
        exact.close()
        assertEquals(4, exact.readAll(maxBytes = 4).size)

        val oversized = Channel<ByteArray>(Channel.UNLIMITED)
        oversized.trySend(ByteArray(3))
        oversized.trySend(ByteArray(2))
        oversized.close()
        val error = assertThrows(SshTransportException::class.java) {
            runBlocking { oversized.readAll(maxBytes = 4) }
        }

        assertTrue(error.message.orEmpty().contains("exceeded 4 bytes"))
    }
}
