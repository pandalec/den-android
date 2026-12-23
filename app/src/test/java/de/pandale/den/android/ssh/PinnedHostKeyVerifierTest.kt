package de.pandale.den.android.ssh

import kotlinx.coroutines.runBlocking
import org.connectbot.sshlib.PublicKey
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinnedHostKeyVerifierTest {
    private val expected = PublicKey("ssh-ed25519", byteArrayOf(1, 2, 3))
    private val verifier = PinnedHostKeyVerifier(expected)

    @Test
    fun acceptsOnlyTheExactPinnedKey() = runBlocking {
        assertTrue(verifier.verify(PublicKey("ssh-ed25519", byteArrayOf(1, 2, 3))))
        assertFalse(verifier.verify(PublicKey("ssh-ed25519", byteArrayOf(1, 2, 4))))
        assertFalse(verifier.verify(PublicKey("ssh-rsa", byteArrayOf(1, 2, 3))))
    }

    @Test
    fun advertisedKeysDoNotChangeThePin() = runBlocking {
        val other = PublicKey("ssh-ed25519", byteArrayOf(4, 5, 6))

        verifier.addKeys(listOf(other))
        verifier.removeKeys(listOf(expected))

        assertFalse(verifier.verify(other))
        assertTrue(verifier.verify(expected))
    }
}
