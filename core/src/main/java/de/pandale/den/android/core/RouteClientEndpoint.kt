package de.pandale.den.android.core

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.ArrayDeque
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class RouteClientEndpoint internal constructor(
    private val handler: suspend (JsonObject) -> JsonObject,
    private val closeHandler: (suspend (JsonObject, JsonObject) -> Boolean)?,
    private val afterClose: (suspend (Long) -> Unit)?,
    private val bufferedByteBudget: Long,
    private val outboundQueueFrames: Int,
) : Closeable {
    constructor(handler: suspend (JsonObject) -> JsonObject) : this(
        handler,
        null,
        null,
        DEFAULT_BUFFERED_BYTE_BUDGET,
        DEFAULT_OUTBOUND_QUEUE_FRAMES,
    )

    constructor(
        handler: suspend (JsonObject) -> JsonObject,
        closeHandler: suspend (JsonObject, JsonObject) -> Boolean,
        afterClose: (suspend (Long) -> Unit)? = null,
    ) : this(handler, closeHandler, afterClose, DEFAULT_BUFFERED_BYTE_BUDGET, DEFAULT_OUTBOUND_QUEUE_FRAMES)

    private val lock = Any()
    private val json = Json { }

    @Volatile
    private var closed = false
    @Volatile
    private var streamsClosedByClose = false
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
                if (!isSuppressedCloseError(error)) {
                    throw error
                }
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

    private fun isSuppressedCloseError(error: Throwable): Boolean {
        if (error is CancellationException || error is InterruptedIOException) {
            return synchronized(lock) { closed }
        }
        if (error !is IOException || error is RouteBridgeException) {
            return false
        }
        return synchronized(lock) { closed && streamsClosedByClose }
    }

    override fun close() {
        val resources = synchronized(lock) {
            if (closed) {
                null
            } else {
                closed = true
                if (activeInput != null || activeOutput != null) {
                    streamsClosedByClose = true
                }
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
        coroutineScope {
            val dataChannel = Channel<OutboundFrame>(outboundQueueFrames)
            val controlChannel = Channel<OutboundFrame>(CONTROL_QUEUE_FRAMES)
            val outbound = Outbound(dataChannel, controlChannel)
            val writer = launch { writerLoop(output, dataChannel, controlChannel) }
            supervisorScope {
                val registry = ConnectionRegistry(bufferedByteBudget)
                try {
                    readerLoop(input, outbound, registry, this)
                } finally {
                    registry.cancelAll()
                    dataChannel.close()
                    controlChannel.close()
                    writer.cancel()
                }
            }
        }
    }

    private suspend fun readerLoop(
        input: InputStream,
        outbound: Outbound,
        registry: ConnectionRegistry,
        scope: CoroutineScope,
    ) {
        while (true) {
            val frame = blocking { RouteBridgeCodec.readFrame(input) } ?: return
            when (frame.type) {
                FrameType.OPEN -> handleOpen(frame.connectionId, outbound, registry, scope)
                FrameType.DATA -> handleData(frame, outbound, registry)
                FrameType.CLOSE -> handleClose(frame.connectionId, outbound, registry)
                FrameType.ERROR -> handleHostError(frame.connectionId, registry)
            }
        }
    }

    private fun handleOpen(
        connectionId: Long,
        outbound: Outbound,
        registry: ConnectionRegistry,
        scope: CoroutineScope,
    ) {
        when (val result = registry.tryOpen(connectionId)) {
            is OpenResult.Opened -> {
                val connection = result.connection
                connection.job = scope.launch {
                    try {
                        connectionLoop(connection, outbound, registry)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        abortConnection(connection, "connection handler failed: ${error.message}", outbound, registry)
                    }
                }
            }

            is OpenResult.Duplicate -> {
                abortConnection(result.connection, "connection already open", outbound, registry)
            }

            is OpenResult.Rejected -> {
                outbound.trySendError(connectionId, result.message)
            }

            OpenResult.Ignored -> {
            }
        }
    }

    private fun handleData(frame: Frame, outbound: Outbound, registry: ConnectionRegistry) {
        val connection = registry.lookup(frame.connectionId)
        if (connection == null) {
            if (!registry.isRetired(frame.connectionId)) {
                outbound.trySendError(frame.connectionId, "unknown connection")
            }
            return
        }
        if (registry.isHostClosed(connection)) {
            abortConnection(connection, "data after host close", outbound, registry)
            return
        }
        if (registry.isAppClosing(connection)) {
            abortConnection(connection, "data after app close", outbound, registry)
            return
        }
        val payload = frame.payload
        var segmentStart = 0
        var index = 0
        while (index < payload.size) {
            if (payload[index] == NEWLINE_BYTE) {
                if (!appendSegment(connection, payload, segmentStart, index, outbound, registry)) return
                if (!enqueueCompletedLine(connection, outbound, registry)) return
                segmentStart = index + 1
            }
            index += 1
        }
        appendSegment(connection, payload, segmentStart, payload.size, outbound, registry)
    }

    private fun appendSegment(
        connection: Connection,
        payload: ByteArray,
        start: Int,
        end: Int,
        outbound: Outbound,
        registry: ConnectionRegistry,
    ): Boolean {
        val additional = end - start
        if (additional > MAX_REQUEST_BYTES - connection.lines.count()) {
            abortConnection(connection, "request line exceeds 24 MiB", outbound, registry)
            return false
        }
        val growth = connection.lines.growthFor(additional)
        if (growth > 0 && !registry.charge(connection, growth.toLong())) {
            abortConnection(connection, "buffer budget exceeded", outbound, registry)
            return false
        }
        connection.lines.append(payload, start, end)
        return true
    }

    private fun enqueueCompletedLine(
        connection: Connection,
        outbound: Outbound,
        registry: ConnectionRegistry,
    ): Boolean {
        val line = connection.lines.takeBuffer()
        if (!registry.charge(connection, INITIAL_BUFFER_BYTES.toLong())) {
            abortConnection(connection, "buffer budget exceeded", outbound, registry)
            return false
        }
        when (registry.tryEnqueueLine(connection, line)) {
            EnqueueResult.ENQUEUED -> return true
            EnqueueResult.APP_CLOSING -> abortConnection(connection, "data after app close", outbound, registry)
            EnqueueResult.FULL -> abortConnection(connection, "request queue overflow", outbound, registry)
        }
        return false
    }

    private fun handleClose(connectionId: Long, outbound: Outbound, registry: ConnectionRegistry) {
        val connection = registry.lookup(connectionId)
        if (connection == null) {
            if (!registry.isRetired(connectionId)) {
                outbound.trySendError(connectionId, "unknown connection")
            }
            return
        }
        if (registry.isHostClosed(connection)) return
        registry.markHostClosed(connection)
        if (registry.isAppClosing(connection)) return
        if (connection.lines.hasPartial()) {
            if (!enqueueCompletedLine(connection, outbound, registry)) return
        }
        if (!registry.tryEnqueueHostClose(connection)) {
            abortConnection(connection, "request queue overflow", outbound, registry)
        }
    }

    private fun handleHostError(connectionId: Long, registry: ConnectionRegistry) {
        val connection = registry.lookup(connectionId) ?: return
        connection.job?.cancel()
        registry.retire(connection)
    }

    private fun abortConnection(
        connection: Connection,
        message: String,
        outbound: Outbound,
        registry: ConnectionRegistry,
    ) {
        connection.job?.cancel()
        registry.retire(connection)
        if (registry.tryMarkTerminal(connection)) {
            outbound.trySendError(connection.id, message)
        }
    }

    private suspend fun connectionLoop(connection: Connection, outbound: Outbound, registry: ConnectionRegistry) {
        while (true) {
            when (val message = connection.inbound.receive()) {
                is InboundMessage.Line -> {
                    val line = message.buffer
                    var closeRequested = false
                    try {
                        try {
                            val result = handleLine(line)
                            val request = result.request
                            val ch = closeHandler
                            closeRequested = request != null && ch != null && ch(request, result.reply)
                            sendReply(connection.id, result.reply, outbound)
                            if (closeRequested) {
                                drainQueuedLines(connection, outbound, registry)
                                val ack = CompletableDeferred<Unit>()
                                sendTerminalClose(connection, outbound, registry, ack)
                                ack.await()
                                registry.retire(connection)
                            }
                        } catch (error: CancellationException) {
                            if (!currentCoroutineContext().isActive) throw error
                            abortConnection(connection, "handler cancelled: ${error.message}", outbound, registry)
                            return
                        }
                    } finally {
                        registry.releaseLine(connection, line.array.size.toLong())
                    }
                    if (closeRequested) {
                        val ac = afterClose
                        if (ac != null) {
                            try {
                                ac(connection.id)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Throwable) {
                            }
                        }
                        return
                    }
                }

                InboundMessage.HostClose -> {
                    sendTerminalClose(connection, outbound, registry, null)
                    registry.retire(connection)
                    return
                }
            }
        }
    }

    private suspend fun drainQueuedLines(connection: Connection, outbound: Outbound, registry: ConnectionRegistry) {
        while (true) {
            when (val step = registry.drainStep(connection)) {
                is DrainStep.Message -> {
                    when (val message = step.message) {
                        is InboundMessage.Line -> {
                            val line = message.buffer
                            try {
                                val result = handleLine(line)
                                sendReply(connection.id, result.reply, outbound)
                            } finally {
                                registry.releaseLine(connection, line.array.size.toLong())
                            }
                        }

                        InboundMessage.HostClose -> return
                    }
                }

                DrainStep.Closing -> return
            }
        }
    }

    private suspend fun sendTerminalClose(
        connection: Connection,
        outbound: Outbound,
        registry: ConnectionRegistry,
        ack: CompletableDeferred<Unit>?,
    ) {
        outbound.data.send(OutboundFrame(Frame.close(connection.id), ack))
        registry.markTerminal(connection)
    }

    private class LineResult(val request: JsonObject?, val reply: JsonObject)

    private suspend fun handleLine(line: LineBuffer): LineResult {
        val request = try {
            val text = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(line.array, 0, line.length))
                .toString()
            json.parseToJsonElement(text) as? JsonObject
                ?: throw IOException("route request must be a JSON object")
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            return LineResult(null, ioError(error.message ?: error.javaClass.simpleName))
        }
        val reply = try {
            handler(request)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            ioError(error.message ?: error.javaClass.simpleName)
        }
        return LineResult(request, reply)
    }

    private fun ioError(message: String): JsonObject {
        return buildJsonObject {
            put("err", buildJsonObject {
                put("code", "io")
                put("message", capMessage(message))
            })
        }
    }

    private fun capMessage(message: String): String {
        if (message.length <= MAX_IO_ERROR_CHARS) return message
        var end = MAX_IO_ERROR_CHARS
        if (message[end - 1].isHighSurrogate()) end -= 1
        return message.substring(0, end)
    }

    private suspend fun sendReply(connectionId: Long, reply: JsonObject, outbound: Outbound) {
        val payload = if (estimateReplyBytes(reply) > MAX_REPLY_BYTES.toLong()) {
            oversizedReplyPayload()
        } else {
            val bytes = (reply.toString() + "\n").toByteArray(StandardCharsets.UTF_8)
            if (bytes.size > MAX_REPLY_BYTES) oversizedReplyPayload() else bytes
        }
        var offset = 0
        while (offset < payload.size) {
            val end = minOf(offset + RouteBridgeCodec.MAX_DATA_BYTES, payload.size)
            outbound.data.send(OutboundFrame(Frame(FrameType.DATA, connectionId, payload.copyOfRange(offset, end))))
            offset = end
        }
    }

    private fun oversizedReplyPayload(): ByteArray {
        return (ioError("reply exceeds maximum size").toString() + "\n").toByteArray(StandardCharsets.UTF_8)
    }

    private fun estimateReplyBytes(element: JsonElement): Long {
        return when (element) {
            is JsonObject -> element.entries.sumOf { entry ->
                entry.key.length + 8L + estimateReplyBytes(entry.value)
            }
            is JsonArray -> element.sumOf { item -> estimateReplyBytes(item) + 2L }
            is JsonPrimitive -> if (element.isString) {
                element.content.length * 2L + 2L
            } else {
                element.content.length + 1L
            }
        }
    }

    private suspend fun writerLoop(
        output: OutputStream,
        data: ReceiveChannel<OutboundFrame>,
        control: ReceiveChannel<OutboundFrame>,
    ) {
        try {
            while (true) {
                val priority = control.tryReceive().getOrNull()
                if (priority != null) {
                    writeOut(output, priority)
                    continue
                }
                val frame = data.tryReceive().getOrNull()
                if (frame != null) {
                    writeOut(output, frame)
                    continue
                }
                select<Unit> {
                    control.onReceive { writeOut(output, it) }
                    data.onReceive { writeOut(output, it) }
                }
            }
        } catch (_: ClosedReceiveChannelException) {
        }
    }

    private suspend fun writeOut(output: OutputStream, outbound: OutboundFrame) {
        blocking { RouteBridgeCodec.writeFrame(output, outbound.frame) }
        outbound.ack?.complete(Unit)
    }

    private suspend fun <T> blocking(block: () -> T): T {
        return runInterruptible(Dispatchers.IO) { block() }
    }
}

private class Outbound(
    val data: SendChannel<OutboundFrame>,
    val control: SendChannel<OutboundFrame>,
) {
    fun trySendError(connectionId: Long, message: String) {
        control.trySend(OutboundFrame(errorFrame(connectionId, message)))
    }
}

private class OutboundFrame(val frame: Frame, val ack: CompletableDeferred<Unit>? = null)

private class Connection(val id: Long) {
    val inbound = Channel<InboundMessage>(MAX_QUEUED_LINES)
    val lines = RequestLines()
    var chargedBytes = 0L
    var releasedAll = false
    var hostClosed = false
    var appClosing = false
    var terminalEnqueued = false
    var job: Job? = null
}

private sealed interface InboundMessage {
    class Line(val buffer: LineBuffer) : InboundMessage
    object HostClose : InboundMessage
}

private enum class EnqueueResult {
    ENQUEUED,
    APP_CLOSING,
    FULL,
}

private sealed interface DrainStep {
    class Message(val message: InboundMessage) : DrainStep
    object Closing : DrainStep
}

private sealed interface OpenResult {
    class Opened(val connection: Connection) : OpenResult
    class Duplicate(val connection: Connection) : OpenResult
    class Rejected(val message: String) : OpenResult
    object Ignored : OpenResult
}

private class LineBuffer(val array: ByteArray, val length: Int)

private class ConnectionRegistry(private val byteBudget: Long) {
    private val lock = Any()
    private val active = LinkedHashMap<Long, Connection>()
    private val retiredOrder = ArrayDeque<Long>()
    private val retiredSet = HashSet<Long>()
    private var usedBytes = 0L

    fun tryOpen(connectionId: Long): OpenResult = synchronized(lock) {
        val existing = active[connectionId]
        when {
            existing != null -> OpenResult.Duplicate(existing)
            retiredSet.contains(connectionId) -> OpenResult.Ignored
            active.size >= MAX_ACTIVE_CONNECTIONS -> OpenResult.Rejected("too many connections")
            usedBytes + INITIAL_BUFFER_BYTES > byteBudget -> OpenResult.Rejected("buffer budget exceeded")
            else -> {
                val connection = Connection(connectionId)
                usedBytes += INITIAL_BUFFER_BYTES
                connection.chargedBytes = INITIAL_BUFFER_BYTES.toLong()
                active[connectionId] = connection
                OpenResult.Opened(connection)
            }
        }
    }

    fun lookup(connectionId: Long): Connection? = synchronized(lock) {
        active[connectionId]
    }

    fun isRetired(connectionId: Long): Boolean = synchronized(lock) {
        retiredSet.contains(connectionId)
    }

    fun isHostClosed(connection: Connection): Boolean = synchronized(lock) {
        connection.hostClosed
    }

    fun markHostClosed(connection: Connection) {
        synchronized(lock) {
            connection.hostClosed = true
        }
    }

    fun charge(connection: Connection, bytes: Long): Boolean = synchronized(lock) {
        if (connection.releasedAll) {
            false
        } else if (usedBytes + bytes > byteBudget) {
            false
        } else {
            usedBytes += bytes
            connection.chargedBytes += bytes
            true
        }
    }

    fun releaseLine(connection: Connection, bytes: Long) {
        synchronized(lock) {
            if (connection.releasedAll) return@synchronized
            usedBytes -= bytes
            connection.chargedBytes -= bytes
        }
    }

    fun retire(connection: Connection): Boolean = synchronized(lock) {
        releaseAllLocked(connection)
        if (active.remove(connection.id) == null) {
            false
        } else {
            retiredSet.add(connection.id)
            retiredOrder.addLast(connection.id)
            while (retiredOrder.size > MAX_RETIRED_IDS) {
                retiredSet.remove(retiredOrder.removeFirst())
            }
            true
        }
    }

    fun tryEnqueueLine(connection: Connection, line: LineBuffer): EnqueueResult = synchronized(lock) {
        when {
            connection.appClosing -> EnqueueResult.APP_CLOSING
            connection.inbound.trySend(InboundMessage.Line(line)).isSuccess -> EnqueueResult.ENQUEUED
            else -> EnqueueResult.FULL
        }
    }

    fun tryEnqueueHostClose(connection: Connection): Boolean = synchronized(lock) {
        if (connection.appClosing) {
            true
        } else {
            connection.inbound.trySend(InboundMessage.HostClose).isSuccess
        }
    }

    fun isAppClosing(connection: Connection): Boolean = synchronized(lock) {
        connection.appClosing
    }

    fun drainStep(connection: Connection): DrainStep = synchronized(lock) {
        if (connection.appClosing) {
            DrainStep.Closing
        } else {
            val result = connection.inbound.tryReceive()
            if (result.isSuccess) {
                DrainStep.Message(result.getOrThrow())
            } else {
                connection.appClosing = true
                DrainStep.Closing
            }
        }
    }

    fun markTerminal(connection: Connection) {
        synchronized(lock) {
            connection.terminalEnqueued = true
        }
    }

    fun tryMarkTerminal(connection: Connection): Boolean = synchronized(lock) {
        if (connection.terminalEnqueued) {
            false
        } else {
            connection.terminalEnqueued = true
            true
        }
    }

    fun cancelAll() {
        val connections = synchronized(lock) {
            val copy = active.values.toList()
            active.clear()
            copy.forEach { connection -> releaseAllLocked(connection) }
            copy
        }
        connections.forEach { connection -> connection.job?.cancel() }
    }

    private fun releaseAllLocked(connection: Connection) {
        if (connection.releasedAll) return
        connection.releasedAll = true
        usedBytes -= connection.chargedBytes
        connection.chargedBytes = 0
    }
}

private class RequestLines {
    private var buffer = ByteArray(INITIAL_BUFFER_BYTES)
    private var count = 0

    fun count(): Int = count

    fun hasPartial(): Boolean = count > 0

    fun growthFor(additional: Int): Int {
        val needed = count + additional
        if (needed <= buffer.size) return 0
        var capacity = buffer.size
        while (capacity < needed) capacity = nextCapacity(capacity)
        return capacity - buffer.size
    }

    fun append(payload: ByteArray, start: Int, end: Int) {
        val length = end - start
        if (length <= 0) return
        val needed = count + length
        if (needed > buffer.size) {
            var capacity = buffer.size
            while (capacity < needed) capacity = nextCapacity(capacity)
            buffer = buffer.copyOf(capacity)
        }
        payload.copyInto(buffer, count, start, end)
        count = needed
    }

    fun takeBuffer(): LineBuffer {
        val line = LineBuffer(buffer, count)
        buffer = ByteArray(INITIAL_BUFFER_BYTES)
        count = 0
        return line
    }
}

private fun nextCapacity(capacity: Int): Int {
    return if (capacity < GROWTH_THRESHOLD_BYTES) capacity * 2 else capacity + GROWTH_STEP_BYTES
}

private fun errorFrame(connectionId: Long, message: String): Frame {
    var bytes = message.toByteArray(StandardCharsets.UTF_8)
    if (bytes.size > RouteBridgeCodec.MAX_ERROR_BYTES) {
        var end = RouteBridgeCodec.MAX_ERROR_BYTES
        while (end > 0 && (bytes[end].toInt() and 0xc0) == 0x80) end -= 1
        bytes = bytes.copyOf(end)
    }
    if (bytes.isEmpty()) bytes = "error".toByteArray(StandardCharsets.UTF_8)
    return Frame.error(connectionId, bytes)
}

private fun closeQuietly(resource: Closeable?) {
    try {
        resource?.close()
    } catch (_: Throwable) {
    }
}

private const val MAX_REQUEST_BYTES = 24 * 1024 * 1024
private const val NEWLINE_BYTE: Byte = 10
private const val MAX_ACTIVE_CONNECTIONS = 64
private const val MAX_RETIRED_IDS = 64
private const val MAX_QUEUED_LINES = 64
private const val CONTROL_QUEUE_FRAMES = 64
private const val INITIAL_BUFFER_BYTES = 8 * 1024
private const val GROWTH_THRESHOLD_BYTES = 1024 * 1024
private const val GROWTH_STEP_BYTES = 1024 * 1024
private const val MAX_IO_ERROR_CHARS = 1024
private const val MAX_REPLY_BYTES = 1024 * 1024
internal const val DEFAULT_BUFFERED_BYTE_BUDGET: Long = 32L * 1024 * 1024
internal const val DEFAULT_OUTBOUND_QUEUE_FRAMES: Int = 256
