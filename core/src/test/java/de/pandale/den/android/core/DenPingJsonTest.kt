package de.pandale.den.android.core

import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DenPingJsonTest {
    @Test
    fun parsesFullReplyAndAcceptsAttachExisting() {
        val ping = DenPingJson.parse(
            """{"protocol_version":2,"protocol_min":2,"version":"0.10.9","backend":"niri","compositor":true,"runtime_dir":"/run/user/1000","capabilities":63,"arch":"x86_64","future_field":"ignored"}""",
        )

        assertEquals(DenPing(2, 2, "0.10.9", "niri", true, 63), ping)
        assertTrue(ping.supportsAttachExisting())
        assertTrue(ping.supportsAttachReady())
    }

    @Test
    fun missingMinDefaultsAndMissingOrNullCapabilitiesFailClosed() {
        val missing = DenPingJson.parse(
            """{"protocol_version":2,"version":"0.10.9","backend":"none","compositor":false}""",
        )
        val nullCapabilities = DenPingJson.parse(
            """{"protocol_version":2,"version":"0.10.9","backend":"none","compositor":false,"capabilities":null}""",
        )

        for (ping in listOf(missing, nullCapabilities)) {
            assertEquals(DenPing.PROTOCOL_MIN, ping.protocolMin)
            assertNull(ping.capabilities)
            assertFalse(ping.supportsAttachExisting())
            assertFalse(ping.supportsAttachReady())
        }
    }

    @Test
    fun attachExistingRequiresItsExactCapabilityBit() {
        val without = DenPingJson.parse(
            """{"protocol_version":2,"protocol_min":2,"version":"0.10.9","backend":"none","compositor":false,"capabilities":15}""",
        )
        val with = DenPingJson.parse(
            """{"protocol_version":2,"protocol_min":2,"version":"0.10.9","backend":"none","compositor":false,"capabilities":16}""",
        )

        assertEquals(16L, DenPing.ATTACH_EXISTING)
        assertFalse(without.supportsAttachExisting())
        assertTrue(with.supportsAttachExisting())
    }

    @Test
    fun attachReadyRequiresItsExactCapabilityBit() {
        val without = DenPingJson.parse(
            """{"protocol_version":2,"protocol_min":2,"version":"0.10.9","backend":"none","compositor":false,"capabilities":16}""",
        )
        val with = DenPingJson.parse(
            """{"protocol_version":2,"protocol_min":2,"version":"0.10.9","backend":"none","compositor":false,"capabilities":32}""",
        )

        assertEquals(32L, DenPing.ATTACH_READY)
        assertFalse(without.supportsAttachReady())
        assertTrue(with.supportsAttachReady())
    }

    @Test
    fun protocolRangesMatchDen() {
        val cases = listOf(
            Triple(1L, 1L, false),
            Triple(1L, 2L, true),
            Triple(1L, 5L, true),
            Triple(2L, 2L, true),
            Triple(2L, 5L, true),
            Triple(3L, 5L, false),
            Triple(1L, 0L, false),
        )

        for ((min, max, expected) in cases) {
            val ping = DenPing(
                protocolVersion = max,
                protocolMin = min,
                version = "test",
                backend = "none",
                compositor = false,
                capabilities = DenPing.ATTACH_EXISTING,
            )
            assertEquals("min=$min max=$max", expected, ping.supportsAttachExisting())
        }
    }

    @Test
    fun malformedOrWrongTypeRepliesFailClosed() {
        val inputs = listOf(
            "{}",
            """{"protocol_version":"2","version":"0.10.9","backend":"none","compositor":false,"capabilities":16}""",
            """{"protocol_version":2,"protocol_min":null,"version":"0.10.9","backend":"none","compositor":false,"capabilities":16}""",
            """{"protocol_version":2,"version":"0.10.9","backend":"none","capabilities":16}""",
            """{"protocol_version":2,"version":"0.10.9","backend":"none","compositor":"false","capabilities":16}""",
            """{"protocol_version":2,"version":"0.10.9","backend":"none","compositor":false,"capabilities":"16"}""",
            """{"protocol_version":2,"version":"0.10.9","backend":"none","compositor":false,"capabilities":4294967296}""",
            """{"protocol_version":-1,"version":"0.10.9","backend":"none","compositor":false,"capabilities":16}""",
            "[]",
        )

        for (input in inputs) {
            assertThrows("input: $input", SerializationException::class.java) {
                DenPingJson.parse(input)
            }
        }
    }
}
