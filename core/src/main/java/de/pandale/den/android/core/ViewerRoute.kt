package de.pandale.den.android.core

data class ViewerRoute(
    val path: String,
    val client: String,
) {
    init {
        require(path.length > 1 && path.startsWith('/') && !path.endsWith('/')) {
            "route must be an absolute UNIX socket path"
        }
        require(path.none { it.isISOControl() }) { "route contains a control character" }
        require(path.toByteArray(Charsets.UTF_8).size <= 107) { "route is too long for a UNIX socket" }
        require(client.isNotEmpty() && client.all { isClientChar(it) }) { "invalid client name" }
    }

    private fun isClientChar(value: Char): Boolean {
        return value in 'a'..'z' ||
            value in 'A'..'Z' ||
            value in '0'..'9' ||
            value == '.' ||
            value == '_' ||
            value == '-'
    }
}
