package de.pandale.den.android.ssh

import org.connectbot.sshlib.PublicKey

class DenSshConfig(
    val host: String,
    val username: String,
    val privateKeyData: String,
    val hostKey: PublicKey,
    val port: Int = 22,
    val passphrase: String? = null,
) {
    init {
        require(host.isNotBlank()) { "SSH host is blank" }
        require(isPrivateLanIpv4(host)) { "SSH host must be a private IPv4 LAN address" }
        require(username.isNotBlank()) { "SSH username is blank" }
        require(privateKeyData.isNotBlank()) { "SSH private key is blank" }
        require(port in 1..65535) { "SSH port is invalid" }
        require(hostKey.type.isNotBlank()) { "SSH host key type is blank" }
        require(hostKey.encoded.isNotEmpty()) { "SSH host key is empty" }
    }
}

private fun isPrivateLanIpv4(host: String): Boolean {
    val parts = host.split('.')
    if (parts.size != 4) return false
    val octets = parts.map { part ->
        if (part.isEmpty() || part.length > 3 || part.any { it !in '0'..'9' }) return false
        if (part.length > 1 && part[0] == '0') return false
        val value = part.toIntOrNull() ?: return false
        if (value > 255) return false
        value
    }
    return octets[0] == 10 ||
        (octets[0] == 172 && octets[1] in 16..31) ||
        (octets[0] == 192 && octets[1] == 168) ||
        (octets[0] == 169 && octets[1] == 254)
}
