package de.pandale.den.android.ssh

import de.pandale.den.android.client.RouteBridge
import de.pandale.den.android.client.RouteBridgeTransport
import de.pandale.den.android.core.AttachLeg
import de.pandale.den.android.core.CommandResult
import de.pandale.den.android.core.SessionIdentity
import de.pandale.den.android.core.StdinWorkspaceTransport
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.connectbot.sshlib.AuthResult
import org.connectbot.sshlib.ConnectResult
import org.connectbot.sshlib.PortForwarder
import org.connectbot.sshlib.PublicKey
import org.connectbot.sshlib.SessionExit
import org.connectbot.sshlib.SshClient
import org.connectbot.sshlib.SshClientConfig
import org.connectbot.sshlib.SshSession

class SshTransportException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

class SshHostKeyUnknownException(
    val key: PublicKey,
) : IOException("SSH host key acknowledgment required")

class CbsshWorkspaceTransport private constructor(
    private val client: SshClient,
) : RouteBridgeTransport, StdinWorkspaceTransport {
    override val supportsModeHistory: Boolean = true
    private val closed = AtomicBoolean(false)

    @Volatile
    private var ptyWidthChars: Int = 0

    @Volatile
    private var ptyHeightRows: Int = 0

    override fun setPtyDimensions(widthChars: Int, heightRows: Int) {
        ptyWidthChars = widthChars
        ptyHeightRows = heightRows
    }

    companion object {
        private const val ATTACH_HANDSHAKE_TIMEOUT_MS = 15_000L
        private const val EXEC_TIMEOUT_MS = 10_000L
        private const val STDIN_EXEC_TIMEOUT_MS = 30_000L
        private const val SSH_WRITE_BYTES = 16 * 1024

        suspend fun connect(
            config: DenSshConfig,
            sshKeyAgent: SshKeyAgent? = null,
        ): CbsshWorkspaceTransport {
            val client = SshClient(
                SshClientConfig {
                    host = config.host
                    port = config.port
                    hostKeyVerifier = config.hostKey?.let(::PinnedHostKeyVerifier) ?: RejectAllHostKeyVerifier
                    autoDisconnectOnLastChannelClose = false
                },
            )
            try {
                when (val result = client.connect()) {
                    ConnectResult.Success -> Unit
                    is ConnectResult.HostKeyRejected -> {
                        if (config.hostKey == null) {
                            throw SshHostKeyUnknownException(result.key)
                        }
                        throw SshTransportException("SSH host key rejected")
                    }
                    is ConnectResult.AlgorithmMismatch ->
                        throw SshTransportException("SSH algorithm mismatch: ${result.message}")
                    is ConnectResult.TransportError ->
                        throw SshTransportException("SSH transport failed", result.cause)
                    is ConnectResult.ProtocolError ->
                        throw SshTransportException("SSH protocol failed: ${result.message}", result.cause)
                }
                val authMethod: String
                val authResult = when {
                    config.sshKeyEntry != null -> {
                        if (sshKeyAgent == null) {
                            throw SshTransportException("SSH key agent not available")
                        }
                        authMethod = "ssh-key-app"
                        sshKeyAgent.bind(config.sshKeyEntry.providerPackage.takeIf { it.isNotEmpty() })
                        val handler = SshKeyAuthHandler(
                            signer = SshKeySigner { keyId, data -> sshKeyAgent.sign(keyId, data) },
                            keyEntry = config.sshKeyEntry,
                        )
                        client.authenticate(config.username, handler)
                    }
                    config.password == null -> {
                        authMethod = "public-key"
                        client.authenticatePublicKey(
                            config.username,
                            config.privateKeyData,
                            config.passphrase,
                        )
                    }
                    else -> {
                        authMethod = "password"
                        client.authenticatePassword(config.username, config.password)
                    }
                }
                when (authResult) {
                    AuthResult.Success -> Unit
                    is AuthResult.Failure -> throw SshTransportException(
                        "SSH $authMethod authentication rejected; allowed: ${authResult.allowedMethods.joinToString()}",
                    )
                    is AuthResult.Error -> throw SshTransportException(
                        "SSH $authMethod authentication failed: ${authResult.message}",
                        authResult.cause,
                    )
                }
                return CbsshWorkspaceTransport(client)
            } catch (error: Throwable) {
                try {
                    client.disconnect()
                } catch (closeError: Throwable) {
                    if (error !== closeError) error.addSuppressed(closeError)
                }
                throw error
            }
        }
    }

    override suspend fun exec(command: String): CommandResult = execInternal(command, null)

    override suspend fun exec(command: String, stdin: ByteArray): CommandResult =
        execInternal(command, stdin)

    private suspend fun execInternal(command: String, stdin: ByteArray?): CommandResult {
        val session = openSession()
        try {
            if (!session.requestExec(command)) {
                throw SshTransportException("SSH server rejected exec")
            }
            val timeout = if (stdin == null) EXEC_TIMEOUT_MS else STDIN_EXEC_TIMEOUT_MS
            return withTimeout(timeout) {
                coroutineScope {
                    val stdout = async { session.stdout.readAll() }
                    val stderr = async { session.stderr.readAll() }
                    val writer = if (stdin == null) {
                        null
                    } else {
                        async {
                            var offset = 0
                            while (offset < stdin.size) {
                                val end = minOf(offset + SSH_WRITE_BYTES, stdin.size)
                                session.write(stdin.copyOfRange(offset, end))
                                offset = end
                            }
                            session.sendEof()
                        }
                    }
                    val exit = async { session.exitInfo.await() }
                    writer?.await()
                    val status = exit.await()
                    val output = stdout.await()
                    val error = stderr.await()
                    val exitCode = when (status) {
                        is SessionExit.Status -> {
                            if (status.code !in 0L..255L) {
                                throw SshTransportException("SSH command returned invalid exit status ${status.code}")
                            }
                            status.code.toInt()
                        }
                        is SessionExit.Signal -> throw SshTransportException(
                            "SSH command terminated by signal ${status.signalName}",
                        )
                        null -> throw SshTransportException("SSH command exited without a status")
                    }
                    CommandResult(
                        command = command,
                        exitCode = exitCode,
                        stdout = output.toString(Charsets.UTF_8),
                        stderr = error.toString(Charsets.UTF_8),
                    )
                }
            }
        } finally {
            session.close()
        }
    }

    override suspend fun attach(command: String, identity: SessionIdentity): AttachLeg =
        attachInternal(command, identity, readyHandshake = true)

    override suspend fun attachSession(command: String, identity: SessionIdentity): AttachLeg =
        attachInternal(command, identity, readyHandshake = false)

    private suspend fun attachInternal(
        command: String,
        identity: SessionIdentity,
        readyHandshake: Boolean,
    ): AttachLeg {
        val session = openSession()
        try {
            val widthChars = ptyWidthChars.takeIf { it > 0 } ?: 80
            val heightRows = ptyHeightRows.takeIf { it > 0 } ?: 24
            if (!session.requestPty(
                    terminalType = "xterm-256color",
                    widthChars = widthChars,
                    heightRows = heightRows,
                    widthPixels = 0,
                    heightPixels = 0,
                )
            ) {
                throw SshTransportException("SSH server rejected PTY request")
            }
            if (!session.requestExec(command)) {
                throw SshTransportException("SSH server rejected attach exec")
            }
            val initial = if (readyHandshake) {
                withTimeout(ATTACH_HANDSHAKE_TIMEOUT_MS) {
                    AttachHandshake(session.stdout).await()
                }
            } else {
                byteArrayOf()
            }
            return CbsshAttachLeg(identity, session, initial)
        } catch (error: Throwable) {
            session.close()
            throw error
        }
    }

    suspend fun routeBridge(command: String): CbsshRouteBridge {
        val session = openSession()
        try {
            if (!session.requestExec(command)) {
                throw SshTransportException("SSH server rejected route bridge exec")
            }
            return CbsshRouteBridge(session)
        } catch (error: Throwable) {
            session.close()
            throw error
        }
    }

    override suspend fun openRouteBridge(command: String): RouteBridge = routeBridge(command)

    suspend fun remotePortForward(
        remoteBindAddress: String,
        remoteBindPort: Int,
        localHost: String,
        localPort: Int,
    ): PortForwarder {
        if (closed.get()) throw SshTransportException("SSH transport is closed")
        return client.remotePortForward(remoteBindAddress, remoteBindPort, localHost, localPort)
            ?: throw SshTransportException("SSH server rejected remote port forwarding")
    }

    override suspend fun close() {
        if (closed.compareAndSet(false, true)) {
            client.disconnect()
        }
    }

    private suspend fun openSession(): SshSession {
        if (closed.get()) throw SshTransportException("SSH transport is closed")
        return client.openSession() ?: throw SshTransportException("Could not open SSH session")
    }
}

