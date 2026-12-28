package de.pandale.den.android.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class RouteBridgeCodecPropertyTest {
    @Test
    fun validFramesRoundtripAcrossDeterministicProperties() {
        val random = Random(0x42c0decL)
        repeat(500) {
            val type = FrameType.entries[random.nextInt(FrameType.entries.size)]
            val connectionId = random.nextLong(RouteBridgeCodec.MAX_CONNECTION_ID) + 1
            val frame = when (type) {
                FrameType.OPEN -> Frame.open(connectionId)
                FrameType.CLOSE -> Frame.close(connectionId)
                FrameType.DATA -> Frame.data(
                    connectionId,
                    ByteArray(random.nextInt(1, 4097)) { random.nextInt(256).toByte() },
                )
                FrameType.ERROR -> Frame.error(
                    connectionId,
                    ByteArray(random.nextInt(1, 1025)) { 'x'.code.toByte() },
                )
            }
            val output = ByteArrayOutputStream()

            RouteBridgeCodec.writeFrame(output, frame)

            assertEquals(
                frame,
                RouteBridgeCodec.readFrame(ByteArrayInputStream(output.toByteArray())),
            )
        }
    }

    @Test
    fun arbitraryBytesAreRejectedOrDecodeToValidFrames() {
        val random = Random(0xbad5eedL)
        repeat(1000) {
            val bytes = ByteArray(random.nextInt(0, 257)) { random.nextInt(256).toByte() }
            try {
                val frame = RouteBridgeCodec.readFrame(ByteArrayInputStream(bytes))
                if (frame != null) {
                    val output = ByteArrayOutputStream()
                    RouteBridgeCodec.writeFrame(output, frame)
                    assertEquals(
                        frame,
                        RouteBridgeCodec.readFrame(ByteArrayInputStream(output.toByteArray())),
                    )
                }
            } catch (_: RouteBridgeException) {
            } catch (_: EOFException) {
            }
        }
    }
}
