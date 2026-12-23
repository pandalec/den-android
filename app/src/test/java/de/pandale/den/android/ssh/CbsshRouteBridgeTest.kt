package de.pandale.den.android.ssh

import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.connectbot.sshlib.SessionExit
import org.connectbot.sshlib.SshSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CbsshRouteBridgeTest {

    @Test(timeout = 20000)
    fun awaitExitReturnsStatusEvenWhenPumpFailureRecorded() {
        val session = FakeSshSession()
        val bridge = CbsshRouteBridge(session)
        try {
            session.stdoutChannel.close(IOException("stdout pump failed"))
            runBlocking { withTimeout(TIMEOUT_MS) { session.closeCalled.await() } }
            session.exitInfoDeferred.complete(SessionExit.Status(7L))
            val status = runBlocking { withTimeout(TIMEOUT_MS) { bridge.awaitExit() } }
            assertEquals(7, status)
        } finally {
            bridge.close()
            session.closeChannels()
        }
    }

    @Test(timeout = 20000)
    fun awaitExitThrowsRecordedFailureWhenExitInfoIsNull() {
        val session = FakeSshSession()
        val bridge = CbsshRouteBridge(session)
        try {
            val failure = IOException("stdout pump failed")
            session.stdoutChannel.close(failure)
            runBlocking { withTimeout(TIMEOUT_MS) { session.closeCalled.await() } }
            session.exitInfoDeferred.complete(null)
            val error = assertThrows(SshTransportException::class.java) {
                runBlocking { withTimeout(TIMEOUT_MS) { bridge.awaitExit() } }
            }
            assertTrue(error.message.orEmpty().contains("stdout pump failed"))
            assertSame(failure, error.rootCause())
        } finally {
            bridge.close()
            session.closeChannels()
        }
    }

    @Test(timeout = 20000)
    fun awaitExitThrowsRecordedFailureWhenExitInfoIsSignal() {
        val session = FakeSshSession()
        val bridge = CbsshRouteBridge(session)
        try {
            val failure = IOException("stderr pump failed")
            session.stderrChannel.close(failure)
            runBlocking { withTimeout(TIMEOUT_MS) { session.closeCalled.await() } }
            session.exitInfoDeferred.complete(SessionExit.Signal("KILL", false, ""))
            val error = assertThrows(SshTransportException::class.java) {
                runBlocking { withTimeout(TIMEOUT_MS) { bridge.awaitExit() } }
            }
            assertTrue(error.message.orEmpty().contains("stderr pump failed"))
            assertSame(failure, error.rootCause())
        } finally {
            bridge.close()
            session.closeChannels()
        }
    }

    @Test(timeout = 20000)
    fun awaitExitAfterCloseThrowsBridgeClosed() {
        val session = FakeSshSession()
        val bridge = CbsshRouteBridge(session)
        try {
            bridge.close()
            val error = assertThrows(SshTransportException::class.java) {
                runBlocking { withTimeout(TIMEOUT_MS) { bridge.awaitExit() } }
            }
            assertEquals("SSH route bridge is closed", error.message)
            assertTrue(session.closeCalled.isCompleted)
        } finally {
            bridge.close()
            session.closeChannels()
        }
    }

    @Test(timeout = 20000)
    fun outputCloseSendsEofInsteadOfClosingSession() {
        val session = FakeSshSession()
        val bridge = CbsshRouteBridge(session)
        try {
            bridge.output.close()
            runBlocking { withTimeout(TIMEOUT_MS) { session.sendEofCalled.await() } }
            assertEquals(1, session.sendEofCount.get())
            assertFalse(session.closeCalled.isCompleted)
        } finally {
            bridge.close()
            session.closeChannels()
        }
    }
}

private class FakeSshSession : SshSession {
    val stdoutChannel = Channel<ByteArray>(Channel.UNLIMITED)
    val stderrChannel = Channel<ByteArray>(Channel.UNLIMITED)
    val exitInfoDeferred = CompletableDeferred<SessionExit?>()
    val sendEofCalled = CompletableDeferred<Unit>()
    val closeCalled = CompletableDeferred<Unit>()
    val sendEofCount = AtomicInteger(0)

    override val localChannelNumber: Int = 0
    override val remoteChannelNumber: Int = 0
    override val isOpen: Boolean = true
    override val stdout: ReceiveChannel<ByteArray> = stdoutChannel
    override val stderr: ReceiveChannel<ByteArray> = stderrChannel
    override val exitInfo: Deferred<SessionExit?> = exitInfoDeferred

    override suspend fun requestPty(
        terminalType: String,
        widthChars: Int,
        heightRows: Int,
        widthPixels: Int,
        heightPixels: Int,
        terminalModes: ByteArray,
    ): Boolean = false

    override suspend fun resizeTerminal(
        widthChars: Int,
        heightRows: Int,
        widthPixels: Int,
        heightPixels: Int,
    ): Boolean = false

    override suspend fun requestEnv(name: String, value: String): Boolean = false

    override suspend fun requestShell(): Boolean = false

    override suspend fun requestExec(command: String): Boolean = false

    override suspend fun requestSubsystem(name: String): Boolean = false

    override suspend fun write(data: ByteArray) = Unit

    override suspend fun read(): ByteArray? = null

    override suspend fun readExtended(): Pair<Int, ByteArray>? = null

    override suspend fun sendEof() {
        sendEofCount.incrementAndGet()
        sendEofCalled.complete(Unit)
    }

    override fun close() {
        closeCalled.complete(Unit)
    }

    fun closeChannels() {
        stdoutChannel.close()
        stderrChannel.close()
        exitInfoDeferred.complete(null)
    }
}

private fun Throwable.rootCause(): Throwable = generateSequence(this) { it.cause }.last()

private const val TIMEOUT_MS = 5000L