class CbsshRouteBridge internal constructor(
    private val session: SshSession,
) : RouteBridge {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val closed = AtomicBoolean(false)
    private val finished = AtomicBoolean(false)
    private val failure = AtomicReference<Throwable?>(null)
    private val endpointInput = PipedInputStream(ROUTE_PIPE_BYTES)
    private val hostOutput = PipedOutputStream(endpointInput)
    private val hostInput = PipedInputStream(ROUTE_PIPE_BYTES)
    private val endpointOutput = PipedOutputStream(hostInput)
    private val stderr = ByteArrayOutputStream()

    override val input: InputStream = endpointInput
    override val output: OutputStream = endpointOutput

    init {
        scope.launch {
            try {
                for (chunk in session.stdout) {
                    hostOutput.write(chunk)
                }
            } catch (error: Throwable) {
                recordFailure(error)
            } finally {
                closeQuietly(hostOutput)
            }
        }
        scope.launch {
            try {
                val buffer = ByteArray(ROUTE_PIPE_BYTES)
                while (!closed.get() && !finished.get()) {
                    val count = hostInput.read(buffer)
                    if (count < 0) {
                        if (!closed.get() && !finished.get()) {
                            session.sendEof()
                        }
                        break
                    }
                    if (count > 0) {
                        session.write(buffer.copyOf(count))
                    }
                }
            } catch (error: Throwable) {
                recordFailure(error)
            } finally {
                closeQuietly(hostInput)
            }
        }
        scope.launch {
            try {
                for (chunk in session.stderr) {
                    appendStderr(chunk)
                }
            } catch (error: Throwable) {
                recordFailure(error)
            }
        }
        scope.launch {
            try {
                session.exitInfo.await()
            } catch (error: Throwable) {
                recordFailure(error)
            } finally {
                finished.set(true)
                closeQuietly(hostInput)
            }
        }
    }

    override suspend fun awaitExit(): Int {
        if (closed.get()) throw SshTransportException("SSH route bridge is closed")
        val exit = session.exitInfo.await()
        return when (exit) {
            is SessionExit.Status -> {
                if (exit.code !in 0L..255L) {
                    throw SshTransportException("SSH route bridge returned invalid exit status ${exit.code}")
                }
                exit.code.toInt()
            }
            is SessionExit.Signal -> {
                val cause = failure.get()
                if (cause != null) {
                    throw SshTransportException("SSH route bridge failed: ${cause.message}", cause)
                }
                throw SshTransportException("SSH route bridge terminated by signal ${exit.signalName}")
            }
            null -> {
                val cause = failure.get()
                if (cause != null) {
                    throw SshTransportException("SSH route bridge failed: ${cause.message}", cause)
                }
                throw SshTransportException("SSH route bridge exited without a status")
            }
        }
    }

    @Synchronized
    fun stderrText(): String {
        return String(stderr.toByteArray(), Charsets.UTF_8)
    }

    @Synchronized
    private fun appendStderr(chunk: ByteArray) {
        val remaining = MAX_ROUTE_STDERR_BYTES - stderr.size()
        if (remaining > 0) {
            stderr.write(chunk, 0, minOf(remaining, chunk.size))
        }
    }

    private fun recordFailure(error: Throwable) {
        if (!closed.get() && !finished.get() && failure.compareAndSet(null, error)) {
            try {
                session.close()
            } catch (closeError: Throwable) {
                error.addSuppressed(closeError)
            }
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            finished.set(true)
            try {
                session.close()
            } finally {
                closeQuietly(hostOutput)
                closeQuietly(hostInput)
                closeQuietly(endpointOutput)
                closeQuietly(endpointInput)
                scope.cancel()
            }
        }
    }
}

