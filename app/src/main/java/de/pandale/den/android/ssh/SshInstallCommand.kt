package de.pandale.den.android.ssh

object SshInstallCommand {
    fun build(publicKeyLine: String, username: String, host: String, port: String): String {
        require(publicKeyLine.isNotBlank()) { "public key line must not be blank" }
        require(host.isNotBlank()) { "host must not be blank" }
        val target = if (username.isNotBlank()) "$username@$host" else host
        val portArg = if (port.isNotBlank() && port != "22") " -p $port" else ""
        val remoteCommand =
            "umask 077; mkdir -p .ssh; cat >> .ssh/authorized_keys"
        return "echo '${publicKeyLine.replace("'", "'\\''")}' | " +
            "ssh$portArg $target '$remoteCommand'"
    }
}
