package de.pandale.den.android.ssh

import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class OpenSshPublicKeyTest {
    @Test
    fun parsesSingleLineWithWhitespaceAndComment() {
        val wire = byteArrayOf(0, 1, 2, 127, -128, -1)
        val encoded = Base64.getEncoder().encodeToString(wire)

        val key = OpenSshPublicKey.parse("  ssh-ed25519   $encoded  den-c root@example  ")

        assertEquals("ssh-ed25519", key.type)
        assertArrayEquals(wire, key.encoded)
    }

    @Test
    fun acceptsReasonableAlgorithmTokens() {
        val algorithms = listOf(
            "ssh-rsa",
            "ssh-ed25519",
            "ecdsa-sha2-nistp256",
            "sk-ssh-ed25519@openssh.com",
            "ssh-ed25519-cert-v01@openssh.com",
            "Custom_Algorithm+1@example",
        )

        for (algorithm in algorithms) {
            val key = OpenSshPublicKey.parse("$algorithm AQID")
            assertEquals(algorithm, key.type)
            assertArrayEquals(byteArrayOf(1, 2, 3), key.encoded)
        }
    }

    @Test
    fun decodesCanonicalBase64ForEveryPaddingCase() {
        for (size in 1..96) {
            val wire = ByteArray(size) { index -> (index * 31 + size).toByte() }
            val encoded = Base64.getEncoder().encodeToString(wire)

            val key = OpenSshPublicKey.parse("ssh-ed25519 $encoded")

            assertEquals("size $size", "ssh-ed25519", key.type)
            assertArrayEquals("size $size", wire, key.encoded)
        }
    }

    @Test
    fun preservesEveryWireByteValue() {
        val wire = ByteArray(256) { it.toByte() }
        val encoded = Base64.getEncoder().encodeToString(wire)

        val key = OpenSshPublicKey.parse("ssh-ed25519 $encoded")

        assertArrayEquals(wire, key.encoded)
    }

    @Test
    fun rejectsBlankInputAndMissingKeyData() {
        val inputs = listOf(
            "",
            " ",
            "   ",
            "ssh-ed25519",
            " ssh-ed25519   ",
            " AQID",
        )

        for (input in inputs) {
            assertRejected(input)
        }
    }

    @Test
    fun rejectsMultipleLinesAndControls() {
        val valid = "ssh-ed25519 AQID"
        val inputs = listOf(
            "$valid\n",
            "$valid\r",
            "$valid\r\n",
            "$valid\nssh-rsa BAUG",
            "ssh-ed25519\tAQID",
            "ssh-ed25519\u0000AQID",
            "$valid\u0007",
            "$valid\u007f",
        )

        for (input in inputs) {
            assertRejected(input)
        }
    }

    @Test
    fun rejectsNonAsciiInput() {
        val inputs = listOf(
            "ssh-ed25519 AQI\u00d3",
            "ssh-\u00e9d25519 AQID",
            "ssh-ed25519 AQID caf\u00e9",
            "ssh-ed25519 AQID \u0080",
        )

        for (input in inputs) {
            assertRejected(input)
        }
    }

    @Test
    fun rejectsKnownHostsHostsAndMarkers() {
        val algorithm = "ssh-ed25519"
        val encoded = Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3))
        val inputs = listOf(
            "den-c $algorithm $encoded",
            "den-c,10.0.0.1 $algorithm $encoded",
            "|1|c2FsdA==|aGFzaA== $algorithm $encoded",
            "@revoked den-c $algorithm $encoded",
            "  @revoked den-c $algorithm $encoded",
            "@cert-authority *.example.com $algorithm $encoded",
        )

        for (input in inputs) {
            assertRejected(input)
        }
    }

    @Test
    fun rejectsInvalidAlgorithmTokens() {
        val algorithms = listOf(
            "@revoked",
            "-ssh-ed25519",
            "ssh-ed25519-",
            "ssh/ed25519",
            "ssh:ed25519",
            "9ssh",
            "a".repeat(65),
        )

        for (algorithm in algorithms) {
            assertRejected("$algorithm AQID")
        }
    }

    @Test
    fun rejectsMalformedBase64() {
        val inputs = listOf(
            "A",
            "AAA",
            "AAAAA",
            "A===",
            "AA=A",
            "=AAA",
            "====",
            "AA==AA==",
            "AA==AAAA",
            "AQID=",
            "AQID====",
            "AAAA=AAA",
            "AQ-_",
            "AQ*=",
        )

        for (input in inputs) {
            assertRejected("ssh-ed25519 $input")
        }
    }

    @Test
    fun rejectsNonCanonicalBase64PaddingBits() {
        val inputs = listOf(
            "AB==",
            "A/==",
            "AAB=",
            "AQR=",
        )

        for (input in inputs) {
            assertRejected("ssh-ed25519 $input")
        }
    }

    @Test
    fun rejectsUnboundedInput() {
        assertThrows(IllegalArgumentException::class.java) {
            OpenSshPublicKey.parse("ssh-ed25519 " + "A".repeat(17 * 1024))
        }
    }

    @Test
    fun formatMatchesJavaBase64AndRoundTrips() {
        for (size in 1..96) {
            val wire = ByteArray(size) { index -> (index * 31 + size).toByte() }
            val key = OpenSshPublicKey.parse(
                "ssh-ed25519 " + Base64.getEncoder().encodeToString(wire),
            )
            val expected = "ssh-ed25519 " + Base64.getEncoder().encodeToString(wire)

            val formatted = OpenSshPublicKey.format(key)

            assertEquals("size $size", expected, formatted)
            assertEquals("size $size", key, OpenSshPublicKey.parse(formatted))
        }
    }

    private fun assertRejected(text: String) {
        assertThrows(text, IllegalArgumentException::class.java) {
            OpenSshPublicKey.parse(text)
        }
    }
}
