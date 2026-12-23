package de.pandale.den.android.core

object SessionName {
    fun requireValid(value: String) {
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
