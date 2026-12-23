package de.pandale.den.android.ssh

import de.pandale.den.android.core.ClaimedByOtherException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachHandshakeTest {
    @Test
    fun readyMarkerSurvivesSingleByteChunksAndPreservesLeftover() {
        val marker = AttachHandshake.READY_MARKER.toByteArray(Charsets.US_ASCII)
        val chunks = mutableListOf<ByteArray>()
        chunks += "ssh banner\n".toByteArray()
        for (index in marker.indices) {
            if (index == marker.lastIndex) {
                chunks += byteArrayOf(marker[index]) + "terminal".toByteArray()
            } else {
                chunks += byteArrayOf(marker[index])
            }
        }

        val leftover = runBlocking { AttachHandshake(channelOf(chunks)).await() }

        assertArrayEquals("terminal".toByteArray(), leftover)
    }

    @Test
    fun claimedByOtherFailureSupportsPtyCrlf() {
        val payload = "{\"code\":\"claimed-by-other\",\"message\":\"claimed by another screen\"}"
        val bytes = (AttachHandshake.ERROR_PREFIX + payload + "\r\n").toByteArray()
        val chunks = bytes.map { byteArrayOf(it) }

        val error = assertThrows(ClaimedByOtherException::class.java) {
            runBlocking { AttachHandshake(channelOf(chunks)).await() }
        }

        assertEquals("claimed by another screen", error.message)
    }

    @Test
    fun noSessionFailureDoesNotRequestClaimRetry() {
        val payload = "{\"code\":\"no-session\",\"message\":\"no existing session\"}"
        val input = channelOf(listOf((AttachHandshake.ERROR_PREFIX + payload + "\n").toByteArray()))

        val error = assertThrows(SshTransportException::class.java) {
            runBlocking { AttachHandshake(input).await() }
        }

        assertTrue(error.message.orEmpty().contains("no-session"))
        assertTrue(error.message.orEmpty().contains("no existing session"))
    }

    @Test
    fun closeBeforeReadyFailsClosed() {
        val input = channelOf(listOf("banner only".toByteArray()))

        val error = assertThrows(SshTransportException::class.java) {
            runBlocking { AttachHandshake(input).await() }
        }

        assertTrue(error.message.orEmpty().contains("before readiness"))
    }

    @Test
    fun oversizedPremarkerInputFailsClosed() {
        val input = channelOf(listOf(ByteArray(65537)))

        val error = assertThrows(SshTransportException::class.java) {
            runBlocking { AttachHandshake(input).await() }
        }

        assertTrue(error.message.orEmpty().contains("exceeded 65536 bytes"))
    }

    private fun channelOf(chunks: List<ByteArray>): Channel<ByteArray> {
        return Channel<ByteArray>(Channel.UNLIMITED).apply {
            for (chunk in chunks) {
                trySend(chunk).getOrThrow()
            }
            close()
        }
    }
}
