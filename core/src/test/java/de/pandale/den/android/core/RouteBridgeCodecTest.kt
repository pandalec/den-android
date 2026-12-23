package de.pandale.den.android.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteBridgeCodecTest {
    @Test
    fun magicFixtureBytesAreExact() {
        val output = ByteArrayOutputStream()
        RouteBridgeCodec.writeMagic(output)
        assertArrayEquals(MAGIC_BYTES, output.toByteArray())

        val input = TrackingInputStream(wire(MAGIC_BYTES, header(1, 1, 0)))
        assertTrue(RouteBridgeCodec.readMagic(input))
        assertEquals(RouteBridgeCodec.MAGIC_SIZE, input.bytesRead)
        assertEquals(Frame.open(1), RouteBridgeCodec.readFrame(input))
        assertNull(RouteBridgeCodec.readFrame(input))
    }

    @Test
    fun frameFixtureBytesAreExact() {
        assertArrayEquals(
            byteArrayOf(1, 0, 0, 0, 1, 0, 0, 0, 0),
            encode(Frame.open(1)),
        )
        assertArrayEquals(
            byteArrayOf(2, 1, 2, 3, 4, 0, 0, 0, 2, 0xaa.toByte(), 0xbb.toByte()),
            encode(Frame.data(0x01020304L, byteArrayOf(0xaa.toByte(), 0xbb.toByte()))),
        )
        assertArrayEquals(
            byteArrayOf(3, 0, 0, 0, 7, 0, 0, 0, 0),
            encode(Frame.close(7)),
        )
        assertArrayEquals(
            byteArrayOf(4, 0, 0, 0, 9, 0, 0, 0, 3, 98, 97, 100),
            encode(Frame.error(9, "bad")),
        )
        assertArrayEquals(
            byteArrayOf(1, 0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0, 0, 0, 0),
            encode(Frame.open(RouteBridgeCodec.MAX_CONNECTION_ID)),
        )
    }

    @Test
    fun fixtureBytesDecodeToFrames() {
        assertEquals(Frame.open(1), decode(byteArrayOf(1, 0, 0, 0, 1, 0, 0, 0, 0)))
        assertEquals(
            Frame.data(0x01020304L, byteArrayOf(0xaa.toByte(), 0xbb.toByte())),
            decode(byteArrayOf(2, 1, 2, 3, 4, 0, 0, 0, 2, 0xaa.toByte(), 0xbb.toByte())),
        )
        assertEquals(Frame.close(7), decode(byteArrayOf(3, 0, 0, 0, 7, 0, 0, 0, 0)))
        assertEquals(
            Frame.error(9, "bad"),
            decode(byteArrayOf(4, 0, 0, 0, 9, 0, 0, 0, 3, 98, 97, 100)),
        )
    }

    @Test
    fun frameTypeCodesRoundtrip() {
        assertEquals(1, FrameType.OPEN.code)
        assertEquals(2, FrameType.DATA.code)
        assertEquals(3, FrameType.CLOSE.code)
        assertEquals(4, FrameType.ERROR.code)
        assertEquals(FrameType.OPEN, FrameType.fromCode(1))
        assertEquals(FrameType.DATA, FrameType.fromCode(2))
        assertEquals(FrameType.CLOSE, FrameType.fromCode(3))
        assertEquals(FrameType.ERROR, FrameType.fromCode(4))
        assertThrows(RouteBridgeException::class.java) { FrameType.fromCode(0) }
        assertThrows(RouteBridgeException::class.java) { FrameType.fromCode(5) }
        assertThrows(RouteBridgeException::class.java) { FrameType.fromCode(255) }
    }

    @Test
    fun allFrameTypesRoundtrip() {
        val frames = listOf(
            Frame.open(1),
            Frame.data(2, byteArrayOf(0, 1, 2, 0xff.toByte())),
            Frame.close(3),
            Frame.error(4, "failure"),
        )
        val output = ByteArrayOutputStream()
        RouteBridgeCodec.writeMagic(output)
        for (frame in frames) {
            RouteBridgeCodec.writeFrame(output, frame)
        }

        val input = ByteArrayInputStream(output.toByteArray())
        assertTrue(RouteBridgeCodec.readMagic(input))
        for (frame in frames) {
            assertEquals(frame, RouteBridgeCodec.readFrame(input))
        }
        assertNull(RouteBridgeCodec.readFrame(input))
    }

    @Test
    fun boundaryPayloadsRoundtrip() {
        val frames = listOf(
            Frame.data(1, byteArrayOf(7)),
            Frame.data(1, ByteArray(RouteBridgeCodec.MAX_DATA_BYTES) { 7 }),
            Frame.error(2, "x"),
            Frame.error(2, ByteArray(RouteBridgeCodec.MAX_ERROR_BYTES) { 'x'.code.toByte() }),
            Frame.open(RouteBridgeCodec.MAX_CONNECTION_ID),
            Frame.data(RouteBridgeCodec.MAX_CONNECTION_ID, byteArrayOf(1, 2, 3)),
            Frame.close(RouteBridgeCodec.MAX_CONNECTION_ID),
        )
        for (frame in frames) {
            assertEquals(frame, decode(encode(frame)))
        }
    }

    @Test
    fun multibyteUtf8ErrorMessagesRoundtrip() {
        val message = "caf\u00e9 \u20ac \ud83d\ude00"
        val frame = Frame.error(5, message)
        assertArrayEquals(message.toByteArray(StandardCharsets.UTF_8), frame.payload)
        assertEquals(frame, decode(encode(frame)))
    }

    @Test
    fun oneByteFragmentationDecodesMagicAndFrames() {
        val frames = listOf(
            Frame.open(1),
            Frame.data(0x10203040L, byteArrayOf(9, 8, 7)),
            Frame.error(2, "boom"),
            Frame.close(1),
        )
        val output = ByteArrayOutputStream()
        RouteBridgeCodec.writeMagic(output)
        for (frame in frames) {
            RouteBridgeCodec.writeFrame(output, frame)
        }

        val input = OneByteInputStream(output.toByteArray())
        assertTrue(RouteBridgeCodec.readMagic(input))
        for (frame in frames) {
            assertEquals(frame, RouteBridgeCodec.readFrame(input))
        }
        assertNull(RouteBridgeCodec.readFrame(input))
    }

    @Test
    fun badMagicIsRejected() {
        val badMagics = listOf(
            "DENRTE02".toByteArray(StandardCharsets.US_ASCII),
            "XENRTE01".toByteArray(StandardCharsets.US_ASCII),
            "denrte01".toByteArray(StandardCharsets.US_ASCII),
            ByteArray(RouteBridgeCodec.MAGIC_SIZE),
        )
        for (magic in badMagics) {
            assertThrows(RouteBridgeException::class.java) {
                RouteBridgeCodec.readMagic(ByteArrayInputStream(magic))
            }
        }
    }

    @Test
    fun unknownFrameTypesAreRejected() {
        assertInvalid(header(0, 1, 0))
        assertInvalid(header(5, 1, 0))
        assertInvalid(header(255, 1, 0))
    }

    @Test
    fun zeroConnectionIdsAreRejected() {
        assertInvalid(header(1, 0, 0))
        assertInvalid(header(2, 0, 1))
        assertInvalid(header(3, 0, 0))
        assertInvalid(header(4, 0, 1))
    }

    @Test
    fun invalidPayloadLengthsAreRejected() {
        assertInvalid(header(1, 1, 1))
        assertInvalid(header(3, 1, 1))
        assertInvalid(header(2, 1, 0))
        assertInvalid(header(4, 1, 0))
        assertInvalid(header(2, 1, RouteBridgeCodec.MAX_DATA_BYTES + 1L))
        assertInvalid(header(4, 1, RouteBridgeCodec.MAX_ERROR_BYTES + 1L))
    }

    @Test
    fun factoriesRejectInvalidFrames() {
        assertThrows(RouteBridgeException::class.java) { Frame.open(0) }
        assertThrows(RouteBridgeException::class.java) { Frame.close(0) }
        assertThrows(RouteBridgeException::class.java) { Frame.data(0, byteArrayOf(1)) }
        assertThrows(RouteBridgeException::class.java) { Frame.error(0, "x") }
        assertThrows(RouteBridgeException::class.java) { Frame.open(-1) }
        assertThrows(RouteBridgeException::class.java) { Frame.open(0x100000000L) }
        assertThrows(RouteBridgeException::class.java) { Frame.data(1, ByteArray(0)) }
        assertThrows(RouteBridgeException::class.java) { Frame.error(1, ByteArray(0)) }
        assertThrows(RouteBridgeException::class.java) {
            Frame.data(1, ByteArray(RouteBridgeCodec.MAX_DATA_BYTES + 1))
        }
        assertThrows(RouteBridgeException::class.java) {
            Frame.error(1, ByteArray(RouteBridgeCodec.MAX_ERROR_BYTES + 1))
        }
    }

    @Test
    fun invalidUtf8ErrorPayloadsAreRejected() {
        assertInvalid(wire(header(4, 1, 1), byteArrayOf(0xff.toByte())))
        assertInvalid(wire(header(4, 1, 1), byteArrayOf(0xc3.toByte())))
        assertInvalid(wire(header(4, 1, 2), byteArrayOf(0xc3.toByte(), 0x28)))
        assertInvalid(wire(header(4, 1, 3), byteArrayOf(0xe2.toByte(), 0x82.toByte(), 0x20)))
        assertThrows(RouteBridgeException::class.java) {
            Frame.error(1, byteArrayOf(0xff.toByte()))
        }
        assertThrows(RouteBridgeException::class.java) {
            Frame.error(1, byteArrayOf(0xc3.toByte(), 0x28))
        }
    }

    @Test
    fun writeRejectsInvalidFramesBeforeWriting() {
        val frames = listOf(
            Frame(FrameType.OPEN, 0, ByteArray(0)),
            Frame(FrameType.DATA, 1, ByteArray(0)),
            Frame(FrameType.OPEN, 1, byteArrayOf(1)),
            Frame(FrameType.CLOSE, 1, byteArrayOf(1)),
            Frame(FrameType.DATA, 1, ByteArray(RouteBridgeCodec.MAX_DATA_BYTES + 1)),
            Frame(FrameType.ERROR, 1, ByteArray(RouteBridgeCodec.MAX_ERROR_BYTES + 1)),
            Frame(FrameType.ERROR, 1, byteArrayOf(0xff.toByte())),
            Frame(FrameType.DATA, 0x100000000L, byteArrayOf(1)),
        )
        for (frame in frames) {
            val output = FlushTrackingOutputStream()
            assertThrows(RouteBridgeException::class.java) {
                RouteBridgeCodec.writeFrame(output, frame)
            }
            assertEquals(0, output.bytes.size())
            assertEquals(0, output.flushCount)
        }
    }

    @Test
    fun cleanEofIsDistinctFromTruncation() {
        val empty = ByteArrayInputStream(ByteArray(0))
        assertFalse(RouteBridgeCodec.readMagic(empty))
        assertNull(RouteBridgeCodec.readFrame(empty))

        val magicOnly = ByteArrayInputStream(MAGIC_BYTES)
        assertTrue(RouteBridgeCodec.readMagic(magicOnly))
        assertNull(RouteBridgeCodec.readFrame(magicOnly))

        assertThrows(EOFException::class.java) {
            RouteBridgeCodec.readMagic(
                ByteArrayInputStream("DEN".toByteArray(StandardCharsets.US_ASCII)),
            )
        }
        assertThrows(EOFException::class.java) {
            RouteBridgeCodec.readFrame(ByteArrayInputStream(byteArrayOf(2, 0, 0)))
        }
        assertThrows(EOFException::class.java) {
            RouteBridgeCodec.readFrame(ByteArrayInputStream(header(2, 1, 3)))
        }
        assertThrows(EOFException::class.java) {
            RouteBridgeCodec.readFrame(ByteArrayInputStream(wire(header(2, 1, 3), byteArrayOf(42))))
        }
        assertThrows(EOFException::class.java) {
            RouteBridgeCodec.readFrame(
                ByteArrayInputStream(wire(header(4, 1, 2), byteArrayOf(0xc3.toByte()))),
            )
        }
    }

    @Test
    fun oversizedPayloadsAreRejectedBeforeAllocation() {
        val headers = listOf(
            header(2, 1, 0xffffffffL),
            header(4, 1, 0xffffffffL),
            header(2, 1, 0x7fffffffL),
            header(2, 1, RouteBridgeCodec.MAX_DATA_BYTES + 1L),
            header(4, 1, RouteBridgeCodec.MAX_ERROR_BYTES + 1L),
        )
        for (header in headers) {
            val input = TrackingInputStream(header)
            assertThrows(RouteBridgeException::class.java) {
                RouteBridgeCodec.readFrame(input)
            }
            assertEquals(RouteBridgeCodec.HEADER_SIZE, input.bytesRead)
        }
    }

    @Test
    fun writesFlushEveryMagicAndFrame() {
        val output = FlushTrackingOutputStream()
        RouteBridgeCodec.writeMagic(output)
        assertEquals(1, output.flushCount)
        assertEquals(listOf(8), output.sizesAtFlush)

        RouteBridgeCodec.writeFrame(output, Frame.open(1))
        assertEquals(2, output.flushCount)
        assertEquals(listOf(8, 17), output.sizesAtFlush)

        RouteBridgeCodec.writeFrame(output, Frame.data(2, byteArrayOf(1, 2, 3)))
        assertEquals(3, output.flushCount)
        assertEquals(listOf(8, 17, 29), output.sizesAtFlush)

        assertArrayEquals(
            wire(
                MAGIC_BYTES,
                byteArrayOf(1, 0, 0, 0, 1, 0, 0, 0, 0),
                byteArrayOf(2, 0, 0, 0, 2, 0, 0, 0, 3, 1, 2, 3),
            ),
            output.bytes.toByteArray(),
        )
    }
}

