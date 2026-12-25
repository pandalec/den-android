package de.pandale.den.android.core

object WorkspacePicker {
    const val PREFIX = "ssh-newworkspace-"

    fun isPicker(value: String): Boolean {
        if (!value.startsWith(PREFIX)) {
            return false
        }
        val pid = value.substring(PREFIX.length)
        return pid.isNotEmpty() && pid.all { it in '0'..'9' }
    }

    fun requireValid(value: String) {
        SessionName.requireValid(value)
        require(isPicker(value)) { "invalid workspace picker name" }
    }

    fun fromNonce(nonce: String): String {
        require(nonce.length == 32 && nonce.all { it in '0'..'9' || it in 'a'..'f' }) {
            "invalid picker nonce"
        }
        return PREFIX + nonce.substring(0, 8).toLong(16).toString()
    }

    fun fromRoute(route: ViewerRoute): String {
        val file = route.path.substringAfterLast('/')
        require(file.startsWith("den-client-") && file.endsWith(".sock")) {
            "route has no picker nonce"
        }
        return fromNonce(file.removePrefix("den-client-").removeSuffix(".sock"))
    }

    fun identity(workspace: String): SessionIdentity {
        requireValid(workspace)
        return SessionIdentity(workspace, 1, 1)
    }

    fun plan(workspace: String): WorkspaceAttach {
        val root = identity(workspace)
        return WorkspaceAttach(workspace, root, emptyList())
    }
}
