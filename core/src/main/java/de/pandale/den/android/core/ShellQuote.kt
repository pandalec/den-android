package de.pandale.den.android.core

object ShellQuote {
    fun quote(value: String): String {
        require(!value.contains('\u0000')) { "NUL cannot be passed in an SSH command" }
        return "'" + value.replace("'", "'\"'\"'") + "'"
    }

    fun command(args: List<String>): String {
        require(args.isNotEmpty()) { "an SSH command needs an argv" }
        return args.joinToString(" ") { quote(it) }
    }
}
