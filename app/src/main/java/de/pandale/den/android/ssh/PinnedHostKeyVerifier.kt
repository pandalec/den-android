package de.pandale.den.android.ssh

import org.connectbot.sshlib.HostKeyVerifier
import org.connectbot.sshlib.PublicKey

class PinnedHostKeyVerifier(
    private val expected: PublicKey,
) : HostKeyVerifier {
    override suspend fun verify(key: PublicKey): Boolean {
        return expected.type == key.type && expected.encoded.contentEquals(key.encoded)
    }
}

object RejectAllHostKeyVerifier : HostKeyVerifier {
    override suspend fun verify(key: PublicKey): Boolean = false
}
