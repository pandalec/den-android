package de.pandale.den.android.core

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteClientEndpointTest {
    @Test(timeout = 10_000)
    fun handshakeAndFramesFlushThroughPipes() = runBlocking {
        withTimeout(5_000) {
            withEndpoint({ request -> okReply(request) }) { fixture, _ ->
                fixture.writeMagic()
                assertTrue(fixture.readMagic())
                assertEquals(1, fixture.flushCount())

                fixture.writeFrame(Frame.open(CONNECTION_ID))
                fixture.writeFrame(
                    Frame.data(CONNECTION_ID, jsonLine("""{"op":"ping"}""")),
                )
                val reply = fixture.readReply(CONNECTION_ID)
                assertEquals("ping", reply.objectField("ok").stringField("op"))
                assertEquals(2, fixture.flushCount())
            }
        }
    }

    @Test(timeout = 10_000)
    fun repeatedRequestsAreSequentialOnOneConnection() = runBlocking {
        withTimeout(5_000) {
            val calls = AtomicInteger()
            withEndpoint({ request ->
                val call = calls.incrementAndGet()
                delay(20)
                buildJsonObject {
                    put("ok", buildJsonObject {
                        put("call", call)
                        put("request", request)
                    })
                }
            }) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(CONNECTION_ID))
                fixture.writeFrame(
                    Frame.data(CONNECTION_ID, jsonLine("""{"op":"first"}""")),
                )
                fixture.writeFrame(
                    Frame.data(CONNECTION_ID, jsonLine("""{"op":"second"}""")),
                )

                val first = fixture.readReply(CONNECTION_ID).objectField("ok")
                val second = fixture.readReply(CONNECTION_ID).objectField("ok")
                assertEquals(1, first.intField("call"))
                assertEquals("first", first.objectField("request").stringField("op"))
                assertEquals(2, second.intField("call"))
                assertEquals("second", second.objectField("request").stringField("op"))
                assertEquals(2, calls.get())
                fixture.closeConnection(CONNECTION_ID)
            }
        }
    }

    @Test(timeout = 10_000)
    fun fragmentedRequestIsReassembled() = runBlocking {
        withTimeout(5_000) {
            withEndpoint({ request -> okReply(request) }) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(CONNECTION_ID))
                val request = jsonLine("""{"op":"focus-tab","session":"session-one"}""")
                val cuts = intArrayOf(1, 7, 19, request.size)
                var start = 0
                for (end in cuts) {
                    fixture.writeFrame(
                        Frame.data(CONNECTION_ID, request.copyOfRange(start, end)),
                    )
                    start = end
                }

                val reply = fixture.readReply(CONNECTION_ID).objectField("ok")
                assertEquals("focus-tab", reply.stringField("op"))
                assertEquals("session-one", reply.stringField("session"))
                fixture.closeConnection(CONNECTION_ID)
            }
        }
    }

    @Test(timeout = 10_000)
    fun largeReplyIsFragmentedBeforeOrderedClose() = runBlocking {
        withTimeout(5_000) {
            val large = "x".repeat(140_000)
            withEndpoint({ _ ->
                buildJsonObject {
                    put("ok", buildJsonObject {
                        put("data", large)
                    })
                }
            }) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(CONNECTION_ID))
                fixture.writeFrame(
                    Frame.data(CONNECTION_ID, jsonLine("""{"op":"large"}""")),
                )
                fixture.writeFrame(Frame.close(CONNECTION_ID))

                val received = ByteArrayOutputStream()
                var dataFrames = 0
                var closed = false
                while (!closed) {
                    val frame = fixture.readFrame()
                    assertEquals(CONNECTION_ID, frame.connectionId)
                    when (frame.type) {
                        FrameType.DATA -> {
                            dataFrames += 1
                            assertTrue(frame.payload.size <= RouteBridgeCodec.MAX_DATA_BYTES)
                            received.write(frame.payload)
                        }

                        FrameType.CLOSE -> {
                            assertEquals(Frame.close(CONNECTION_ID), frame)
                            closed = true
                        }

                        else -> throw AssertionError("unexpected frame $frame")
                    }
                }

                assertTrue(dataFrames >= 3)
                val text = String(received.toByteArray(), StandardCharsets.UTF_8)
                assertTrue(text.endsWith("\n"))
                val reply = Json.parseToJsonElement(text.removeSuffix("\n")) as JsonObject
                assertEquals(large, reply.objectField("ok").stringField("data"))
            }
        }
    }

    @Test(timeout = 10_000)
    fun malformedJsonGetsIoErrorAndConnectionSurvives() = runBlocking {
        withTimeout(5_000) {
            val calls = AtomicInteger()
            withEndpoint({ request ->
                calls.incrementAndGet()
                okReply(request)
            }) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(CONNECTION_ID))
                fixture.writeFrame(
                    Frame.data(CONNECTION_ID, jsonLine("{not-json}")),
                )
                val error = fixture.readReply(CONNECTION_ID).objectField("err")
                assertEquals("io", error.stringField("code"))
                assertTrue(error.stringField("message").isNotEmpty())

                fixture.writeFrame(
                    Frame.data(CONNECTION_ID, jsonLine("""{"op":"valid"}""")),
                )
                val reply = fixture.readReply(CONNECTION_ID).objectField("ok")
                assertEquals("valid", reply.stringField("op"))
                assertEquals(1, calls.get())
                fixture.closeConnection(CONNECTION_ID)
            }
        }
    }

    @Test(timeout = 10_000)
    fun simultaneousSecondOpenIsRejected() = runBlocking {
        withTimeout(5_000) {
            withEndpoint({ request -> okReply(request) }) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(CONNECTION_ID))
                fixture.writeFrame(Frame.open(SECOND_CONNECTION_ID))

                val rejection = fixture.readFrame()
                assertEquals(FrameType.ERROR, rejection.type)
                assertEquals(SECOND_CONNECTION_ID, rejection.connectionId)
                assertTrue(
                    String(rejection.payload, StandardCharsets.UTF_8).contains("already open"),
                )

                fixture.writeFrame(
                    Frame.data(CONNECTION_ID, jsonLine("""{"op":"still-open"}""")),
                )
                val reply = fixture.readReply(CONNECTION_ID).objectField("ok")
                assertEquals("still-open", reply.stringField("op"))
                fixture.closeConnection(CONNECTION_ID)
            }
        }
    }

    @Test(timeout = 10_000)
    fun unknownIdGetsErrorWithoutKillingStream() = runBlocking {
        withTimeout(5_000) {
            withEndpoint({ request -> okReply(request) }) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.data(UNKNOWN_CONNECTION_ID, byteArrayOf(1)))
                val rejection = fixture.readFrame()
                assertEquals(FrameType.ERROR, rejection.type)
                assertEquals(UNKNOWN_CONNECTION_ID, rejection.connectionId)

                fixture.writeFrame(Frame.open(CONNECTION_ID))
                fixture.writeFrame(
                    Frame.data(CONNECTION_ID, jsonLine("""{"op":"after-error"}""")),
                )
                val reply = fixture.readReply(CONNECTION_ID).objectField("ok")
                assertEquals("after-error", reply.stringField("op"))
                fixture.closeConnection(CONNECTION_ID)
            }
        }
    }

    @Test(timeout = 10_000)
    fun hostHalfCloseFinishesFinalReplyBeforeClose() = runBlocking {
        withTimeout(5_000) {
            val seen = CompletableDeferred<JsonObject>()
            withEndpoint({ request ->
                seen.complete(request)
                okReply(request)
            }) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(CONNECTION_ID))
                val request = """{"op":"close","workspace":"workspace-one"}"""
                fixture.writeFrame(
                    Frame.data(CONNECTION_ID, request.toByteArray(StandardCharsets.UTF_8)),
                )
                fixture.writeFrame(Frame.close(CONNECTION_ID))

                val reply = fixture.readReply(CONNECTION_ID).objectField("ok")
                assertEquals("close", reply.stringField("op"))
                assertEquals(Frame.close(CONNECTION_ID), fixture.readFrame())
                assertEquals("workspace-one", seen.await().stringField("workspace"))
            }
        }
    }

    @Test(timeout = 10_000)
    fun explicitCloseCancelsHandlerAndRun() = runBlocking {
        withTimeout(5_000) {
            val started = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            withEndpoint({ _ ->
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            }) { fixture, running ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(CONNECTION_ID))
                fixture.writeFrame(
                    Frame.data(CONNECTION_ID, jsonLine("""{"op":"wait"}""")),
                )
                started.await()

                fixture.endpoint.close()
                running.await()
                cancelled.await()
                assertTrue(running.isCompleted)
                assertFalse(running.isCancelled)
            }
        }
    }

    @Test(timeout = 20_000)
    fun exactRequestLineCapIsAccepted() = runBlocking {
        withTimeout(15_000) {
            val max = 24 * 1024 * 1024
            val prefix = "{\"op\":\"pad\",\"data\":\"".toByteArray(StandardCharsets.UTF_8)
            val suffix = "\"}\n".toByteArray(StandardCharsets.UTF_8)
            val request = ByteArray(max + 1) { 'x'.code.toByte() }
            prefix.copyInto(request)
            suffix.copyInto(request, request.size - suffix.size)
            val expectedDataBytes = max - prefix.size - suffix.size + 1
            withEndpoint({ request ->
                buildJsonObject {
                    put("ok", buildJsonObject {
                        put("bytes", request.stringField("data").length)
                    })
                }
            }) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(CONNECTION_ID))
                fixture.writePayload(CONNECTION_ID, request)
                val reply = fixture.readReply(CONNECTION_ID).objectField("ok")
                assertEquals(expectedDataBytes, reply.intField("bytes"))
                fixture.closeConnection(CONNECTION_ID)
            }
        }
    }

    @Test(timeout = 20_000)
    fun requestLineOneByteOverCapIsRejected() = runBlocking {
        withTimeout(15_000) {
            val request = ByteArray(24 * 1024 * 1024 + 1) { 1 }
            withEndpoint({ request -> okReply(request) }) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(CONNECTION_ID))
                fixture.writePayload(CONNECTION_ID, request)
                val rejection = fixture.readFrame()
                assertEquals(FrameType.ERROR, rejection.type)
                assertEquals(CONNECTION_ID, rejection.connectionId)
                assertTrue(
                    String(rejection.payload, StandardCharsets.UTF_8).contains("24 MiB"),
                )
            }
        }
    }

    @Test(timeout = 10_000)
    fun invalidMagicAndFrameFramingAreStreamFatal() = runBlocking {
        withTimeout(5_000) {
            withEndpoint({ request -> okReply(request) }) { fixture, running ->
                assertTrue(fixture.readMagic())
                fixture.writeRaw("DENRTE02".toByteArray(StandardCharsets.US_ASCII))
                val failure = try {
                    running.await()
                    null
                } catch (error: Throwable) {
                    error
                }
                assertTrue(failure is RouteBridgeException)
                assertEquals("route bridge magic mismatch", failure?.message)
            }

            withEndpoint({ request -> okReply(request) }) { fixture, running ->
                fixture.handshake()
                fixture.writeRaw(byteArrayOf(99, 0, 0, 0, 7, 0, 0, 0, 0))
                val failure = try {
                    running.await()
                    null
                } catch (error: Throwable) {
                    error
                }
                assertTrue(failure is RouteBridgeException)
                assertEquals("unknown frame type 99", failure?.message)
            }
        }
    }
}

