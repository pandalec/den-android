package de.pandale.den.android.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LegOutputBuffersTest {
    @Test
    fun keepsIndependentPerSessionBuffers() {
        val buffers = LegOutputBuffers(16)

        buffers.append("one", "aaa".toByteArray())
        buffers.append("two", "bbb".toByteArray())

        assertEquals("aaa", buffers.snapshotText("one", 16))
        assertEquals("bbb", buffers.snapshotText("two", 16))
        assertEquals(2, buffers.sessionCount())
    }

    @Test
    fun overflowInOneSessionDoesNotAffectOther() {
        val buffers = LegOutputBuffers(4)

        buffers.append("one", "abcdefgh".toByteArray())
        buffers.append("two", "xy".toByteArray())

        assertEquals(4, buffers.sizeBytes("one"))
        assertEquals("efgh", buffers.snapshotText("one", 4))
        assertEquals("xy", buffers.snapshotText("two", 4))
        assertEquals(2, buffers.sizeBytes("two"))
    }

    @Test
    fun unknownSessionSnapshotIsEmpty() {
        val buffers = LegOutputBuffers(8)

        assertEquals("", buffers.snapshotText("missing", 8))
        assertEquals(0, buffers.sizeBytes("missing"))
        assertEquals(0, buffers.sessionCount())
    }

    @Test
    fun clearRemovesAllSessions() {
        val buffers = LegOutputBuffers(8)
        buffers.append("one", "aaa".toByteArray())
        buffers.append("two", "bbb".toByteArray())

        buffers.clear()

        assertEquals(0, buffers.sessionCount())
        assertEquals("", buffers.snapshotText("one", 8))
        assertEquals("", buffers.snapshotText("two", 8))
    }
}