private fun closeQuietly(resource: Closeable) {
    try {
        resource.close()
    } catch (_: Throwable) {
    }
}

private const val ROUTE_PIPE_BYTES = 65536
private const val MAX_ROUTE_STDERR_BYTES = 16 * 1024
private const val ATTACH_EXIT_INFO_TIMEOUT_MS = 5_000L

internal fun isCleanAttachExit(exit: SessionExit?): Boolean {
    return exit is SessionExit.Status && exit.code == 0L
}

private class CbsshAttachLeg(
    override val identity: SessionIdentity,
    private val session: SshSession,
    initial: ByteArray,
) : AttachLeg {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val channel = Channel<ByteArray>(Channel.BUFFERED)
    private val closed = AtomicBoolean(false)
    private val outputSeen = AtomicBoolean(false)
    private val ready = CompletableDeferred<Unit>()

    override val output: ReceiveChannel<ByteArray> = channel

    init {
        scope.launch {
            try {
                if (initial.isNotEmpty()) {
                    markOutput()
                    channel.send(initial)
                }
                coroutineScope {
                    val stdout = launch {
                        for (chunk in session.stdout) {
                            markOutput()
                            channel.send(chunk)
                        }
                    }
                    val stderr = launch {
                        for (chunk in session.stderr) {
                            markOutput()
                            channel.send(chunk)
                        }
                    }
                    stdout.join()
                    stderr.join()
                }
                if (closed.get()) {
                    channel.close()
                } else if (remoteExitedCleanly()) {
                    channel.close()
                } else {
                    channel.close(SshTransportException("attach channel closed unexpectedly"))
                }
            } catch (error: Throwable) {
                if (closed.get()) {
                    channel.close()
                } else {
                    channel.close(error)
                }
            } finally {
                if (!outputSeen.get()) {
                    ready.completeExceptionally(SshTransportException("attach channel closed before initial output"))
                }
                scope.cancel()
            }
        }
    }

    override suspend fun awaitReady() {
        ready.await()
    }

    private suspend fun remoteExitedCleanly(): Boolean {
        val exit = withTimeoutOrNull(ATTACH_EXIT_INFO_TIMEOUT_MS) { session.exitInfo.await() }
        return isCleanAttachExit(exit)
    }

    private fun markOutput() {
        if (outputSeen.compareAndSet(false, true)) {
            ready.complete(Unit)
        }
    }

    override suspend fun writeInput(data: ByteArray) {
        session.write(data)
    }

    override suspend fun resize(
        widthChars: Int,
        heightRows: Int,
        widthPixels: Int,
        heightPixels: Int,
    ): Boolean {
        return session.resizeTerminal(widthChars, heightRows, widthPixels, heightPixels)
    }

    override suspend fun close() {
        if (closed.compareAndSet(false, true)) {
            session.close()
            scope.cancel()
            channel.close()
        }
    }
}

internal const val MAX_EXEC_STREAM_BYTES = 16 * 1024 * 1024

internal suspend fun ReceiveChannel<ByteArray>.readAll(
    maxBytes: Int = MAX_EXEC_STREAM_BYTES,
): ByteArray {
    val result = ByteArrayOutputStream()
    var total = 0
    for (chunk in this) {
        total += chunk.size
        if (total > maxBytes) {
            throw SshTransportException("SSH command stream exceeded $maxBytes bytes")
        }
        result.write(chunk)
    }
    return result.toByteArray()
}
