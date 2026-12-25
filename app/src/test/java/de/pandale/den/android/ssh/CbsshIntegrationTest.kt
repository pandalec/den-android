package de.pandale.den.android.ssh

import de.pandale.den.android.core.ClaimedByOtherException
import de.pandale.den.android.core.DenCommand
import de.pandale.den.android.core.Frame
import de.pandale.den.android.core.FrameType
import de.pandale.den.android.core.RouteBridgeCodec
import de.pandale.den.android.core.RouteClientEndpoint
import de.pandale.den.android.core.SessionIdentity
import de.pandale.den.android.core.ShellQuote
import de.pandale.den.android.core.ViewerRoute
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.Base64
import java.util.HexFormat
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.connectbot.sshlib.PortForwarder
import org.connectbot.sshlib.PublicKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CbsshIntegrationTest {
    @Test
    fun execDrainsLargeStreamsEnforcesCapAndReturnsStatus() {
        val transport = runBlocking { connect() }
        try {
            val script =
                "import sys; " +
                "sys.stdout.buffer.write(b'O' * 3000000); sys.stdout.buffer.flush(); " +
                "sys.stderr.buffer.write(b'E' * 4000000); sys.stderr.buffer.flush(); " +
                "sys.exit(42)"
            val result = runBlocking {
                transport.exec(ShellQuote.command(listOf("python3", "-c", script)))
            }

            assertEquals(42, result.exitCode)
            assertEquals(3_000_000, result.stdout.length)
            assertEquals(4_000_000, result.stderr.length)
            assertTrue(result.stdout.all { it == 'O' })
            assertTrue(result.stderr.all { it == 'E' })

            val oversized =
                "import sys; " +
                "sys.stdout.buffer.write(b'X' * ${MAX_EXEC_STREAM_BYTES + 1}); " +
                "sys.stdout.buffer.flush()"
            val error = assertThrows(SshTransportException::class.java) {
                runBlocking {
                    transport.exec(ShellQuote.command(listOf("python3", "-c", oversized)))
                }
            }
            assertTrue(error.message.orEmpty().contains("exceeded $MAX_EXEC_STREAM_BYTES bytes"))
            val after = runBlocking {
                transport.exec(ShellQuote.command(listOf("printf", "after-cap")))
            }
            assertEquals("after-cap", after.stdout)
        } finally {
            runBlocking { transport.close() }
        }
    }

    @Test
    fun execTimeoutClosesOnlyCommandChannel() {
        val transport = runBlocking { connect() }
        try {
            val started = System.currentTimeMillis()

            assertThrows(TimeoutCancellationException::class.java) {
                runBlocking {
                    transport.exec(ShellQuote.command(listOf("sleep", "30")))
                }
            }
            val elapsed = System.currentTimeMillis() - started

            assertTrue(elapsed >= 8_000)
            assertTrue(elapsed < 20_000)
            val result = runBlocking {
                transport.exec(ShellQuote.command(listOf("printf", "after-timeout")))
            }
            assertEquals("after-timeout", result.stdout)
        } finally {
            runBlocking { transport.close() }
        }
    }

    @Test
    fun wrongHostKeyIsRejected() {
        val original = hostKey()
        val encoded = original.encoded.copyOf()
        encoded[0] = (encoded[0] + 1).toByte()
        val wrong = PublicKey(original.type, encoded)

        val error = assertThrows(SshTransportException::class.java) {
            runBlocking {
                connect(config(hostKey = wrong)).close()
            }
        }

        assertTrue(error.message.orEmpty().contains("host key"))
    }

    @Test
    fun wrongPrivateKeyIsRejected() {
        val error = assertThrows(SshTransportException::class.java) {
            runBlocking {
                connect(config(privateKeyData = File(required("DEN_SSH_TEST_WRONG_KEY")).readText())).close()
            }
        }

        assertTrue(error.message.orEmpty().contains("authentication"))
    }

    @Test
    fun ptyLegExchangesInputAndResizeAndCloseKeepsMasterUsable() = runBlocking {
        val transport = connect()
        try {
            val command = ShellQuote.command(
                listOf("sh", "-c", "printf 'DEN_ATTACH_READY_V1:'; cat"),
            )
            val leg = transport.attach(command, SessionIdentity("integration:pty", 1, 1))
            try {
                leg.writeInput("ping\n".toByteArray())
                val received = StringBuilder()
                withTimeout(10_000) {
                    while (!received.toString().contains("ping")) {
                        received.append(leg.output.receive().toString(Charsets.UTF_8))
                    }
                }
                assertTrue(leg.resize(100, 40, 800, 600))
            } finally {
                leg.close()
            }
            while (true) {
                val closed = leg.output.receiveCatching()
                if (closed.isClosed) {
                    assertNull(closed.exceptionOrNull())
                    break
                }
            }

            val result = transport.exec(ShellQuote.command(listOf("printf", "after-close")))

            assertEquals(0, result.exitCode)
            assertEquals("after-close", result.stdout)
        } finally {
            transport.close()
        }
    }

    @Test
    fun sessionAttachLegExchangesInputWithoutReadyMarker() = runBlocking {
        val transport = connect()
        try {
            val command = ShellQuote.command(
                listOf("sh", "-c", "printf 'raw-picker-ready'; cat"),
            )
            val leg = transport.attachSession(command, SessionIdentity("integration:picker", 1, 1))
            try {
                withTimeout(10_000) {
                    leg.awaitReady()
                }
                val received = StringBuilder()
                withTimeout(10_000) {
                    while (!received.toString().contains("raw-picker-ready")) {
                        received.append(leg.output.receive().toString(Charsets.UTF_8))
                    }
                }
                leg.writeInput("picker-input\n".toByteArray())
                withTimeout(10_000) {
                    while (!received.toString().contains("picker-input")) {
                        received.append(leg.output.receive().toString(Charsets.UTF_8))
                    }
                }
                assertTrue(leg.resize(90, 35, 720, 560))
            } finally {
                leg.close()
            }
            val closedLeg = transport.attachSession(
                ShellQuote.command(listOf("sh", "-c", "exit 1")),
                SessionIdentity("integration:picker-eof", 1, 1),
            )
            val readyError = try {
                withTimeout(10_000) {
                    closedLeg.awaitReady()
                }
                null
            } catch (error: Throwable) {
                error
            }
            assertTrue(readyError is SshTransportException)
            assertTrue(readyError?.message.orEmpty().contains("before initial output"))
            closedLeg.close()
            val result = transport.exec(ShellQuote.command(listOf("printf", "after-picker-close")))
            assertEquals(0, result.exitCode)
            assertEquals("after-picker-close", result.stdout)
        } finally {
            transport.close()
        }
    }

    @Test
    fun readyThenRemoteExitClosesLegExceptionallyAndKeepsMasterUsable() {
        val transport = runBlocking { connect() }
        try {
            val script =
                "printf '%s' 'DEN_ATTACH_READY_V1:'; " +
                "printf 'den: exec failed\\n' >&2; exit 1"
            val command = ShellQuote.command(listOf("sh", "-c", script))
            val leg = runBlocking {
                transport.attach(command, SessionIdentity("integration:eof", 1, 1))
            }
            try {
                val error = assertThrows(SshTransportException::class.java) {
                    runBlocking {
                        withTimeout(10_000) {
                            while (true) {
                                leg.output.receive()
                            }
                        }
                    }
                }

                assertTrue(error.message.orEmpty().contains("closed unexpectedly"))
                val result = runBlocking {
                    transport.exec(ShellQuote.command(listOf("printf", "after-eof")))
                }
                assertEquals("after-eof", result.stdout)
            } finally {
                runBlocking { leg.close() }
            }
        } finally {
            runBlocking { transport.close() }
        }
    }

    @Test
    fun claimedByOtherCrossesRealPtyAndKeepsMasterUsable() {
        val transport = runBlocking { connect() }
        try {
            val marker = AttachHandshake.ERROR_PREFIX +
                "{\"code\":\"claimed-by-other\",\"message\":\"claimed by another screen\"}"
            val script = "printf '%s\\n' ${ShellQuote.command(listOf(marker))}; exit 1"
            val command = ShellQuote.command(listOf("sh", "-c", script))

            val error = assertThrows(ClaimedByOtherException::class.java) {
                runBlocking {
                    withTimeout(20_000) {
                        transport.attach(command, SessionIdentity("integration:claimed", 1, 1))
                    }
                }
            }

            assertEquals("claimed by another screen", error.message)
            val result = runBlocking {
                transport.exec(ShellQuote.command(listOf("printf", "after-claimed")))
            }
            assertEquals("after-claimed", result.stdout)
        } finally {
            runBlocking { transport.close() }
        }
    }

    @Test
    fun remoteForwardingDeliversBinaryPayloadsInBothDirections() = runBlocking {
        val transport = connect()
        try {
            assertForwardingPayload(transport, 300)
            assertForwardingPayload(transport, 500)
        } finally {
            transport.close()
        }
    }

    private suspend fun assertForwardingPayload(transport: CbsshWorkspaceTransport, size: Int) {
        val request = ByteArray(size) { index -> (index * 37 + 3).toByte() }
        val response = ByteArray(size) { index -> (index * 73 + 11).toByte() }
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val localResult = CompletableFuture<String>()
        val worker = thread(isDaemon = true) {
            try {
                server.accept().use { socket ->
                    val received = socket.getInputStream().readExactly(size)
                    socket.getOutputStream().write(response)
                    socket.getOutputStream().flush()
                    localResult.complete(received.sha256())
                }
            } catch (error: Throwable) {
                localResult.completeExceptionally(error)
            }
        }
        var forward: PortForwarder? = null
        try {
            forward = transport.remotePortForward(
                "127.0.0.1",
                0,
                "127.0.0.1",
                server.localPort,
            )
            val script =
                "import hashlib,socket; " +
                "p=bytes.fromhex('${request.hex()}'); " +
                "s=socket.create_connection(('127.0.0.1',${forward.boundPort}),10); " +
                "s.sendall(p); r=bytearray(); " +
                "exec('while len(r)<len(p):\\n" +
                " c=s.recv(len(p)-len(r))\\n" +
                " if not c: raise RuntimeError(\"eof\")\\n" +
                " r.extend(c)'); " +
                "print(hashlib.sha256(r).hexdigest())"
            val result = transport.exec(ShellQuote.command(listOf("python3", "-c", script)))

            assertEquals(0, result.exitCode)
            assertEquals(response.sha256(), result.stdout.trim())
            assertEquals(request.sha256(), localResult.get(10, TimeUnit.SECONDS))
        } finally {
            forward?.stop()
            server.close()
            worker.join(1000)
        }
    }

    @Test
    fun routeBridgeExchangesBinaryUnixDataAndHalfCloses() = runBlocking {
        val transport = connect()
        val route = ViewerRoute(
            "${required("DEN_SSH_TEST_RUNTIME")}/android-raw-${System.nanoTime()}.sock",
            "android-test",
        )
        var bridge: CbsshRouteBridge? = null
        try {
            val active = transport.routeBridge(routeCommandPrefix() + DenCommand.routeBridge(route))
            bridge = active
            withTimeout(30_000) {
                assertTrue(routeIo { RouteBridgeCodec.readMagic(active.input) })
                routeIo { RouteBridgeCodec.writeMagic(active.output) }
                val script = """
                    import hashlib,socket,sys
                    s=socket.socket(socket.AF_UNIX,socket.SOCK_STREAM)
                    s.settimeout(10)
                    s.connect(sys.argv[1])
                    s.sendall(b'{"op":"close","workspace":"android-contract-one"}\n')
                    r=bytearray()
                    while True:
                        c=s.recv(65536)
                        if not c: break
                        r.extend(c)
                    print(hashlib.sha256(r).hexdigest())
                    print(len(r))
                """.trimIndent()
                val client = async {
                    transport.exec(ShellQuote.command(listOf("python3", "-c", script, route.path)))
                }
                val opened = checkNotNull(routeIo { RouteBridgeCodec.readFrame(active.input) })
                assertEquals(FrameType.OPEN, opened.type)
                val id = opened.connectionId
                val request = ByteArrayOutputStream()
                var complete = false
                while (!complete) {
                    val frame = checkNotNull(routeIo { RouteBridgeCodec.readFrame(active.input) })
                    assertEquals(FrameType.DATA, frame.type)
                    assertEquals(id, frame.connectionId)
                    request.write(frame.payload)
                    complete = frame.payload.last() == '\n'.code.toByte()
                }
                assertEquals(
                    "{\"op\":\"close\",\"workspace\":\"android-contract-one\"}\n",
                    String(request.toByteArray(), Charsets.UTF_8),
                )

                val reply = ByteArray(3_000_000) { index -> (index * 31 + 7).toByte() }
                routeIo {
                    var offset = 0
                    while (offset < reply.size) {
                        val end = minOf(offset + RouteBridgeCodec.MAX_DATA_BYTES, reply.size)
                        RouteBridgeCodec.writeFrame(
                            active.output,
                            Frame.data(id, reply.copyOfRange(offset, end)),
                        )
                        offset = end
                    }
                    RouteBridgeCodec.writeFrame(active.output, Frame.close(id))
                }
                val closed = checkNotNull(routeIo { RouteBridgeCodec.readFrame(active.input) })
                assertEquals(FrameType.CLOSE, closed.type)
                assertEquals(id, closed.connectionId)
                val result = client.await()
                assertEquals(0, result.exitCode)
                assertEquals(
                    listOf(reply.sha256(), reply.size.toString()),
                    result.stdout.trim().lines(),
                )
                assertTrue(result.stderr.isEmpty())

                active.output.close()
                assertEquals(0, active.awaitExit())
                assertTrue(active.stderrText().isEmpty())
            }
        } finally {
            bridge?.close()
            try {
                transport.exec(ShellQuote.command(listOf("rm", "-f", route.path)))
            } catch (_: Throwable) {
            }
            transport.close()
        }
    }

    @Test
    fun routeBridgeRemoteExitDrainsTailAndReturnsStatus() = runBlocking {
        val transport = connect()
        var bridge: CbsshRouteBridge? = null
        try {
            val active = transport.routeBridge(
                ShellQuote.command(
                    listOf(
                        "python3",
                        "-c",
                        "import sys; " +
                            "sys.stdout.buffer.write(bytes((i*31+7)%256 for i in range(3000000))); " +
                            "sys.stdout.buffer.flush(); " +
                            "sys.stderr.buffer.write(b'E'*32768); sys.stderr.buffer.flush(); " +
                            "sys.exit(7)",
                    ),
                ),
            )
            bridge = active
            withTimeout(30_000) {
                val received = async {
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    delay(100)
                    while (true) {
                        val count = routeIo { active.input.read(buffer) }
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        delay(2)
                    }
                    output.toByteArray()
                }
                val status = async { active.awaitExit() }
                assertEquals(7, status.await())
                val expected = ByteArray(3_000_000) { index -> (index * 31 + 7).toByte() }
                val actual = received.await()
                assertEquals(expected.size, actual.size)
                assertTrue(expected.contentEquals(actual))
                val stderr = active.stderrText()
                assertEquals(16 * 1024, stderr.toByteArray().size)
                assertTrue(stderr.all { it == 'E' })
            }
        } finally {
            bridge?.close()
            transport.close()
        }
    }

    @Test
    fun routeClientEndpointHandlesRealDenRequestAndCleanEof() = runBlocking {
        val transport = connect()
        val route = ViewerRoute(
            "${required("DEN_SSH_TEST_RUNTIME")}/android-endpoint-${System.nanoTime()}.sock",
            "android-test",
        )
        var bridge: CbsshRouteBridge? = null
        val seen = CompletableDeferred<JsonObject>()
        val endpoint = RouteClientEndpoint { request ->
            seen.complete(request)
            buildJsonObject { put("ok", buildJsonObject {}) }
        }
        try {
            val active = transport.routeBridge(routeCommandPrefix() + DenCommand.routeBridge(route))
            bridge = active
            withTimeout(30_000) {
                val running = async { endpoint.run(active.input, active.output) }
                val script = """
                    import socket,sys
                    s=socket.socket(socket.AF_UNIX,socket.SOCK_STREAM)
                    s.settimeout(10)
                    s.connect(sys.argv[1])
                    s.sendall(b'{"op":"close","workspace":"android-contract-one"}\n')
                    s.shutdown(socket.SHUT_WR)
                    r=bytearray()
                    while True:
                        c=s.recv(65536)
                        if not c: break
                        r.extend(c)
                    sys.stdout.buffer.write(r)
                    sys.stdout.buffer.flush()
                    s.close()
                """.trimIndent()
                val client = async {
                    transport.exec(ShellQuote.command(listOf("python3", "-c", script, route.path)))
                }
                val result = client.await()
                assertEquals(0, result.exitCode)
                assertEquals("{\"ok\":{}}", result.stdout.trim())
                assertTrue(result.stderr.isEmpty())
                val request = seen.await()
                assertEquals("close", (request.getValue("op") as JsonPrimitive).content)
                assertEquals(
                    "android-contract-one",
                    (request.getValue("workspace") as JsonPrimitive).content,
                )

                active.output.close()
                running.await()
                assertEquals(0, active.awaitExit())
                assertTrue(active.stderrText().isEmpty())
            }
        } finally {
            endpoint.close()
            bridge?.close()
            try {
                transport.exec(ShellQuote.command(listOf("rm", "-f", route.path)))
            } catch (_: Throwable) {
            }
            transport.close()
        }
    }

    @Test
    fun routeClientEndpointHandlesSimultaneousRealRequestsAndOrderedReplies() = runBlocking {
        val transport = connect()
        val route = ViewerRoute(
            "${required("DEN_SSH_TEST_RUNTIME")}/android-multi-${System.nanoTime()}.sock",
            "android-test",
        )
        var bridge: CbsshRouteBridge? = null
        val started = AtomicInteger(0)
        val bothStarted = CompletableDeferred<Unit>()
        val seen = ConcurrentHashMap<String, JsonObject>()
        val endpoint = RouteClientEndpoint { request ->
            val workspace = (request.getValue("workspace") as JsonPrimitive).content
            seen[workspace] = request
            if (started.incrementAndGet() == 2) bothStarted.complete(Unit)
            withTimeout(5_000) { bothStarted.await() }
            val size = if (workspace == "one") 200_000 else 300_000
            buildJsonObject {
                put("ok", buildJsonObject {
                    put("workspace", workspace)
                    put("data", "x".repeat(size))
                })
            }
        }
        try {
            val active = transport.routeBridge(routeCommandPrefix() + DenCommand.routeBridge(route))
            bridge = active
            withTimeout(30_000) {
                val running = async { endpoint.run(active.input, active.output) }
                val script = """
                    import json,socket,sys
                    s=socket.socket(socket.AF_UNIX,socket.SOCK_STREAM)
                    s.settimeout(10)
                    s.connect(sys.argv[1])
                    request=json.dumps({"op":"close","workspace":sys.argv[2]},separators=(",",":")).encode()+b"\n"
                    s.sendall(request)
                    s.shutdown(socket.SHUT_WR)
                    data=bytearray()
                    while True:
                        chunk=s.recv(65536)
                        if not chunk: break
                        data.extend(chunk)
                    reply=json.loads(data)
                    expected=int(sys.argv[3])
                    assert reply["ok"]["workspace"]==sys.argv[2]
                    assert reply["ok"]["data"]=="x"*expected
                    print(len(reply["ok"]["data"]))
                    s.close()
                """.trimIndent()
                val first = async {
                    transport.exec(
                        ShellQuote.command(
                            listOf("python3", "-c", script, route.path, "one", "200000"),
                        ),
                    )
                }
                val second = async {
                    transport.exec(
                        ShellQuote.command(
                            listOf("python3", "-c", script, route.path, "two", "300000"),
                        ),
                    )
                }
                val results = listOf(first.await(), second.await())
                assertEquals(listOf(0, 0), results.map { it.exitCode })
                assertEquals(listOf("200000", "300000"), results.map { it.stdout.trim() })
                assertTrue(results.all { it.stderr.isEmpty() })
                assertEquals(setOf("one", "two"), seen.keys)
                assertEquals(2, started.get())

                active.output.close()
                running.await()
                assertEquals(0, active.awaitExit())
                assertTrue(active.stderrText().isEmpty())
            }
        } finally {
            endpoint.close()
            bridge?.close()
            try {
                transport.exec(ShellQuote.command(listOf("rm", "-f", route.path)))
            } catch (_: Throwable) {
            }
            transport.close()
        }
    }

    private suspend fun <T> routeIo(block: () -> T): T {
        return runInterruptible(Dispatchers.IO) { block() }
    }

    private fun routeCommandPrefix(): String {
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

    private suspend fun connect(config: DenSshConfig = config()): CbsshWorkspaceTransport {
        return CbsshWorkspaceTransport.connect(config)
    }

    private fun config(
        hostKey: PublicKey = hostKey(),
        privateKeyData: String = File(required("DEN_SSH_TEST_KEY")).readText(),
    ): DenSshConfig {
        return DenSshConfig(
            host = required("DEN_SSH_TEST_HOST"),
            username = required("DEN_SSH_TEST_USERNAME"),
            privateKeyData = privateKeyData,
            hostKey = hostKey,
            port = System.getenv("DEN_SSH_TEST_PORT")?.toInt() ?: 22,
            passphrase = System.getenv("DEN_SSH_TEST_PASSPHRASE")?.takeIf { it.isNotEmpty() },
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

private fun java.io.InputStream.readExactly(size: Int): ByteArray {
    val result = ByteArray(size)
    var offset = 0
    while (offset < size) {
        val count = read(result, offset, size - offset)
        if (count < 0) throw IllegalStateException("unexpected EOF at $offset of $size")
        offset += count
    }
    return result
}

private fun ByteArray.sha256(): String {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(this))
}

private fun ByteArray.hex(): String = HexFormat.of().formatHex(this)
