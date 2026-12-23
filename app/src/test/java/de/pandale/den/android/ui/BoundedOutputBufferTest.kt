package de.pandale.den.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BoundedOutputBufferTest {
    @Test
    fun appendWithinCapacityKeepsAllBytes() {
        val buffer = BoundedOutputBuffer(16)

        buffer.append("abc".toByteArray())
        buffer.append("def".toByteArray())

        assertEquals(6, buffer.sizeBytes())
        assertEquals("abcdef", buffer.snapshotText(16))
    }

    @Test
    fun appendBeyondCapacityDropsOldest() {
        val buffer = BoundedOutputBuffer(10)

        buffer.append("aaaaaa".toByteArray())
        buffer.append("bbbbbb".toByteArray())

        assertEquals(10, buffer.sizeBytes())
        assertEquals("aaaabbbbbb", buffer.snapshotText(10))
    }

    @Test
    fun singleChunkLargerThanCapacityKeepsOnlyTail() {
        val buffer = BoundedOutputBuffer(4)

        buffer.append("abcdefghij".toByteArray())

        assertEquals(4, buffer.sizeBytes())
        assertEquals("ghij", buffer.snapshotText(4))
    }

    @Test
    fun snapshotTextReturnsBoundedTail() {
        val buffer = BoundedOutputBuffer(64)
        buffer.append("abcdef".toByteArray())

        assertEquals("def", buffer.snapshotText(3))
        assertEquals("abcdef", buffer.snapshotText(64))
    }

    @Test
    fun snapshotTextWithNonPositiveLimitIsEmpty() {
        val buffer = BoundedOutputBuffer(8)
        buffer.append("abc".toByteArray())

        assertEquals("", buffer.snapshotText(0))
        assertEquals("", buffer.snapshotText(-1))
    }

    @Test
    fun emptyAppendIsIgnored() {
        val buffer = BoundedOutputBuffer(8)

        buffer.append(ByteArray(0))

        assertEquals(0, buffer.sizeBytes())
        assertEquals("", buffer.snapshotText(8))
    }

    @Test
    fun clearResetsBuffer() {
        val buffer = BoundedOutputBuffer(8)
        buffer.append("abc".toByteArray())

        buffer.clear()

        assertEquals(0, buffer.sizeBytes())
        assertEquals("", buffer.snapshotText(8))
    }

    @Test
    fun utf8ContentRoundTrips() {
        val buffer = BoundedOutputBuffer(64)
        val text = "h\u00e9llo w\u00f6rld"

        buffer.append(text.toByteArray(Charsets.UTF_8))

        assertEquals(text, buffer.snapshotText(64))
    }

    @Test
    fun neverExceedsCapacityAfterManyAppends() {
        val buffer = BoundedOutputBuffer(32)

        for (index in 0 until 100) {
            buffer.append(ByteArray(index % 7 + 1) { (index % 26 + 97).toByte() })
            assertTrue("size ${buffer.sizeBytes()} after append $index", buffer.sizeBytes() <= 32)
        }
    }
}
