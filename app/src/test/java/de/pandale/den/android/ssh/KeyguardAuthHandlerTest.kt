package de.pandale.den.android.ssh

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class KeyguardAuthHandlerTest {
    private val entry = KeyguardKeyEntry(
        keyId = "key-1",
        description = "okc key",
        publicKeyType = "ssh-ed25519",
        publicKeyBlob = byteArrayOf(1, 2, 3, 4),
    )

    private class RecordingSigner(var result: ByteArray = byteArrayOf(9, 9)) : KeyguardSigner {
        val calls = mutableListOf<Pair<String, ByteArray>>()

        override suspend fun sign(keyId: String, data: ByteArray): ByteArray {
            calls += keyId to data
            return result
        }
    }

    @Test
    fun offersTheSelectedKey() = runBlocking {
        val handler = KeyguardAuthHandler(RecordingSigner(), entry)

        val keys = handler.onPublicKeysNeeded()

        assertEquals(1, keys.size)
        assertEquals("ssh-ed25519", keys.single().algorithmName)
        assertTrue(keys.single().publicKeyBlob.contentEquals(entry.publicKeyBlob))
    }

    @Test
    fun signsThroughTheSignerForTheSelectedKey() = runBlocking {
        val signer = RecordingSigner()
        val handler = KeyguardAuthHandler(signer, entry)
        val challenge = byteArrayOf(5, 6, 7)

        val signature = handler.onSignatureRequest(
            org.connectbot.sshlib.AuthPublicKey(entry.publicKeyType, entry.publicKeyBlob),
            challenge,
        )

        assertTrue(signature.contentEquals(byteArrayOf(9, 9)))
        assertEquals(1, signer.calls.size)
        assertEquals("key-1", signer.calls.single().first)
        assertTrue(signer.calls.single().second.contentEquals(challenge))
    }

    @Test
    fun rejectsSignatureRequestsForUnknownKeys() = runBlocking {
        val signer = RecordingSigner()
        val handler = KeyguardAuthHandler(signer, entry)

        try {
            handler.onSignatureRequest(
                org.connectbot.sshlib.AuthPublicKey("ssh-ed25519", byteArrayOf(7, 7, 7)),
                byteArrayOf(1),
            )
            fail("expected KeyguardException")
        } catch (error: KeyguardException) {
            assertEquals("Signature requested for unknown key", error.message)
        }
        assertTrue(signer.calls.isEmpty())
    }

    @Test
    fun passwordFallbackBeforeSigningReportsKeyRejection() = runBlocking {
        val handler = KeyguardAuthHandler(RecordingSigner(), entry)

        try {
            handler.onPasswordNeeded()
            fail("expected KeyguardException")
        } catch (error: KeyguardException) {
            assertTrue(error.message!!.contains("did not accept the public key 'okc key'"))
        }
    }

    @Test
    fun passwordFallbackAfterSigningReportsSignatureRejection() = runBlocking {
        val handler = KeyguardAuthHandler(RecordingSigner(), entry)
        handler.onSignatureRequest(
            org.connectbot.sshlib.AuthPublicKey(entry.publicKeyType, entry.publicKeyBlob),
            byteArrayOf(1),
        )

        try {
            handler.onPasswordNeeded()
            fail("expected KeyguardException")
        } catch (error: KeyguardException) {
            assertTrue(error.message!!.contains("rejected the signed publickey request for key 'okc key'"))
        }
    }

    @Test
    fun keyboardInteractiveFallbackReportsTheSameRejection() = runBlocking {
        val handler = KeyguardAuthHandler(RecordingSigner(), entry)
        handler.onSignatureRequest(
            org.connectbot.sshlib.AuthPublicKey(entry.publicKeyType, entry.publicKeyBlob),
            byteArrayOf(1),
        )

        try {
            handler.onKeyboardInteractivePrompt("", "", emptyList())
            fail("expected KeyguardException")
        } catch (error: KeyguardException) {
            assertTrue(error.message!!.contains("rejected the signed publickey request"))
        }
    }

    @Test
    fun fallsBackToKeyIdWhenDescriptionIsEmpty() = runBlocking {
        val anonymous = entry.copy(description = "")
        val handler = KeyguardAuthHandler(RecordingSigner(), anonymous)

        try {
            handler.onPasswordNeeded()
            fail("expected KeyguardException")
        } catch (error: KeyguardException) {
            assertTrue(error.message!!.contains("'key-1'"))
        }
    }
}
