package de.pandale.den.android.core

object DenCommand {
    fun list(): String = ShellQuote.command(listOf("den", "list", "--json"))

    fun ping(): String = ShellQuote.command(listOf("den", "ping", "--json"))

    fun zmxList(): String = ShellQuote.command(listOf("zmx", "list", "--short"))

    fun zmxHistory(session: String): String {
        SessionName.requireValid(session)
        return ShellQuote.command(listOf("zmx", "history", session, "--vt", "--screen"))
    }

    fun routeBridge(route: ViewerRoute): String {
        return ShellQuote.command(
            listOf(
                "env",
                "DEN_ROUTE=${route.path}",
                "DEN_CLIENT=${route.client}",
                "den",
                "route-bridge",
                route.path,
            ),
        )
    }

    fun claim(workspace: String): String {
        SessionName.requireValid(workspace)
        return ShellQuote.command(listOf("den", "claim", workspace))
    }

    fun focus(workspace: String): String {
        SessionName.requireValid(workspace)
        return ShellQuote.command(listOf("den", "focus", workspace))
    }

    fun attachSession(session: String, route: ViewerRoute): String {
        SessionName.requireValid(session)
        return ShellQuote.command(
            listOf(
                "env",
                "DEN_ROUTE=${route.path}",
                "DEN_CLIENT=${route.client}",
                "den",
                "attach-session",
                session,
            ),
        )
    }

    fun fzfAvailable(): String = ShellQuote.command(
        listOf("sh", "-c", "command -v fzf >/dev/null 2>&1"),
    )

    fun attachExisting(identity: SessionIdentity, route: ViewerRoute): String {
        SessionName.requireValid(identity.name)
        require(identity.created > 0) { "created must be positive" }
        require(identity.pid > 0 && identity.pid <= 0xffffffffL) { "pid must be a positive u32" }
        return ShellQuote.command(
            listOf(
                "env",
                "DEN_ATTACH_READY=1",
                "DEN_ROUTE=${route.path}",
                "DEN_CLIENT=${route.client}",
                "den",
                "attach-existing",
                identity.name,
                identity.created.toString(),
                identity.pid.toString(),
            ),
        )
    }

    fun detachViewer(session: String, route: ViewerRoute): String {
        SessionName.requireValid(session)
        return ShellQuote.command(listOf("den", "detach-viewer", session, route.path))
    }

    fun detachAllClients(session: String): String {
        SessionName.requireValid(session)
        return ShellQuote.command(
            listOf("env", "ZMX_SESSION_PREFIX=", "ZMX_SESSION=$session", "zmx", "detach"),
        )
    }
}
