package de.pandale.den.android.core

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

class RouteBridgeException(message: String, cause: Throwable? = null) : IOException(message, cause)

enum class FrameType(val code: Int) {
    OPEN(1),
    DATA(2),
    CLOSE(3),
    ERROR(4);

    companion object {
        fun fromCode(code: Int): FrameType {
            return entries.firstOrNull { it.code == code }
                ?: throw RouteBridgeException("unknown frame type $code")
        }
    }
}

class Frame internal constructor(
    val type: FrameType,
    val connectionId: Long,
    val payload: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Frame) return false
        return type == other.type &&
            connectionId == other.connectionId &&
            payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = type.hashCode()
        result = 31 * result + connectionId.hashCode()
        result = 31 * result + payload.contentHashCode()
        return result
    }

    override fun toString(): String {
        return "Frame(type=$type, connectionId=$connectionId, payloadBytes=${payload.size})"
    }

    companion object {
        fun open(connectionId: Long): Frame {
            return create(FrameType.OPEN, connectionId, ByteArray(0))
        }

        fun data(connectionId: Long, payload: ByteArray): Frame {
            return create(FrameType.DATA, connectionId, payload.copyOf())
        }

        fun close(connectionId: Long): Frame {
            return create(FrameType.CLOSE, connectionId, ByteArray(0))
        }

        fun error(connectionId: Long, message: String): Frame {
            return create(FrameType.ERROR, connectionId, message.toByteArray(StandardCharsets.UTF_8))
        }

        fun error(connectionId: Long, payload: ByteArray): Frame {
            return create(FrameType.ERROR, connectionId, payload.copyOf())
        }

        private fun create(type: FrameType, connectionId: Long, payload: ByteArray): Frame {
            RouteBridgeCodec.validateHeader(type, connectionId, payload.size.toLong())
            if (type == FrameType.ERROR) {
                RouteBridgeCodec.requireUtf8(payload)
            }
            return Frame(type, connectionId, payload)
        }
    }
}

object RouteBridgeCodec {
    const val MAGIC_SIZE = 8
    const val HEADER_SIZE = 9
    const val MAX_DATA_BYTES = 65536
    const val MAX_ERROR_BYTES = 1024
    const val MAX_CONNECTION_ID = 0xffffffffL

    private val MAGIC = "DENRTE01".toByteArray(StandardCharsets.US_ASCII)

    fun readMagic(input: InputStream): Boolean {
        val magic = ByteArray(MAGIC_SIZE)
        val first = input.read()
        if (first < 0) return false
        magic[0] = first.toByte()
        readFully(input, magic, 1, MAGIC_SIZE - 1)
        if (!magic.contentEquals(MAGIC)) {
            throw RouteBridgeException("route bridge magic mismatch")
        }
        return true
    }

    fun writeMagic(output: OutputStream) {
        output.write(MAGIC)
        output.flush()
    }

    fun readFrame(input: InputStream): Frame? {
        val header = ByteArray(HEADER_SIZE)
        val first = input.read()
        if (first < 0) return null
        header[0] = first.toByte()
        readFully(input, header, 1, HEADER_SIZE - 1)
        val type = FrameType.fromCode(header[0].toInt() and 0xff)
        val connectionId = readU32(header, 1)
        val payloadLength = readU32(header, 5)
        validateHeader(type, connectionId, payloadLength)
        val payload = ByteArray(payloadLength.toInt())
        if (payload.isNotEmpty()) {
            readFully(input, payload, 0, payload.size)
        }
        if (type == FrameType.ERROR) {
            requireUtf8(payload)
        }
        return Frame(type, connectionId, payload)
    }

    fun writeFrame(output: OutputStream, frame: Frame) {
        validateHeader(frame.type, frame.connectionId, frame.payload.size.toLong())
        if (frame.type == FrameType.ERROR) {
            requireUtf8(frame.payload)
        }
        val header = ByteArray(HEADER_SIZE)
        header[0] = frame.type.code.toByte()
        writeU32(header, 1, frame.connectionId)
        writeU32(header, 5, frame.payload.size.toLong())
        output.write(header)
        output.write(frame.payload)
        output.flush()
    }

    internal fun validateHeader(type: FrameType, connectionId: Long, payloadLength: Long) {
        if (connectionId < 1 || connectionId > MAX_CONNECTION_ID) {
            throw RouteBridgeException("connection id must be a nonzero u32")
        }
        when (type) {
            FrameType.OPEN, FrameType.CLOSE -> {
                if (payloadLength != 0L) {
                    throw RouteBridgeException("${type.name} payload must be empty")
                }
            }
            FrameType.DATA -> {
                if (payloadLength < 1 || payloadLength > MAX_DATA_BYTES) {
                    throw RouteBridgeException("DATA payload length must be in 1..$MAX_DATA_BYTES")
                }
            }
            FrameType.ERROR -> {
                if (payloadLength < 1 || payloadLength > MAX_ERROR_BYTES) {
                    throw RouteBridgeException("ERROR payload length must be in 1..$MAX_ERROR_BYTES")
                }
            }
        }
    }

    internal fun requireUtf8(payload: ByteArray) {
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        try {
            decoder.decode(ByteBuffer.wrap(payload))
        } catch (error: CharacterCodingException) {
            throw RouteBridgeException("ERROR payload is not valid UTF-8", error)
        }
    }

    private fun readFully(input: InputStream, buffer: ByteArray, offset: Int, length: Int) {
        var read = 0
        while (read < length) {
            val count = input.read(buffer, offset + read, length - read)
            if (count < 0) {
                throw EOFException("truncated route bridge stream: $read of $length bytes read")
            }
            read += count
        }
    }

    private fun readU32(buffer: ByteArray, offset: Int): Long {
        return ((buffer[offset].toLong() and 0xff) shl 24) or
            ((buffer[offset + 1].toLong() and 0xff) shl 16) or
            ((buffer[offset + 2].toLong() and 0xff) shl 8) or
            (buffer[offset + 3].toLong() and 0xff)
    }

    private fun writeU32(buffer: ByteArray, offset: Int, value: Long) {
        buffer[offset] = (value shr 24).toByte()
        buffer[offset + 1] = (value shr 16).toByte()
        buffer[offset + 2] = (value shr 8).toByte()
        buffer[offset + 3] = value.toByte()
    }
}
