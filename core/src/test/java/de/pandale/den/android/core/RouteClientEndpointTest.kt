package de.pandale.den.android.core

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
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
    fun duplicateOpenIsConnectionLocalError() = runBlocking {
        withTimeout(5_000) {
            withEndpoint({ request -> okReply(request) }) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(CONNECTION_ID))
                fixture.writeFrame(Frame.open(CONNECTION_ID))

                val rejection = fixture.readFrame()
                assertEquals(FrameType.ERROR, rejection.type)
                assertEquals(CONNECTION_ID, rejection.connectionId)
                assertTrue(
                    String(rejection.payload, StandardCharsets.UTF_8).contains("already open"),
                )

                fixture.writeFrame(Frame.open(SECOND_CONNECTION_ID))
                fixture.writeFrame(
                    Frame.data(SECOND_CONNECTION_ID, jsonLine("""{"op":"still-open"}""")),
                )
                val reply = fixture.readReply(SECOND_CONNECTION_ID).objectField("ok")
                assertEquals("still-open", reply.stringField("op"))
                fixture.closeConnection(SECOND_CONNECTION_ID)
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

    @Test(timeout = 10_000)
    fun twoConnectionsFragmentedRequestsAndLargeRepliesStaySeparate() = runBlocking {
        withTimeout(5_000) {
            withEndpoint({ request ->
                val op = request.stringField("op")
                val fill = if (op == "seven") "7" else "8"
                buildJsonObject {
                    put("ok", buildJsonObject {
                        put("op", op)
                        put("data", fill.repeat(100_000))
                    })
                }
            }) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(CONNECTION_ID))
                fixture.writeFrame(Frame.open(SECOND_CONNECTION_ID))
                val requestSeven = jsonLine("""{"op":"seven"}""")
                val requestEight = jsonLine("""{"op":"eight"}""")
                fixture.writeFrame(Frame.data(CONNECTION_ID, requestSeven.copyOfRange(0, 5)))
                fixture.writeFrame(Frame.data(SECOND_CONNECTION_ID, requestEight.copyOfRange(0, 4)))
                fixture.writeFrame(
                    Frame.data(CONNECTION_ID, requestSeven.copyOfRange(5, requestSeven.size)),
                )
                fixture.writeFrame(
                    Frame.data(SECOND_CONNECTION_ID, requestEight.copyOfRange(4, requestEight.size)),
                )

                val buffers = HashMap<Long, ByteArrayOutputStream>()
                val replies = HashMap<Long, JsonObject>()
                while (replies.size < 2) {
                    val frame = fixture.readFrame()
                    assertEquals(FrameType.DATA, frame.type)
                    assertTrue(frame.payload.size <= RouteBridgeCodec.MAX_DATA_BYTES)
                    val buffer = buffers.getOrPut(frame.connectionId) { ByteArrayOutputStream() }
                    buffer.write(frame.payload)
                    if (frame.payload.last() == LF_BYTE) {
                        val text = String(buffer.toByteArray(), StandardCharsets.UTF_8)
                        replies[frame.connectionId] =
                            Json.parseToJsonElement(text.removeSuffix("\n")) as JsonObject
                    }
                }

                val seven = replies.getValue(CONNECTION_ID).objectField("ok")
                assertEquals("seven", seven.stringField("op"))
                assertEquals("7".repeat(100_000), seven.stringField("data"))
                val eight = replies.getValue(SECOND_CONNECTION_ID).objectField("ok")
                assertEquals("eight", eight.stringField("op"))
                assertEquals("8".repeat(100_000), eight.stringField("data"))
                fixture.closeConnection(CONNECTION_ID)
                fixture.closeConnection(SECOND_CONNECTION_ID)
            }
        }
    }

    @Test(timeout = 10_000)
    fun suspendedHandlerOnOneConnectionDoesNotBlockOther() = runBlocking {
        withTimeout(5_000) {
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            withEndpoint({ request ->
                if (request.stringField("op") == "block") {
                    started.complete(Unit)
                    release.await()
                }
                okReply(request)
            }) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(CONNECTION_ID))
                fixture.writeFrame(Frame.open(SECOND_CONNECTION_ID))
                fixture.writeFrame(
                    Frame.data(CONNECTION_ID, jsonLine("""{"op":"block"}""")),
                )
                started.await()
                fixture.writeFrame(
                    Frame.data(SECOND_CONNECTION_ID, jsonLine("""{"op":"fast"}""")),
                )
                val fast = fixture.readReply(SECOND_CONNECTION_ID).objectField("ok")
                assertEquals("fast", fast.stringField("op"))
                release.complete(Unit)
                val blocked = fixture.readReply(CONNECTION_ID).objectField("ok")
                assertEquals("block", blocked.stringField("op"))
                fixture.closeConnection(CONNECTION_ID)
                fixture.closeConnection(SECOND_CONNECTION_ID)
            }
        }
    }

    @Test(timeout = 10_000)
    fun connectionCapRejectsSixtyFifthAndFreedSlotIsReusable() = runBlocking {
        withTimeout(5_000) {
            withEndpoint({ request -> okReply(request) }) { fixture, _ ->
                fixture.handshake()
                for (id in 1L..64L) {
                    fixture.writeFrame(Frame.open(id))
                }
                fixture.writeFrame(Frame.open(65L))
                val rejection = fixture.readFrame()
                assertEquals(FrameType.ERROR, rejection.type)
                assertEquals(65L, rejection.connectionId)
                assertTrue(
                    String(rejection.payload, StandardCharsets.UTF_8).contains("too many"),
                )

                fixture.writeFrame(Frame.data(1L, jsonLine("""{"op":"first"}""")))
                val first = fixture.readReply(1L).objectField("ok")
                assertEquals("first", first.stringField("op"))

                fixture.closeConnection(1L)
                fixture.writeFrame(Frame.open(65L))
                fixture.writeFrame(Frame.data(65L, jsonLine("""{"op":"sixty-fifth"}""")))
                val reply = fixture.readReply(65L).objectField("ok")
                assertEquals("sixty-fifth", reply.stringField("op"))
                fixture.closeConnection(65L)
            }
        }
    }

    @Test(timeout = 10_000)
    fun lateDataAfterRetirementIsIgnored() = runBlocking {
        withTimeout(5_000) {
            withEndpoint({ request -> okReply(request) }) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(CONNECTION_ID))
                fixture.writeFrame(
                    Frame.data(CONNECTION_ID, jsonLine("""{"op":"first"}""")),
                )
                val first = fixture.readReply(CONNECTION_ID).objectField("ok")
                assertEquals("first", first.stringField("op"))
                fixture.closeConnection(CONNECTION_ID)

                fixture.writeFrame(
                    Frame.data(CONNECTION_ID, jsonLine("""{"op":"late"}""")),
                )
                fixture.writeFrame(Frame.open(SECOND_CONNECTION_ID))
                fixture.writeFrame(
                    Frame.data(SECOND_CONNECTION_ID, jsonLine("""{"op":"second"}""")),
                )
                val second = fixture.readReply(SECOND_CONNECTION_ID).objectField("ok")
                assertEquals("second", second.stringField("op"))
                fixture.closeConnection(SECOND_CONNECTION_ID)
            }
        }
    }

    @Test(timeout = 10_000)
    fun dataAfterHostCloseIsConnectionLocalError() = runBlocking {
        withTimeout(5_000) {
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            withEndpoint({ request ->
                if (request.stringField("op") == "block") {
                    started.complete(Unit)
                    release.await()
                }
                okReply(request)
            }) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(CONNECTION_ID))
                fixture.writeFrame(
                    Frame.data(CONNECTION_ID, jsonLine("""{"op":"block"}""")),
                )
                started.await()
                fixture.writeFrame(Frame.close(CONNECTION_ID))
                fixture.writeFrame(
                    Frame.data(CONNECTION_ID, jsonLine("""{"op":"late"}""")),
                )

                val rejection = fixture.readFrame()
                assertEquals(FrameType.ERROR, rejection.type)
                assertEquals(CONNECTION_ID, rejection.connectionId)
                assertTrue(
                    String(rejection.payload, StandardCharsets.UTF_8).contains("after host close"),
                )
                release.complete(Unit)

                fixture.writeFrame(Frame.open(SECOND_CONNECTION_ID))
                fixture.writeFrame(
                    Frame.data(SECOND_CONNECTION_ID, jsonLine("""{"op":"recovered"}""")),
                )
                val reply = fixture.readReply(SECOND_CONNECTION_ID).objectField("ok")
                assertEquals("recovered", reply.stringField("op"))
                fixture.closeConnection(SECOND_CONNECTION_ID)
            }
        }
    }

    @Test(timeout = 10_000)
    fun orderedRepliesStayBeforeCloseUnderLoad() = runBlocking {
        withTimeout(5_000) {
            val count = 10
            withEndpoint({ request ->
                val seq = request.intField("seq")
                buildJsonObject {
                    put("ok", buildJsonObject {
                        put("seq", seq)
                        put("data", "x".repeat(70_000))
                    })
                }
            }) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(CONNECTION_ID))
                for (seq in 1..count) {
                    fixture.writeFrame(
                        Frame.data(CONNECTION_ID, jsonLine("""{"seq":$seq}""")),
                    )
                }
                fixture.writeFrame(Frame.close(CONNECTION_ID))

                val received = ByteArrayOutputStream()
                val seqs = ArrayList<Int>()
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
                            if (frame.payload.last() == LF_BYTE) {
                                val text = String(received.toByteArray(), StandardCharsets.UTF_8)
                                val reply =
                                    Json.parseToJsonElement(text.removeSuffix("\n")) as JsonObject
                                seqs.add(reply.objectField("ok").intField("seq"))
                                received.reset()
                            }
                        }

                        FrameType.CLOSE -> {
                            assertEquals(Frame.close(CONNECTION_ID), frame)
                            closed = true
                        }

                        else -> throw AssertionError("unexpected frame $frame")
                    }
                }
                assertEquals((1..count).toList(), seqs)
                assertTrue(dataFrames >= count * 2)
            }
        }
    }

    @Test(timeout = 10_000)
    fun explicitCloseCancelsAllActiveHandlers() = runBlocking {
        withTimeout(5_000) {
            val started = AtomicInteger()
            val cancelled = AtomicInteger()
            val bothStarted = CompletableDeferred<Unit>()
            val bothCancelled = CompletableDeferred<Unit>()
            withEndpoint({ _ ->
                if (started.incrementAndGet() == 2) {
                    bothStarted.complete(Unit)
                }
                try {
                    awaitCancellation()
                } finally {
                    if (cancelled.incrementAndGet() == 2) {
                        bothCancelled.complete(Unit)
                    }
                }
            }) { fixture, running ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(CONNECTION_ID))
                fixture.writeFrame(Frame.open(SECOND_CONNECTION_ID))
                fixture.writeFrame(
                    Frame.data(CONNECTION_ID, jsonLine("""{"op":"wait-a"}""")),
                )
                fixture.writeFrame(
                    Frame.data(SECOND_CONNECTION_ID, jsonLine("""{"op":"wait-b"}""")),
                )
                bothStarted.await()
                fixture.endpoint.close()
                running.await()
                bothCancelled.await()
                assertEquals(2, started.get())
                assertEquals(2, cancelled.get())
                assertTrue(running.isCompleted)
                assertFalse(running.isCancelled)
            }
        }
    }

    @Test(timeout = 10_000)
    fun inboundQueueOverflowAbortsOnlyThatConnection() = runBlocking {
        withTimeout(5_000) {
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            withEndpoint({ request ->
                if (request.stringField("op") == "block") {
                    started.complete(Unit)
                    release.await()
                }
                okReply(request)
            }) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(CONNECTION_ID))
                fixture.writeFrame(Frame.open(SECOND_CONNECTION_ID))
                fixture.writeFrame(
                    Frame.data(CONNECTION_ID, jsonLine("""{"op":"block"}""")),
                )
                started.await()
                repeat(70) { index ->
                    fixture.writeFrame(
                        Frame.data(CONNECTION_ID, jsonLine("""{"op":"flood-$index"}""")),
                    )
                }
                val rejection = fixture.readFrame()
                assertEquals(FrameType.ERROR, rejection.type)
                assertEquals(CONNECTION_ID, rejection.connectionId)
                assertTrue(
                    String(rejection.payload, StandardCharsets.UTF_8).contains("overflow"),
                )
                release.complete(Unit)

                fixture.writeFrame(
                    Frame.data(SECOND_CONNECTION_ID, jsonLine("""{"op":"healthy"}""")),
                )
                val reply = fixture.readReply(SECOND_CONNECTION_ID).objectField("ok")
                assertEquals("healthy", reply.stringField("op"))
                fixture.closeConnection(SECOND_CONNECTION_ID)
            }
        }
    }

    @Test(timeout = 10_000)
    fun evictedRetiredIdBecomesUnknownAgain() = runBlocking {
        withTimeout(5_000) {
            withEndpoint({ request -> okReply(request) }) { fixture, _ ->
                fixture.handshake()
                for (id in 1L..65L) {
                    fixture.writeFrame(Frame.open(id))
                    fixture.closeConnection(id)
                }
                fixture.writeFrame(Frame.data(1L, jsonLine("""{"op":"evicted"}""")))
                val rejection = fixture.readFrame()
                assertEquals(FrameType.ERROR, rejection.type)
                assertEquals(1L, rejection.connectionId)

                fixture.writeFrame(Frame.data(65L, jsonLine("""{"op":"retired"}""")))
                fixture.writeFrame(Frame.open(100L))
                fixture.writeFrame(Frame.data(100L, jsonLine("""{"op":"fresh"}""")))
                val reply = fixture.readReply(100L).objectField("ok")
                assertEquals("fresh", reply.stringField("op"))
                fixture.closeConnection(100L)
            }
        }
    }

    @Test(timeout = 10_000)
    fun bufferBudgetOverflowAbortsOnlyOffendingConnection() = runBlocking {
        withTimeout(5_000) {
            withEndpoint({ request -> okReply(request) }, bufferedByteBudget = 200L * 1024) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(7L))
                fixture.writeFrame(Frame.open(8L))
                val flood = ByteArray(64 * 1024) { 'x'.code.toByte() }
                for (index in 0 until 6) {
                    fixture.writeFrame(Frame.data(7L, flood))
                }
                val rejection = fixture.readFrame()
                assertEquals(FrameType.ERROR, rejection.type)
                assertEquals(7L, rejection.connectionId)
                assertTrue(
                    String(rejection.payload, StandardCharsets.UTF_8).contains("budget"),
                )

                fixture.writeFrame(Frame.data(8L, jsonLine("""{"op":"control"}""")))
                val control = fixture.readReply(8L).objectField("ok")
                assertEquals("control", control.stringField("op"))

                fixture.writeFrame(Frame.open(9L))
                fixture.writeFrame(Frame.data(9L, jsonLine("""{"op":"reopened"}""")))
                val reopened = fixture.readReply(9L).objectField("ok")
                assertEquals("reopened", reopened.stringField("op"))
                fixture.closeConnection(8L)
                fixture.closeConnection(9L)
            }
        }
    }

    @Test(timeout = 10_000)
    fun bufferBudgetFloodAcrossSeveralConnections() = runBlocking {
        withTimeout(5_000) {
            withEndpoint({ request -> okReply(request) }, bufferedByteBudget = 176L * 1024) { fixture, _ ->
                fixture.handshake()
                for (id in 1L..6L) {
                    fixture.writeFrame(Frame.open(id))
                }
                val flood = ByteArray(30 * 1024) { 'x'.code.toByte() }
                "{\"op\":\"f\",\"d\":\"".toByteArray(StandardCharsets.UTF_8).copyInto(flood)
                for (id in 1L..6L) {
                    fixture.writeFrame(Frame.data(id, flood))
                }
                val rejection = fixture.readFrame()
                assertEquals(FrameType.ERROR, rejection.type)
                assertEquals(6L, rejection.connectionId)
                assertTrue(
                    String(rejection.payload, StandardCharsets.UTF_8).contains("budget"),
                )

                fixture.writeFrame(Frame.open(7L))
                fixture.writeFrame(Frame.data(7L, jsonLine("""{"op":"control"}""")))
                val control = fixture.readReply(7L).objectField("ok")
                assertEquals("control", control.stringField("op"))

                fixture.writeFrame(Frame.data(1L, "\"}\n".toByteArray(StandardCharsets.UTF_8)))
                val first = fixture.readReply(1L).objectField("ok")
                assertEquals("f", first.stringField("op"))
            }
        }
    }

    @Test(timeout = 20_000)
    fun exactMaxLineAcceptedWithinInjectedBudget() = runBlocking {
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
            }, bufferedByteBudget = 25L * 1024 * 1024) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(7L))
                fixture.writePayload(7L, request)
                val reply = fixture.readReply(7L).objectField("ok")
                assertEquals(expectedDataBytes, reply.intField("bytes"))
                fixture.closeConnection(7L)
            }
        }
    }

    @Test(timeout = 10_000)
    fun handlerTimeoutAbortsOnlyThatConnection() = runBlocking {
        withTimeout(5_000) {
            withEndpoint({ request ->
                if (request.stringField("op") == "slow") {
                    withTimeout(50) { delay(5_000) }
                }
                okReply(request)
            }) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(7L))
                fixture.writeFrame(Frame.open(8L))
                fixture.writeFrame(Frame.data(7L, jsonLine("""{"op":"slow"}""")))
                val rejection = fixture.readFrame()
                assertEquals(FrameType.ERROR, rejection.type)
                assertEquals(7L, rejection.connectionId)
                assertTrue(
                    String(rejection.payload, StandardCharsets.UTF_8).contains("handler cancelled"),
                )

                fixture.writeFrame(Frame.data(7L, jsonLine("""{"op":"late"}""")))
                fixture.writeFrame(Frame.data(8L, jsonLine("""{"op":"fast"}""")))
                val reply = fixture.readReply(8L).objectField("ok")
                assertEquals("fast", reply.stringField("op"))
                fixture.closeConnection(8L)
            }
        }
    }

    @Test(timeout = 10_000)
    fun spuriousHandlerCancellationDoesNotLeakSlots() = runBlocking {
        withTimeout(5_000) {
            withEndpoint({ request ->
                if (request.stringField("op") == "boom") throw CancellationException("spurious")
                okReply(request)
            }) { fixture, _ ->
                fixture.handshake()
                for (id in 1L..70L) {
                    fixture.writeFrame(Frame.open(id))
                    fixture.writeFrame(Frame.data(id, jsonLine("""{"op":"boom"}""")))
                    val rejection = fixture.readFrame()
                    assertEquals(FrameType.ERROR, rejection.type)
                    assertEquals(id, rejection.connectionId)
                    assertTrue(
                        String(rejection.payload, StandardCharsets.UTF_8).contains("handler cancelled"),
                    )
                }
                fixture.writeFrame(Frame.open(100L))
                fixture.writeFrame(Frame.data(100L, jsonLine("""{"op":"ok"}""")))
                val reply = fixture.readReply(100L).objectField("ok")
                assertEquals("ok", reply.stringField("op"))
                fixture.closeConnection(100L)
            }
        }
    }

    @Test(timeout = 10_000)
    fun abortErrorOvertakesQueuedDataWhenOutputGated() = runBlocking {
        withTimeout(5_000) {
            val gate = WriteGate()
            withEndpoint({ request ->
                if (request.stringField("op") == "big") {
                    buildJsonObject {
                        put("ok", buildJsonObject {
                            put("data", "x".repeat(200_000))
                        })
                    }
                } else {
                    okReply(request)
                }
            }, outboundQueueFrames = 1, outputInterceptor = { delegate ->
                InterceptingOutputStream(delegate, gate)
            }) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(7L))
                fixture.writeFrame(Frame.open(8L))
                gate.arm()
                fixture.writeFrame(Frame.data(8L, jsonLine("""{"op":"big"}""")))
                gate.blocked.await()
                val flood = ByteArray(16 * 1024) { 'x'.code.toByte() }
                flood[flood.size - 1] = LF_BYTE
                for (index in 0 until 70) {
                    fixture.writeFrame(Frame.data(8L, flood))
                }
                gate.disarm()
                val first = fixture.readFrame()
                assertEquals(FrameType.DATA, first.type)
                assertEquals(8L, first.connectionId)
                val rejection = fixture.readFrame()
                assertEquals(FrameType.ERROR, rejection.type)
                assertEquals(8L, rejection.connectionId)
                assertTrue(
                    String(rejection.payload, StandardCharsets.UTF_8).contains("overflow"),
                )
                val third = fixture.readFrame()
                assertEquals(FrameType.DATA, third.type)
                assertEquals(8L, third.connectionId)

                fixture.writeFrame(Frame.data(7L, jsonLine("""{"op":"control"}""")))
                val reply = fixture.readReply(7L).objectField("ok")
                assertEquals("control", reply.stringField("op"))
                fixture.closeConnection(7L)
            }
        }
    }

    @Test(timeout = 10_000)
    fun hostErrorAbortsOnlyThatConnection() = runBlocking {
        withTimeout(5_000) {
            val started = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            withEndpoint({ request ->
                if (request.stringField("op") == "block") {
                    started.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        cancelled.complete(Unit)
                    }
                }
                okReply(request)
            }) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(7L))
                fixture.writeFrame(Frame.open(8L))
                fixture.writeFrame(Frame.data(7L, jsonLine("""{"op":"block"}""")))
                started.await()
                fixture.writeFrame(Frame.error(7L, "host abort"))
                cancelled.await()
                fixture.writeFrame(Frame.data(7L, jsonLine("""{"op":"late"}""")))
                fixture.writeFrame(Frame.data(8L, jsonLine("""{"op":"healthy"}""")))
                val reply = fixture.readReply(8L).objectField("ok")
                assertEquals("healthy", reply.stringField("op"))
                fixture.closeConnection(8L)
            }
        }
    }

    @Test(timeout = 10_000)
    fun runAfterCloseThrowsIllegalState() = runBlocking {
        withTimeout(5_000) {
            val endpoint = RouteClientEndpoint { request -> okReply(request) }
            endpoint.close()
            val failure = try {
                endpoint.run(PipedInputStream(PIPE_BYTES), PipedOutputStream())
                null
            } catch (error: Throwable) {
                error
            }
            assertTrue(failure is IllegalStateException)
            assertEquals("route client endpoint is closed", failure?.message)
        }
    }

    @Test(timeout = 10_000)
    fun genuineFailureRacingClosePropagates() = runBlocking {
        withTimeout(5_000) {
            val entered = CompletableDeferred<Unit>()
            val cancelObserved = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            withEndpoint({ request ->
                val job = currentCoroutineContext().job
                entered.complete(Unit)
                withContext(NonCancellable) {
                    while (!job.isCancelled) delay(5)
                    cancelObserved.complete(Unit)
                    release.await()
                }
                okReply(request)
            }) { fixture, running ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(7L))
                fixture.writeFrame(Frame.data(7L, jsonLine("""{"op":"hold"}""")))
                entered.await()
                fixture.writeRaw(byteArrayOf(99, 0, 0, 0, 7, 0, 0, 0, 0))
                cancelObserved.await()
                fixture.endpoint.close()
                release.complete(Unit)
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

    @Test(timeout = 10_000)
    fun abortDuringDrainDeliversSingleTerminalFrame() = runBlocking {
        withTimeout(5_000) {
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            withEndpoint({ request ->
                if (request.stringField("op") == "block") {
                    started.complete(Unit)
                    release.await()
                }
                okReply(request)
            }) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(7L))
                fixture.writeFrame(Frame.open(8L))
                fixture.writeFrame(Frame.data(7L, jsonLine("""{"op":"block"}""")))
                started.await()
                fixture.writeFrame(Frame.close(7L))
                fixture.writeFrame(Frame.open(7L))
                val rejection = fixture.readFrame()
                assertEquals(FrameType.ERROR, rejection.type)
                assertEquals(7L, rejection.connectionId)
                assertTrue(
                    String(rejection.payload, StandardCharsets.UTF_8).contains("already open"),
                )
                release.complete(Unit)
                fixture.writeFrame(Frame.data(8L, jsonLine("""{"op":"healthy"}""")))
                val reply = fixture.readReply(8L).objectField("ok")
                assertEquals("healthy", reply.stringField("op"))
                fixture.closeConnection(8L)
            }
        }
    }

    @Test(timeout = 10_000)
    fun openAfterGracefulRetirementIsIgnored() = runBlocking {
        withTimeout(5_000) {
            withEndpoint({ request -> okReply(request) }) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(7L))
                fixture.closeConnection(7L)
                fixture.writeFrame(Frame.open(7L))
                fixture.writeFrame(Frame.open(8L))
                fixture.writeFrame(Frame.data(8L, jsonLine("""{"op":"healthy"}""")))
                val reply = fixture.readReply(8L).objectField("ok")
                assertEquals("healthy", reply.stringField("op"))
                fixture.closeConnection(8L)
            }
        }
    }

    @Test(timeout = 10_000)
    fun longErrorMessageIsBoundedUtf8() = runBlocking {
        withTimeout(5_000) {
            val longMessage = "\u00e9".repeat(3000)
            withEndpoint({ request ->
                if (request.stringField("op") == "boom") throw CancellationException(longMessage)
                okReply(request)
            }) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(7L))
                fixture.writeFrame(Frame.open(8L))
                fixture.writeFrame(Frame.data(7L, jsonLine("""{"op":"boom"}""")))
                val rejection = fixture.readFrame()
                assertEquals(FrameType.ERROR, rejection.type)
                assertEquals(7L, rejection.connectionId)
                assertTrue(rejection.payload.isNotEmpty())
                assertTrue(rejection.payload.size <= RouteBridgeCodec.MAX_ERROR_BYTES)
                val text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(rejection.payload))
                    .toString()
                assertTrue(text.isNotEmpty())
                val prefix = "handler cancelled: "
                assertTrue(text.startsWith(prefix))
                val remainder = text.removePrefix(prefix)
                assertTrue(remainder.isNotEmpty())
                assertTrue(longMessage.startsWith(remainder))

                fixture.writeFrame(Frame.data(8L, jsonLine("""{"op":"healthy"}""")))
                val reply = fixture.readReply(8L).objectField("ok")
                assertEquals("healthy", reply.stringField("op"))
                fixture.closeConnection(8L)
            }
        }
    }

    @Test(timeout = 10_000)
    fun writeSideFailureIsStreamFatal() = runBlocking {
        withTimeout(5_000) {
            val failWrites = AtomicBoolean(false)
            withEndpoint({ request -> okReply(request) }, outputInterceptor = { delegate ->
                InterceptingOutputStream(delegate, failWrites = failWrites)
            }) { fixture, running ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(7L))
                failWrites.set(true)
                fixture.writeFrame(Frame.data(7L, jsonLine("""{"op":"ping"}""")))
                val failure = try {
                    running.await()
                    null
                } catch (error: Throwable) {
                    error
                }
                assertTrue(failure is IOException)
                assertEquals("armed write failure", failure?.message)
            }
        }
    }

    @Test(timeout = 10_000)
    fun coalescedLinesAreHandledInOrder() = runBlocking {
        withTimeout(5_000) {
            withEndpoint({ request -> okReply(request) }) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(7L))
                val payload = "{\"op\":\"a\"}\n{\"op\":\"b\"}\n{\"op\":\"c\"}\n".toByteArray(StandardCharsets.UTF_8)
                fixture.writeFrame(Frame.data(7L, payload))
                val first = fixture.readReply(7L).objectField("ok")
                assertEquals("a", first.stringField("op"))
                val second = fixture.readReply(7L).objectField("ok")
                assertEquals("b", second.stringField("op"))
                val third = fixture.readReply(7L).objectField("ok")
                assertEquals("c", third.stringField("op"))
                fixture.closeConnection(7L)
            }
        }
    }

    @Test(timeout = 10_000)
    fun duplicateHostCloseIsIgnored() = runBlocking {
        withTimeout(5_000) {
            withEndpoint({ request -> okReply(request) }) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(7L))
                fixture.closeConnection(7L)
                fixture.writeFrame(Frame.close(7L))
                fixture.writeFrame(Frame.open(8L))
                fixture.writeFrame(Frame.data(8L, jsonLine("""{"op":"healthy"}""")))
                val reply = fixture.readReply(8L).objectField("ok")
                assertEquals("healthy", reply.stringField("op"))
                fixture.closeConnection(8L)
            }
        }
    }

    @Test(timeout = 10_000)
    fun handlerExceptionGetsIoErrorReplyAndConnectionSurvives() = runBlocking {
        withTimeout(5_000) {
            withEndpoint({ request ->
                if (request.stringField("op") == "boom") throw IllegalStateException("boom")
                okReply(request)
            }) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(7L))
                fixture.writeFrame(Frame.data(7L, jsonLine("""{"op":"boom"}""")))
                val error = fixture.readReply(7L).objectField("err")
                assertEquals("io", error.stringField("code"))
                assertTrue(error.stringField("message").contains("boom"))
                fixture.writeFrame(Frame.data(7L, jsonLine("""{"op":"ping"}""")))
                val reply = fixture.readReply(7L).objectField("ok")
                assertEquals("ping", reply.stringField("op"))
                fixture.closeConnection(7L)
            }
        }
    }

    @Test(timeout = 10_000)
    fun appRequestedCloseWritesDataThenCloseThenCallback() = runBlocking {
        withTimeout(5_000) {
            val gate = WriteGate()
            val log = Collections.synchronizedList(mutableListOf<Any>())
            val callbackCalled = CompletableDeferred<Long>()
            val closeHandler: suspend (JsonObject, JsonObject) -> Boolean = { request, _ ->
                request.stringField("op") == "close"
            }
            val afterClose: suspend (Long) -> Unit = { id ->
                log.add("callback-$id")
                callbackCalled.complete(id)
            }
            withEndpoint({ request -> okReply(request) },
                closeHandler = closeHandler,
                afterClose = afterClose,
                outputInterceptor = { delegate -> InterceptingOutputStream(delegate, gate, log) },
            ) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(7L))
                gate.arm()
                fixture.writeFrame(Frame.data(7L, jsonLine("""{"op":"close"}""")))
                gate.blocked.await()
                assertFalse(callbackCalled.isCompleted)
                gate.disarm()
                assertEquals(7L, callbackCalled.await())
                assertEquals(listOf(2, 3, "callback-7"), synchronized(log) { log.toList() })
                assertEquals("close", fixture.readReply(7L).objectField("ok").stringField("op"))
                assertEquals(Frame.close(7L), fixture.readFrame())

                fixture.writeFrame(Frame.data(7L, jsonLine("""{"op":"late"}""")))
                fixture.writeFrame(Frame.open(8L))
                fixture.writeFrame(Frame.data(8L, jsonLine("""{"op":"healthy"}""")))
                val reply = fixture.readReply(8L).objectField("ok")
                assertEquals("healthy", reply.stringField("op"))
                fixture.closeConnection(8L)
            }
        }
    }

    @Test(timeout = 10_000)
    fun appRequestedCloseWithHostHalfClose() = runBlocking {
        withTimeout(5_000) {
            val callbackCalled = CompletableDeferred<Long>()
            val closeHandler: suspend (JsonObject, JsonObject) -> Boolean = { request, _ ->
                request.stringField("op") == "close"
            }
            val afterClose: suspend (Long) -> Unit = { id -> callbackCalled.complete(id) }
            withEndpoint({ request -> okReply(request) },
                closeHandler = closeHandler,
                afterClose = afterClose,
            ) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(7L))
                fixture.writeFrame(Frame.data(7L, jsonLine("""{"op":"close"}""")))
                fixture.writeFrame(Frame.close(7L))
                val reply = fixture.readReply(7L).objectField("ok")
                assertEquals("close", reply.stringField("op"))
                assertEquals(Frame.close(7L), fixture.readFrame())
                assertEquals(7L, callbackCalled.await())

                fixture.writeFrame(Frame.data(7L, jsonLine("""{"op":"late"}""")))
                fixture.writeFrame(Frame.open(8L))
                fixture.writeFrame(Frame.data(8L, jsonLine("""{"op":"healthy"}""")))
                val healthy = fixture.readReply(8L).objectField("ok")
                assertEquals("healthy", healthy.stringField("op"))
                fixture.closeConnection(8L)
            }
        }
    }

    @Test(timeout = 10_000)
    fun appRequestedCloseCancelledByExplicitClose() = runBlocking {
        withTimeout(5_000) {
            val gate = WriteGate()
            val callbackCalled = CompletableDeferred<Long>()
            val closeHandler: suspend (JsonObject, JsonObject) -> Boolean = { request, _ ->
                request.stringField("op") == "close"
            }
            val afterClose: suspend (Long) -> Unit = { id -> callbackCalled.complete(id) }
            withEndpoint({ request -> okReply(request) },
                closeHandler = closeHandler,
                afterClose = afterClose,
                outputInterceptor = { delegate -> InterceptingOutputStream(delegate, gate) },
            ) { fixture, running ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(7L))
                gate.arm()
                fixture.writeFrame(Frame.data(7L, jsonLine("""{"op":"close"}""")))
                gate.blocked.await()
                assertFalse(callbackCalled.isCompleted)
                fixture.endpoint.close()
                gate.disarm()
                running.await()
                assertTrue(running.isCompleted)
                assertFalse(running.isCancelled)
                assertFalse(callbackCalled.isCompleted)
            }
        }
    }

    @Test(timeout = 10_000)
    fun appRequestedCloseDeclinedKeepsConnectionOpen() = runBlocking {
        withTimeout(5_000) {
            val closeHandler: suspend (JsonObject, JsonObject) -> Boolean = { _, _ -> false }
            withEndpoint({ request -> okReply(request) }, closeHandler = closeHandler) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(7L))
                fixture.writeFrame(Frame.data(7L, jsonLine("""{"op":"ping"}""")))
                val first = fixture.readReply(7L).objectField("ok")
                assertEquals("ping", first.stringField("op"))
                fixture.writeFrame(Frame.data(7L, jsonLine("""{"op":"pong"}""")))
                val second = fixture.readReply(7L).objectField("ok")
                assertEquals("pong", second.stringField("op"))
                fixture.closeConnection(7L)
            }
        }
    }

    @Test(timeout = 10_000)
    fun ioErrorMessageIsCapped() = runBlocking {
        withTimeout(5_000) {
            withEndpoint({ request ->
                if (request.stringField("op") == "boom") throw IllegalStateException("x".repeat(5000))
                okReply(request)
            }) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(7L))
                fixture.writeFrame(Frame.data(7L, jsonLine("""{"op":"boom"}""")))
                val error = fixture.readReply(7L).objectField("err")
                assertEquals("io", error.stringField("code"))
                val message = error.stringField("message")
                assertTrue(message.isNotEmpty())
                assertTrue(message.length <= 1024)
                fixture.writeFrame(Frame.data(7L, jsonLine("""{"op":"ping"}""")))
                val reply = fixture.readReply(7L).objectField("ok")
                assertEquals("ping", reply.stringField("op"))
                fixture.closeConnection(7L)
            }
        }
    }

    @Test(timeout = 10_000)
    fun oversizedReplyReplacedWithIoError() = runBlocking {
        withTimeout(5_000) {
            withEndpoint({ request ->
                if (request.stringField("op") == "huge") {
                    buildJsonObject {
                        put("ok", buildJsonObject {
                            put("data", "x".repeat(2 * 1024 * 1024))
                        })
                    }
                } else {
                    okReply(request)
                }
            }) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(7L))
                fixture.writeFrame(Frame.data(7L, jsonLine("""{"op":"huge"}""")))
                val error = fixture.readReply(7L).objectField("err")
                assertEquals("io", error.stringField("code"))
                assertTrue(error.stringField("message").contains("maximum"))
                fixture.writeFrame(Frame.data(7L, jsonLine("""{"op":"ping"}""")))
                val reply = fixture.readReply(7L).objectField("ok")
                assertEquals("ping", reply.stringField("op"))
                fixture.closeConnection(7L)
            }
        }
    }

    @Test(timeout = 10_000)
    fun inFlightLinesHoldBudgetUntilReplyProcessingCompletes() = runBlocking {
        withTimeout(5_000) {
            val closeEntered = CompletableDeferred<Unit>()
            val releaseClose = CompletableDeferred<Unit>()
            val handlerStarted = CompletableDeferred<Unit>()
            val releaseHandler = CompletableDeferred<Unit>()
            val closeHandler: suspend (JsonObject, JsonObject) -> Boolean = { request, _ ->
                if (request.stringField("op") == "hold") {
                    closeEntered.complete(Unit)
                    releaseClose.await()
                }
                false
            }
            withEndpoint({ request ->
                if (request.stringField("op") == "block") {
                    handlerStarted.complete(Unit)
                    releaseHandler.await()
                }
                okReply(request)
            }, bufferedByteBudget = 40L * 1024, closeHandler = closeHandler) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(1L))
                fixture.writeFrame(Frame.open(2L))
                fixture.writeFrame(Frame.data(1L, jsonLine("""{"op":"hold"}""")))
                closeEntered.await()
                fixture.writeFrame(Frame.data(2L, jsonLine("""{"op":"block"}""")))
                handlerStarted.await()
                fixture.writeFrame(Frame.data(2L, jsonLine("""{"op":"block"}""")))
                fixture.writeFrame(Frame.data(2L, jsonLine("""{"op":"block"}""")))
                val rejection = fixture.readFrame()
                assertEquals(FrameType.ERROR, rejection.type)
                assertEquals(2L, rejection.connectionId)
                assertTrue(
                    String(rejection.payload, StandardCharsets.UTF_8).contains("budget"),
                )
                releaseClose.complete(Unit)
                val reply = fixture.readReply(1L).objectField("ok")
                assertEquals("hold", reply.stringField("op"))
                releaseHandler.complete(Unit)
            }
        }
    }

    @Test(timeout = 20_000)
    fun closeHandlerTimeoutAbortsConnectionAndFreesSlots() = runBlocking {
        withTimeout(15_000) {
            val closeHandler: suspend (JsonObject, JsonObject) -> Boolean = { request, _ ->
                if (request.stringField("op") == "boom") {
                    withTimeout(10) { delay(5_000) }
                }
                false
            }
            withEndpoint({ request -> okReply(request) }, closeHandler = closeHandler) { fixture, _ ->
                fixture.handshake()
                for (id in 1L..70L) {
                    fixture.writeFrame(Frame.open(id))
                    fixture.writeFrame(Frame.data(id, jsonLine("{\"op\":\"boom\"}")))
                    val rejection = fixture.readFrame()
                    assertEquals(FrameType.ERROR, rejection.type)
                    assertEquals(id, rejection.connectionId)
                    assertTrue(
                        String(rejection.payload, StandardCharsets.UTF_8).contains("handler cancelled"),
                    )
                }
                fixture.writeFrame(Frame.open(100L))
                fixture.writeFrame(Frame.data(100L, jsonLine("{\"op\":\"ok\"}")))
                val reply = fixture.readReply(100L).objectField("ok")
                assertEquals("ok", reply.stringField("op"))
                fixture.closeConnection(100L)
            }
        }
    }

    @Test(timeout = 10_000)
    fun closeHandlerSpuriousCancellationWithHostHalfCloseDeliversSingleError() = runBlocking {
        withTimeout(5_000) {
            val closeHandler: suspend (JsonObject, JsonObject) -> Boolean = { request, _ ->
                if (request.stringField("op") == "boom") throw CancellationException("spurious close")
                false
            }
            withEndpoint({ request -> okReply(request) }, closeHandler = closeHandler) { fixture, _ ->
                fixture.handshake()
                for (id in 1L..70L) {
                    fixture.writeFrame(Frame.open(id))
                    fixture.writeFrame(Frame.data(id, jsonLine("{\"op\":\"boom\"}")))
                    fixture.writeFrame(Frame.close(id))
                    val rejection = fixture.readFrame()
                    assertEquals(FrameType.ERROR, rejection.type)
                    assertEquals(id, rejection.connectionId)
                    assertTrue(
                        String(rejection.payload, StandardCharsets.UTF_8).contains("handler cancelled"),
                    )
                }
                fixture.writeFrame(Frame.open(100L))
                fixture.writeFrame(Frame.data(100L, jsonLine("{\"op\":\"ok\"}")))
                val reply = fixture.readReply(100L).objectField("ok")
                assertEquals("ok", reply.stringField("op"))
                fixture.closeConnection(100L)
            }
        }
    }

    @Test(timeout = 10_000)
    fun appRequestedCloseDrainsQueuedPipelinedLinesFirst() = runBlocking {
        withTimeout(5_000) {
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val callbackCalled = CompletableDeferred<Long>()
            val closeHandlerCalls = AtomicInteger()
            val closeHandler: suspend (JsonObject, JsonObject) -> Boolean = { request, _ ->
                closeHandlerCalls.incrementAndGet()
                request.stringField("op") == "close"
            }
            val afterClose: suspend (Long) -> Unit = { id -> callbackCalled.complete(id) }
            withEndpoint({ request ->
                if (request.stringField("op") == "close") {
                    started.complete(Unit)
                    release.await()
                }
                okReply(request)
            }, closeHandler = closeHandler, afterClose = afterClose) { fixture, _ ->
                fixture.handshake()
                fixture.writeFrame(Frame.open(7L))
                fixture.writeFrame(Frame.open(8L))
                fixture.writeFrame(Frame.data(7L, jsonLine("{\"op\":\"close\"}")))
                started.await()
                fixture.writeFrame(Frame.data(7L, jsonLine("{\"op\":\"second\"}")))
                fixture.writeFrame(Frame.data(8L, jsonLine("{\"op\":\"ping\"}")))
                val ping = fixture.readReply(8L).objectField("ok")
                assertEquals("ping", ping.stringField("op"))
                release.complete(Unit)
                val first = fixture.readReply(7L).objectField("ok")
                assertEquals("close", first.stringField("op"))
                val second = fixture.readReply(7L).objectField("ok")
                assertEquals("second", second.stringField("op"))
                assertEquals(Frame.close(7L), fixture.readFrame())
                assertEquals(7L, callbackCalled.await())
                assertEquals(2, closeHandlerCalls.get())
                fixture.writeFrame(Frame.data(7L, jsonLine("{\"op\":\"late\"}")))
                fixture.writeFrame(Frame.data(8L, jsonLine("{\"op\":\"again\"}")))
                val again = fixture.readReply(8L).objectField("ok")
                assertEquals("again", again.stringField("op"))
                fixture.closeConnection(8L)
            }
        }
    }

    @Test(timeout = 10_000)
    fun lateDataAfterAppCloseStartIsConnectionLocalError() = runBlocking {
        withTimeout(5_000) {
            val gate = WriteGate()
            val callbackCalled = CompletableDeferred<Long>()
            val closeHandler: suspend (JsonObject, JsonObject) -> Boolean = { request, _ ->
                request.stringField("op") == "close"
            }
            val afterClose: suspend (Long) -> Unit = { id -> callbackCalled.complete(id) }
            withEndpoint({ request ->
                if (request.stringField("op") == "close") {
                    buildJsonObject {
                        put("ok", buildJsonObject {
                            put("data", "x".repeat(140_000))
                        })
                    }
                } else {
                    okReply(request)
                }
            }, outboundQueueFrames = 2, closeHandler = closeHandler, afterClose = afterClose,
                outputInterceptor = { delegate -> InterceptingOutputStream(delegate, gate) },
            ) { fixture, _ ->
                fixture.handshake()
                gate.arm()
                fixture.writeFrame(Frame.open(7L))
                fixture.writeFrame(Frame.data(7L, jsonLine("{\"op\":\"close\"}")))
                gate.blocked.await()
                delay(100)
                fixture.writeFrame(Frame.data(7L, jsonLine("{\"op\":\"late\"}")))
                delay(100)
                gate.disarm()
                val frames = ArrayList<Frame>()
                repeat(4) {
                    frames.add(fixture.readFrame())
                }
                assertEquals(3, frames.count { it.type == FrameType.DATA })
                assertEquals(1, frames.count { it.type == FrameType.ERROR })
                val rejection = frames.first { it.type == FrameType.ERROR }
                assertEquals(7L, rejection.connectionId)
                assertTrue(
                    String(rejection.payload, StandardCharsets.UTF_8).contains("data after app close"),
                )
                for (frame in frames) {
                    assertEquals(7L, frame.connectionId)
                    assertTrue(frame.type != FrameType.CLOSE)
                }
                assertFalse(callbackCalled.isCompleted)
                fixture.writeFrame(Frame.data(7L, jsonLine("{\"op\":\"late2\"}")))
                fixture.writeFrame(Frame.open(8L))
                fixture.writeFrame(Frame.data(8L, jsonLine("{\"op\":\"healthy\"}")))
                val reply = fixture.readReply(8L).objectField("ok")
                assertEquals("healthy", reply.stringField("op"))
                fixture.closeConnection(8L)
            }
        }
    }

    @Test(timeout = 10_000)
    fun intentionalCloseSuppressesStreamCloseIoException() = runBlocking {
        withTimeout(5_000) {
            val input = RacingCloseInputStream()
            val endpoint = RouteClientEndpoint { request -> okReply(request) }
            val running = async { endpoint.run(input, ByteArrayOutputStream()) }
            input.blockingReadEntered.await()
            endpoint.close()
            running.await()
            assertTrue(running.isCompleted)
            assertFalse(running.isCancelled)
            assertTrue(input.ioExceptionThrown.get())
        }
    }
}

