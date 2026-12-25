package de.pandale.den.android.ssh

import org.connectbot.sshlib.PublicKey

class DenSshConfig(
    val host: String,
    val username: String,
    val privateKeyData: String = "",
    val hostKey: PublicKey?,
    val port: Int = 22,
    val passphrase: String? = null,
    val password: String? = null,
    val keyguardEntry: KeyguardKeyEntry? = null,
) {
    init {
        require(host.isNotBlank()) { "SSH host is blank" }
        require(isPrivateLanIpv4(host)) { "SSH host must be a private IPv4 LAN address" }
        require(username.isNotBlank()) { "SSH username is blank" }
        require(password == null || password.isNotEmpty()) { "SSH password is empty" }
        val authCount = listOf(
            privateKeyData.isNotBlank(),
            password != null,
            keyguardEntry != null,
        ).count { it }
        require(authCount == 1) { "SSH requires exactly one authentication method" }
        require(password == null || passphrase == null) {
            "SSH passphrase requires private-key authentication"
        }
        require(password == null || keyguardEntry == null) {
            "SSH password and Keyguard are mutually exclusive"
        }
        require(hostKey != null || password != null) {
            "SSH host key is required for key-based authentication"
        }
        require(port in 1..65535) { "SSH port is invalid" }
        if (hostKey != null) {
            require(hostKey.type.isNotBlank()) { "SSH host key type is blank" }
            require(hostKey.encoded.isNotEmpty()) { "SSH host key is empty" }
        }
    }

    fun withHostKey(key: PublicKey): DenSshConfig = DenSshConfig(
        host = host,
        username = username,
        privateKeyData = privateKeyData,
        hostKey = key,
        port = port,
        passphrase = passphrase,
        password = password,
        keyguardEntry = keyguardEntry,
    )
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
