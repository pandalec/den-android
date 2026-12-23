package de.pandale.den.android.core

object ZmxList {
    fun parseNames(text: String): Set<String> {
        val lines = text.split('\n')
        val content = if (lines.lastOrNull() == "") lines.dropLast(1) else lines
        val names = linkedSetOf<String>()
        for (name in content) {
            SessionName.requireValid(name)
            require(names.add(name)) { "duplicate zmx session name" }
        }
        return names
    }
}
