package de.pandale.den.android.core

object DenCommand {
    fun list(): String = ShellQuote.command(listOf("den", "list", "--json"))

    fun ping(): String = ShellQuote.command(listOf("den", "ping", "--json"))

    fun zmxList(): String = ShellQuote.command(listOf("zmx", "list", "--short"))

    fun claim(workspace: String): String {
        requireValidSession(workspace)
        return ShellQuote.command(listOf("den", "claim", workspace))
    }

    fun attachExisting(identity: SessionIdentity): String {
        requireValidSession(identity.name)
        require(identity.created > 0) { "created must be positive" }
        require(identity.pid > 0 && identity.pid <= 0xffffffffL) { "pid must be a positive u32" }
        return ShellQuote.command(
            listOf(
                "den",
                "attach-existing",
                identity.name,
                identity.created.toString(),
                identity.pid.toString(),
            ),
        )
    }

    fun detachViewer(session: String, route: String): String {
        requireValidSession(session)
        require(route.isNotEmpty()) { "route must not be empty" }
        return ShellQuote.command(listOf("den", "detach-viewer", session, route))
    }

    private fun requireValidSession(value: String) {
        require(
            value.isNotEmpty() &&
                value != "." &&
                value != ".." &&
                !value.startsWith("-") &&
                value.length <= 200 &&
                value.all { isSessionChar(it) },
        ) { "invalid session name" }
    }

    private fun isSessionChar(value: Char): Boolean {
        return value in 'a'..'z' ||
            value in 'A'..'Z' ||
            value in '0'..'9' ||
            value in "_.-:"
    }
}