private class EndpointFixture(
    handler: suspend (JsonObject) -> JsonObject,
) : Closeable {
    val endpoint = RouteClientEndpoint(handler)
    private val endpointInput = PipedInputStream(PIPE_BYTES)
    private val hostOutput = PipedOutputStream(endpointInput)
    private val hostInput = PipedInputStream(PIPE_BYTES)
    private val endpointPipeOutput = PipedOutputStream(hostInput)
    private val trackedOutput = EndpointFlushTrackingOutputStream(
        BufferedOutputStream(endpointPipeOutput, BUFFER_BYTES),
    )
    private val endpointOutput: OutputStream = trackedOutput

    fun start(scope: CoroutineScope): Deferred<Unit> {
        return scope.async { endpoint.run(endpointInput, endpointOutput) }
    }

    fun flushCount(): Int = trackedOutput.flushes.get()

    suspend fun handshake() {
        writeMagic()
        assertTrue(readMagic())
    }

    suspend fun writeMagic() {
        io { RouteBridgeCodec.writeMagic(hostOutput) }
    }

    suspend fun readMagic(): Boolean {
        return io { RouteBridgeCodec.readMagic(hostInput) }
    }

    suspend fun writeRaw(bytes: ByteArray) {
        io {
            hostOutput.write(bytes)
            hostOutput.flush()
        }
    }

    suspend fun writeFrame(frame: Frame) {
        io { RouteBridgeCodec.writeFrame(hostOutput, frame) }
    }

    suspend fun writePayload(connectionId: Long, payload: ByteArray) {
        var offset = 0
        while (offset < payload.size) {
            val end = minOf(offset + RouteBridgeCodec.MAX_DATA_BYTES, payload.size)
            writeFrame(Frame.data(connectionId, payload.copyOfRange(offset, end)))
            offset = end
        }
    }

    suspend fun readFrame(): Frame {
        return checkNotNull(io { RouteBridgeCodec.readFrame(hostInput) })
    }

    suspend fun readReply(connectionId: Long): JsonObject {
        val received = ByteArrayOutputStream()
        while (true) {
            val frame = readFrame()
            assertEquals(connectionId, frame.connectionId)
            if (frame.type != FrameType.DATA) {
                throw AssertionError("unexpected reply frame $frame")
            }
            received.write(frame.payload)
            if (frame.payload.last() == LF_BYTE) {
                val text = String(received.toByteArray(), StandardCharsets.UTF_8)
                return Json.parseToJsonElement(text.removeSuffix("\n")) as JsonObject
            }
        }
    }

    suspend fun closeConnection(connectionId: Long) {
        writeFrame(Frame.close(connectionId))
        assertEquals(Frame.close(connectionId), readFrame())
    }

    override fun close() {
        endpoint.close()
        closeQuietly(hostOutput)
        closeQuietly(hostInput)
        closeQuietly(endpointInput)
        closeQuietly(endpointOutput)
    }

    private suspend fun <T> io(block: () -> T): T {
        return runInterruptible(Dispatchers.IO) { block() }
    }
}