private val MAGIC_BYTES = "DENRTE01".toByteArray(StandardCharsets.US_ASCII)

private fun header(type: Int, connectionId: Long, payloadLength: Long): ByteArray {
    val bytes = ByteArray(RouteBridgeCodec.HEADER_SIZE)
    bytes[0] = type.toByte()
    bytes[1] = (connectionId shr 24).toByte()
    bytes[2] = (connectionId shr 16).toByte()
    bytes[3] = (connectionId shr 8).toByte()
    bytes[4] = connectionId.toByte()
    bytes[5] = (payloadLength shr 24).toByte()
    bytes[6] = (payloadLength shr 16).toByte()
    bytes[7] = (payloadLength shr 8).toByte()
    bytes[8] = payloadLength.toByte()
    return bytes
}

private fun wire(vararg parts: ByteArray): ByteArray {
    val output = ByteArrayOutputStream()
    for (part in parts) {
        output.write(part)
    }
    return output.toByteArray()
}

private fun encode(frame: Frame): ByteArray {
    val output = ByteArrayOutputStream()
    RouteBridgeCodec.writeFrame(output, frame)
    return output.toByteArray()
}

private fun decode(bytes: ByteArray): Frame? {
    return RouteBridgeCodec.readFrame(ByteArrayInputStream(bytes))
}