private class EndpointFixture(
    handler: suspend (JsonObject) -> JsonObject,
    bufferedByteBudget: Long = DEFAULT_BUFFERED_BYTE_BUDGET,
    outboundQueueFrames: Int = DEFAULT_OUTBOUND_QUEUE_FRAMES,
    closeHandler: (suspend (JsonObject, JsonObject) -> Boolean)? = null,
    afterClose: (suspend (Long) -> Unit)? = null,
    outputInterceptor: ((OutputStream) -> OutputStream)? = null,
) : Closeable {
    val endpoint = RouteClientEndpoint(handler, closeHandler, afterClose, bufferedByteBudget, outboundQueueFrames)
    private val endpointInput = PipedInputStream(PIPE_BYTES)
    private val hostOutput = PipedOutputStream(endpointInput)
    private val hostInput = PipedInputStream(PIPE_BYTES)
    private val endpointPipeOutput = PipedOutputStream(hostInput)
    private val trackedOutput = EndpointFlushTrackingOutputStream(
        BufferedOutputStream(endpointPipeOutput, BUFFER_BYTES),
    )
    private val endpointOutput: OutputStream = outputInterceptor?.invoke(trackedOutput) ?: trackedOutput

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
    bufferedByteBudget: Long = DEFAULT_BUFFERED_BYTE_BUDGET,
    outboundQueueFrames: Int = DEFAULT_OUTBOUND_QUEUE_FRAMES,
    closeHandler: (suspend (JsonObject, JsonObject) -> Boolean)? = null,
    afterClose: (suspend (Long) -> Unit)? = null,
    outputInterceptor: ((OutputStream) -> OutputStream)? = null,
    block: suspend (EndpointFixture, Deferred<Unit>) -> Unit,
): Unit = supervisorScope {
    val fixture = EndpointFixture(
        handler,
        bufferedByteBudget,
        outboundQueueFrames,
        closeHandler,
        afterClose,
        outputInterceptor,
    )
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

@Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
private class WriteGate {
    private val monitor = Object()
    private var armed = false
    val blocked = CompletableDeferred<Unit>()

    fun arm() {
        synchronized(monitor) {
            armed = true
        }
    }

    fun disarm() {
        synchronized(monitor) {
            armed = false
            monitor.notifyAll()
        }
    }

    fun awaitIfArmed() {
        synchronized(monitor) {
            if (!armed) return
            blocked.complete(Unit)
            while (armed) monitor.wait()
        }
    }
}

@Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
private class RacingCloseInputStream : InputStream() {
    private val monitor = Object()
    private val magic = "DENRTE01".toByteArray(StandardCharsets.US_ASCII)
    private var position = 0
    private var closed = false
    val blockingReadEntered = CompletableDeferred<Unit>()
    val ioExceptionThrown = AtomicBoolean(false)

    override fun read(): Int {
        val single = ByteArray(1)
        val count = read(single, 0, 1)
        if (count < 0) return -1
        return single[0].toInt() and 0xff
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        synchronized(monitor) {
            if (position < magic.size) {
                val count = minOf(length, magic.size - position)
                magic.copyInto(buffer, offset, position, position + count)
                position += count
                return count
            }
            blockingReadEntered.complete(Unit)
            while (!closed) {
                try {
                    monitor.wait()
                } catch (_: InterruptedException) {
                }
            }
        }
        ioExceptionThrown.set(true)
        throw IOException("stream close won race")
    }

    override fun close() {
        synchronized(monitor) {
            closed = true
            monitor.notifyAll()
        }
    }
}

private class InterceptingOutputStream(
    private val delegate: OutputStream,
    private val gate: WriteGate? = null,
    private val log: MutableList<Any>? = null,
    private val failWrites: AtomicBoolean? = null,
) : OutputStream() {
    override fun write(value: Int) {
        beforeWrite(null, 1)
        delegate.write(value)
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        beforeWrite(buffer, length)
        delegate.write(buffer, offset, length)
    }

    override fun flush() {
        gate?.awaitIfArmed()
        delegate.flush()
    }

    override fun close() {
        delegate.close()
    }

    private fun beforeWrite(buffer: ByteArray?, length: Int) {
        gate?.awaitIfArmed()
        if (failWrites != null && failWrites.get()) throw IOException("armed write failure")
        if (log != null && buffer != null && length == RouteBridgeCodec.HEADER_SIZE) {
            log.add(buffer[0].toInt())
        }
    }
}
