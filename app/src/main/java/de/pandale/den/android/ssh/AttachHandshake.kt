package de.pandale.den.android.ssh

import de.pandale.den.android.core.ClaimedByOtherException
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal class AttachHandshake(
    private val input: ReceiveChannel<ByteArray>,
) {
    suspend fun await(): ByteArray {
        val pending = ByteArrayOutputStream()
        for (chunk in input) {
            pending.write(chunk)
            val bytes = pending.toByteArray()
            val readyAt = bytes.indexOf(READY_BYTES)
            val errorAt = bytes.indexOf(ERROR_BYTES)
            if (errorAt >= 0 && (readyAt < 0 || errorAt < readyAt)) {
                val payloadAt = errorAt + ERROR_BYTES.size
                val newlineAt = bytes.indexOf(NEWLINE, payloadAt)
                if (newlineAt >= 0) {
                    val end = if (newlineAt > payloadAt && bytes[newlineAt - 1] == CARRIAGE_RETURN) {
                        newlineAt - 1
                    } else {
                        newlineAt
                    }
                    val payload = bytes.copyOfRange(payloadAt, end).toString(Charsets.UTF_8)
                    throw failure(payload)
                }
            } else if (readyAt >= 0) {
                return bytes.copyOfRange(readyAt + READY_BYTES.size, bytes.size)
            }
            if (pending.size() > MAX_PENDING_BYTES) {
                throw SshTransportException("attach handshake exceeded $MAX_PENDING_BYTES bytes")
            }
        }
        throw SshTransportException("attach channel closed before readiness")
    }

    private fun failure(payload: String): IOException {
        val row = try {
            Json.parseToJsonElement(payload) as? JsonObject
        } catch (error: Throwable) {
            throw SshTransportException("invalid attach error handshake", error)
        } ?: throw SshTransportException("invalid attach error handshake")
        val code = (row["code"] as? JsonPrimitive)?.content
            ?: throw SshTransportException("attach error handshake has no code")
        val message = (row["message"] as? JsonPrimitive)?.content?.ifBlank { code } ?: code
        if (code == "claimed-by-other") {
            return ClaimedByOtherException(message)
        }
        return SshTransportException("den attach-existing failed: $code: $message")
    }

    internal companion object {
        const val READY_MARKER = "DEN_ATTACH_READY_V1:"
        const val ERROR_PREFIX = "DEN_ATTACH_ERROR_V1 "
        private const val MAX_PENDING_BYTES = 65536
        private val READY_BYTES = READY_MARKER.toByteArray(Charsets.US_ASCII)
        private val ERROR_BYTES = ERROR_PREFIX.toByteArray(Charsets.US_ASCII)
        private val NEWLINE = '\n'.code.toByte()
        private val CARRIAGE_RETURN = '\r'.code.toByte()
    }
}

private fun ByteArray.indexOf(pattern: ByteArray, start: Int = 0): Int {
    if (pattern.isEmpty()) return start
    if (start > size - pattern.size) return -1
    for (index in start..size - pattern.size) {
        var matched = true
        for (offset in pattern.indices) {
            if (this[index + offset] != pattern[offset]) {
                matched = false
                break
            }
        }
        if (matched) return index
    }
    return -1
}

private fun ByteArray.indexOf(value: Byte, start: Int): Int {
    for (index in start until size) {
        if (this[index] == value) return index
    }
    return -1
}