private fun assertInvalid(bytes: ByteArray) {
    assertThrows(RouteBridgeException::class.java) {
        RouteBridgeCodec.readFrame(ByteArrayInputStream(bytes))
    }
}

private class OneByteInputStream(private val bytes: ByteArray) : InputStream() {
    private var position = 0

    override fun read(): Int {
        if (position >= bytes.size) return -1
        return bytes[position++].toInt() and 0xff
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (position >= bytes.size) return -1
        buffer[offset] = bytes[position++]
        return 1
    }
}

private class TrackingInputStream(bytes: ByteArray) : InputStream() {
    private val delegate = ByteArrayInputStream(bytes)
    var bytesRead = 0
        private set

    override fun read(): Int {
        val value = delegate.read()
        if (value >= 0) bytesRead += 1
        return value
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = delegate.read(buffer, offset, length)
        if (count > 0) bytesRead += count
        return count
    }
}

private class FlushTrackingOutputStream : OutputStream() {
    val bytes = ByteArrayOutputStream()
    var flushCount = 0
        private set
    val sizesAtFlush = mutableListOf<Int>()

    override fun write(value: Int) {
        bytes.write(value)
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        bytes.write(buffer, offset, length)
    }

    override fun flush() {
        flushCount += 1
        sizesAtFlush.add(bytes.size())
    }
}
