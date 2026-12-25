package de.pandale.den.android.ssh

import org.connectbot.sshlib.AuthHandler
import org.connectbot.sshlib.AuthPublicKey
import org.connectbot.sshlib.KeyboardInteractiveCallback

class KeyguardAuthHandler(
    private val agent: KeyguardAgent,
    private val keyEntry: KeyguardKeyEntry,
) : AuthHandler {

    override suspend fun onPublicKeysNeeded(): List<AuthPublicKey> {
        return listOf(
            AuthPublicKey(keyEntry.publicKeyType, keyEntry.publicKeyBlob),
        )
    }

    override suspend fun onSignatureRequest(key: AuthPublicKey, dataToSign: ByteArray): ByteArray {
        if (!key.publicKeyBlob.contentEquals(keyEntry.publicKeyBlob)) {
            throw KeyguardException("Signature requested for unknown key")
        }
        return agent.sign(keyEntry.keyId, dataToSign)
    }

    override suspend fun onKeyboardInteractivePrompt(
        name: String,
        instruction: String,
        prompts: List<KeyboardInteractiveCallback.Prompt>,
    ): List<String> {
        throw KeyguardException("Keyboard-interactive auth not supported with Keyguard")
    }

    override suspend fun onPasswordNeeded(): String {
        throw KeyguardException("Password auth not supported with Keyguard")
    }
}
