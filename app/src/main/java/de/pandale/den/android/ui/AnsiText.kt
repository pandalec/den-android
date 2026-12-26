package de.pandale.den.android.ui

object AnsiText {
    fun strip(text: String): String {
        val out = StringBuilder(text.length)
        var index = 0
        while (index < text.length) {
            val char = text[index]
            if (char != '\u001b') {
                when {
                    char == '\n' -> out.append(char)
                    char < ' ' -> Unit
                    else -> out.append(char)
                }
                index++
                continue
            }
            index++
            if (index >= text.length) {
                break
            }
            index = when (text[index]) {
                '[' -> skipCsi(text, index + 1)
                ']' -> skipOsc(text, index + 1)
                'P', 'X', '^', '_' -> skipString(text, index + 1)
                '(', ')', '*', '+' -> index + 2
                else -> index + 1
            }
        }
        return out.toString()
    }

    private fun skipCsi(text: String, start: Int): Int {
        var index = start
        while (index < text.length) {
            val char = text[index]
            index++
            if (char in '@'..'~') {
                break
            }
        }
        return index
    }

    private fun skipOsc(text: String, start: Int): Int {
        var index = start
        while (index < text.length) {
            val char = text[index]
            if (char == '\u0007') {
                return index + 1
            }
            if (char == '\u001b' && index + 1 < text.length && text[index + 1] == '\\') {
                return index + 2
            }
            index++
        }
        return index
    }

    private fun skipString(text: String, start: Int): Int {
        var index = start
        while (index < text.length) {
            if (text[index] == '\u001b' && index + 1 < text.length && text[index + 1] == '\\') {
                return index + 2
            }
            index++
        }
        return index
    }
}
