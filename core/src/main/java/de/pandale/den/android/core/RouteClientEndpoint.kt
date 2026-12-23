package de.pandale.den.android.core

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.supervisorScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class RouteClientEndpoint(
    private val handler: suspend (JsonObject) -> JsonObject,
) : Closeable {
    private val lock = Any()
    private val json = Json { }

    @Volatile
    private var closed = false
    private var activeWorker: Job? = null
    private var activeInput: InputStream? = null
    private var activeOutput: OutputStream? = null

    suspend fun run(input: InputStream, output: OutputStream) {
        supervisorScope {
            val worker = async(start = CoroutineStart.LAZY) {
                runLoop(input, output)
            }
            try {
                synchronized(lock) {
                    check(!closed) { "route client endpoint is closed" }
                    check(activeWorker == null) { "route client endpoint is already running" }
                    activeWorker = worker
                    activeInput = input
                    activeOutput = output
                }
            } catch (error: Throwable) {
                worker.cancel()
                closeQuietly(input)
                closeQuietly(output)
                throw error
            }

            try {
                worker.start()
                worker.await()
            } catch (error: Throwable) {
                if (!closed) throw error
            } finally {
                if (!worker.isCompleted) worker.cancel()
                closeQuietly(input)
                closeQuietly(output)
                synchronized(lock) {
                    if (activeWorker === worker) {
                        activeWorker = null
                        activeInput = null
                        activeOutput = null
                    }
                }
            }
        }
    }

    override fun close() {
        val resources = synchronized(lock) {
            if (closed) {
                null
            } else {
                closed = true
                Triple(activeWorker, activeInput, activeOutput)
            }
        } ?: return
        resources.first?.cancel()
        closeQuietly(resources.second)
        closeQuietly(resources.third)
    }

    private suspend fun runLoop(input: InputStream, output: OutputStream) {
        blocking { RouteBridgeCodec.writeMagic(output) }
        if (!blocking { RouteBridgeCodec.readMagic(input) }) return

        var connection: Connection? = null
        while (true) {
            val frame = blocking { RouteBridgeCodec.readFrame(input) } ?: return
            when (frame.type) {
                FrameType.OPEN -> {
                    val current = connection
                    if (current == null) {
                        connection = Connection(frame.connectionId)
                    } else {
                        writeFrame(output, Frame.error(frame.connectionId, "another connection is already open"))
                        if (current.id == frame.connectionId) connection = null
                    }
                }

                FrameType.DATA -> {
                    val current = connection
                    if (current == null || current.id != frame.connectionId) {
                        writeFrame(output, Frame.error(frame.connectionId, "unknown connection"))
                    } else if (!acceptData(current, frame.payload, output)) {
                        connection = null
                    }
                }

                FrameType.CLOSE -> {
                    val current = connection
                    if (current == null || current.id != frame.connectionId) {
                        writeFrame(output, Frame.error(frame.connectionId, "unknown connection"))
                    } else {
                        if (current.lines.hasPartial()) {
                            handleLine(current.id, current.lines.take(), output)
                        }
                        writeFrame(output, Frame.close(current.id))
                        connection = null
                    }
                }

                FrameType.ERROR -> {
                    val current = connection
                    if (current != null && current.id == frame.connectionId) {
                        connection = null
                    }
                }
            }
        }
    }

    private suspend fun acceptData(
        connection: Connection,
        payload: ByteArray,
        output: OutputStream,
    ): Boolean {
        var segmentStart = 0
        var index = 0
        while (index < payload.size) {
            if (payload[index] == NEWLINE_BYTE) {
                if (!connection.lines.append(payload, segmentStart, index)) {
                    writeFrame(output, Frame.error(connection.id, "request line exceeds 24 MiB"))
                    return false
                }
                handleLine(connection.id, connection.lines.take(), output)
                segmentStart = index + 1
            }
            index += 1
        }
        if (!connection.lines.append(payload, segmentStart, payload.size)) {
            writeFrame(output, Frame.error(connection.id, "request line exceeds 24 MiB"))
            return false
        }
        return true
    }

    private suspend fun handleLine(connectionId: Long, line: ByteArray, output: OutputStream) {
        val reply = try {
            val text = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(line))
                .toString()
            val request = json.parseToJsonElement(text) as? JsonObject
                ?: throw IOException("route request must be a JSON object")
            handler(request)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            ioError(error.message ?: error.javaClass.simpleName)
        }
        writeReply(connectionId, reply, output)
    }

    private fun ioError(message: String): JsonObject {
        return buildJsonObject {
            put("err", buildJsonObject {
                put("code", "io")
                put("message", message)
            })
        }
    }

    private suspend fun writeReply(connectionId: Long, reply: JsonObject, output: OutputStream) {
        val payload = (reply.toString() + "\n").toByteArray(StandardCharsets.UTF_8)
        blocking {
            var offset = 0
            while (offset < payload.size) {
                val end = minOf(offset + RouteBridgeCodec.MAX_DATA_BYTES, payload.size)
                RouteBridgeCodec.writeFrame(
                    output,
                    Frame.data(connectionId, payload.copyOfRange(offset, end)),
                )
                offset = end
            }
        }
    }

    private suspend fun writeFrame(output: OutputStream, frame: Frame) {
        blocking { RouteBridgeCodec.writeFrame(output, frame) }
    }

    private suspend fun <T> blocking(block: () -> T): T {
        return runInterruptible(Dispatchers.IO) { block() }
    }
}

private class Connection(val id: Long) {
    val lines = RequestLines()
}

private class RequestLines {
    private val buffer = ByteArrayOutputStream()
    private var count = 0

    fun append(payload: ByteArray, start: Int, end: Int): Boolean {
        val length = end - start
        if (length > MAX_REQUEST_BYTES - count) return false
        if (length > 0) {
            buffer.write(payload, start, length)
            count += length
        }
        return true
    }

    fun hasPartial(): Boolean = count > 0

    fun take(): ByteArray {
        val result = buffer.toByteArray()
        buffer.reset()
        count = 0
        return result
    }
}

private fun closeQuietly(resource: Closeable?) {
    try {
        resource?.close()
    } catch (_: Throwable) {
    }
}

private const val MAX_REQUEST_BYTES = 24 * 1024 * 1024
private const val NEWLINE_BYTE: Byte = 10
