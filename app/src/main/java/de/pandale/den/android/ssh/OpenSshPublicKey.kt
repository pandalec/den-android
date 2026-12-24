package de.pandale.den.android.ssh

import org.connectbot.sshlib.PublicKey

object OpenSshPublicKey {
    private const val MAX_ALGORITHM_LENGTH = 64
    private const val MAX_INPUT_CHARS = 16 * 1024
    private const val BASE64_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    fun parse(text: String): PublicKey {
        require(text.length <= MAX_INPUT_CHARS && text.isNotEmpty() && text.all { it in ' '..'~' }) {
            "SSH public key must be one bounded printable ASCII line"
        }
        val tokens = text.trim(' ').split(' ').filter { it.isNotEmpty() }
        require(tokens.size >= 2) { "SSH public key must contain an algorithm and key data" }
        val algorithm = tokens[0]
        require(isAlgorithm(algorithm)) { "SSH public key algorithm is invalid" }
        val encoded = decodeBase64(tokens[1])
        require(encoded.isNotEmpty()) { "SSH public key is empty" }
        return PublicKey(algorithm, encoded)
    }

    fun format(key: PublicKey): String {
        require(key.type.isNotBlank() && key.encoded.isNotEmpty()) { "SSH public key is empty" }
        return key.type + " " + encodeBase64(key.encoded)
    }

    private fun encodeBase64(data: ByteArray): String {
        val result = StringBuilder((data.size + 2) / 3 * 4)
        var index = 0
        while (index < data.size) {
            val remaining = data.size - index
            val first = data[index].toInt() and 0xff
            val second = if (remaining > 1) data[index + 1].toInt() and 0xff else 0
            val third = if (remaining > 2) data[index + 2].toInt() and 0xff else 0
            result.append(BASE64_ALPHABET[first shr 2])
            result.append(BASE64_ALPHABET[((first and 0x03) shl 4) or (second shr 4)])
            result.append(
                if (remaining > 1) BASE64_ALPHABET[((second and 0x0f) shl 2) or (third shr 6)] else '=',
            )
            result.append(if (remaining > 2) BASE64_ALPHABET[third and 0x3f] else '=')
            index += 3
        }
        return result.toString()
    }

    private fun isAlgorithm(text: String): Boolean {
        if (text.isEmpty() || text.length > MAX_ALGORITHM_LENGTH) return false
        if (!text.first().isAsciiLetter() || !text.last().isAsciiLetterOrDigit()) return false
        return text.all {
            it.isAsciiLetterOrDigit() || it == '-' || it == '_' || it == '.' || it == '+' || it == '@'
        }
    }

    private fun decodeBase64(text: String): ByteArray {
        require(text.isNotEmpty() && text.length % 4 == 0) { "SSH public key Base64 length is invalid" }
        val paddingStart = text.indexOf('=')
        if (paddingStart >= 0) {
            require(paddingStart >= text.length - 2) { "SSH public key Base64 padding is invalid" }
            require(text.substring(paddingStart).all { it == '=' }) {
                "SSH public key Base64 padding is invalid"
            }
        }
        val padding = if (paddingStart < 0) 0 else text.length - paddingStart
        val result = ByteArray(text.length / 4 * 3 - padding)
        var input = 0
        var output = 0
        while (input < text.length) {
            val thirdChar = text[input + 2]
            val fourthChar = text[input + 3]
            val first = base64Value(text[input])
            val second = base64Value(text[input + 1])
            val third = if (thirdChar == '=') 0 else base64Value(thirdChar)
            val fourth = if (fourthChar == '=') 0 else base64Value(fourthChar)
            require(first >= 0 && second >= 0 && third >= 0 && fourth >= 0) {
                "SSH public key Base64 alphabet is invalid"
            }
            if (thirdChar == '=') {
                require(input + 4 == text.length && fourthChar == '=' && (second and 0x0f) == 0) {
                    "SSH public key Base64 encoding is not canonical"
                }
            } else if (fourthChar == '=') {
                require(input + 4 == text.length && (third and 0x03) == 0) {
                    "SSH public key Base64 encoding is not canonical"
                }
            }
            result[output++] = ((first shl 2) or (second shr 4)).toByte()
            if (thirdChar != '=') {
                result[output++] = (((second and 0x0f) shl 4) or (third shr 2)).toByte()
            }
            if (fourthChar != '=') {
                result[output++] = (((third and 0x03) shl 6) or fourth).toByte()
            }
            input += 4
        }
        return result
    }

    private fun base64Value(char: Char): Int = when (char) {
        in 'A'..'Z' -> char.code - 'A'.code
        in 'a'..'z' -> char.code - 'a'.code + 26
        in '0'..'9' -> char.code - '0'.code + 52
        '+' -> 62
        '/' -> 63
        else -> -1
    }

    private fun Char.isAsciiLetter(): Boolean = this in 'a'..'z' || this in 'A'..'Z'

    private fun Char.isAsciiLetterOrDigit(): Boolean = isAsciiLetter() || this in '0'..'9'
}