private class EndpointFlushTrackingOutputStream(
    private val delegate: OutputStream,
) : OutputStream() {
    val flushes = AtomicInteger()

    override fun write(value: Int) {
        delegate.write(value)
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        delegate.write(buffer, offset, length)
    }

    override fun flush() {
        flushes.incrementAndGet()
        delegate.flush()
    }

    override fun close() {
        delegate.close()
    }
}

private suspend fun withEndpoint(
    handler: suspend (JsonObject) -> JsonObject,
    block: suspend (EndpointFixture, Deferred<Unit>) -> Unit,
): Unit = supervisorScope {
    val fixture = EndpointFixture(handler)
    val running = fixture.start(this)
    try {
        block(fixture, running)
    } finally {
        withContext(NonCancellable) {
            fixture.close()
            withTimeout(2_000) { running.join() }
        }
    }
}

private fun okReply(request: JsonObject): JsonObject {
    return buildJsonObject { put("ok", request) }
}

private fun jsonLine(text: String): ByteArray {
    return (text + "\n").toByteArray(StandardCharsets.UTF_8)
}

private fun JsonObject.objectField(key: String): JsonObject {
    return getValue(key) as JsonObject
}

private fun JsonObject.stringField(key: String): String {
    return (getValue(key) as JsonPrimitive).content
}

private fun JsonObject.intField(key: String): Int {
    return stringField(key).toInt()
}

private fun closeQuietly(resource: Closeable?) {
    try {
        resource?.close()
    } catch (_: Throwable) {
    }
}

private const val CONNECTION_ID = 7L
private const val SECOND_CONNECTION_ID = 8L
private const val UNKNOWN_CONNECTION_ID = 99L
private const val PIPE_BYTES = 65_536
private const val BUFFER_BYTES = 1024
private const val LF_BYTE: Byte = 10
