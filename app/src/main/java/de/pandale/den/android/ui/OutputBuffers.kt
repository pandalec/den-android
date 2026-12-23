package de.pandale.den.android.ui

import java.io.ByteArrayOutputStream

class BoundedOutputBuffer(private val capacityBytes: Int) {
    private val chunks = ArrayDeque<ByteArray>()
    private var totalBytes = 0

    init {
        require(capacityBytes > 0) { "capacity must be positive" }
    }

    @Synchronized
    fun append(data: ByteArray) {
        if (data.isEmpty()) {
            return
        }
        if (data.size >= capacityBytes) {
            chunks.clear()
            chunks.addLast(data.copyOfRange(data.size - capacityBytes, data.size))
            totalBytes = capacityBytes
            return
        }
        chunks.addLast(data.copyOf())
        totalBytes += data.size
        while (totalBytes > capacityBytes) {
            val first = chunks.first()
            val excess = totalBytes - capacityBytes
            chunks.removeFirst()
            if (first.size <= excess) {
                totalBytes -= first.size
            } else {
                chunks.addFirst(first.copyOfRange(excess, first.size))
                totalBytes -= excess
            }
        }
    }

    @Synchronized
    fun sizeBytes(): Int = totalBytes

    @Synchronized
    fun snapshotText(maxBytes: Int): String {
        if (maxBytes <= 0 || totalBytes == 0) {
            return ""
        }
        val tail = ArrayDeque<ByteArray>()
        var remaining = maxBytes
        for (index in chunks.size - 1 downTo 0) {
            if (remaining <= 0) break
            val chunk = chunks[index]
            val take = minOf(chunk.size, remaining)
            tail.addFirst(chunk.copyOfRange(chunk.size - take, chunk.size))
            remaining -= take
        }
        val out = ByteArrayOutputStream(minOf(totalBytes, maxBytes))
        for (chunk in tail) {
            out.write(chunk, 0, chunk.size)
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    @Synchronized
    fun clear() {
        chunks.clear()
        totalBytes = 0
    }
}

class LegOutputBuffers(private val capacityBytes: Int) {
    private val buffers = mutableMapOf<String, BoundedOutputBuffer>()

    @Synchronized
    fun append(session: String, data: ByteArray) {
        buffers.getOrPut(session) { BoundedOutputBuffer(capacityBytes) }.append(data)
    }

    @Synchronized
    fun snapshotText(session: String, maxBytes: Int): String {
        return buffers[session]?.snapshotText(maxBytes) ?: ""
    }

    @Synchronized
    fun sizeBytes(session: String): Int {
        return buffers[session]?.sizeBytes() ?: 0
    }

    @Synchronized
    fun sessionCount(): Int = buffers.size

    @Synchronized
    fun clear() {
        buffers.clear()
    }
}
