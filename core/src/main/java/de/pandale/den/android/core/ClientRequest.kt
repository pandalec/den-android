package de.pandale.den.android.core

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

sealed class ClientRequest {
    data class OpenWorkspace(
        val workspace: String,
        val members: List<String>,
        val from: String?,
    ) : ClientRequest()

    data class EnsureTab(
        val workspace: String,
        val session: String,
    ) : ClientRequest()

    data class FocusTab(
        val session: String,
    ) : ClientRequest()

    data class Close(
        val workspace: String,
    ) : ClientRequest()

    data class Status(
        val session: String,
        val status: String,
    ) : ClientRequest()

    data class Clipboard(
        val mime: String,
        val data: String,
    ) : ClientRequest()

    data class OpenUrl(
        val url: String,
    ) : ClientRequest()

    data class Notify(
        val session: String,
        val body: String,
    ) : ClientRequest()
}

object ClientRequestParser {
    const val MAX_MEMBERS = 32
    const val MAX_STATUS_CHARS = 64
    const val MAX_NOTIFICATION_CHARS = 256
    const val MAX_IMAGE_BYTES = 16 * 1024 * 1024

    private val json = Json { }

    fun parse(text: String): ClientRequest {
        val root = json.parseToJsonElement(text) as? JsonObject
            ?: throw SerializationException("client request is not an object")
        return parse(root)
    }

    fun parse(root: JsonObject): ClientRequest {
        return when (val op = root.requiredString("op")) {
            "open-workspace" -> parseOpenWorkspace(root)
            "ensure-tab" -> parseEnsureTab(root)
            "focus-tab" -> parseFocusTab(root)
            "close" -> parseClose(root)
            "status" -> parseStatus(root)
            "clipboard" -> parseClipboard(root)
            "open-url" -> parseOpenUrl(root)
            "notify" -> parseNotify(root)
            else -> throw SerializationException("unknown client request op")
        }
    }

    fun encode(request: ClientRequest): JsonObject {
        return when (request) {
            is ClientRequest.OpenWorkspace -> {
                val fields = linkedMapOf<String, JsonElement>(
                    "op" to JsonPrimitive("open-workspace"),
                    "workspace" to JsonPrimitive(request.workspace),
                    "members" to JsonArray(request.members.map { member -> JsonPrimitive(member) }),
                )
                if (request.from != null) {
                    fields["from"] = JsonPrimitive(request.from)
                }
                JsonObject(fields)
            }
            is ClientRequest.EnsureTab -> JsonObject(
                linkedMapOf<String, JsonElement>(
                    "op" to JsonPrimitive("ensure-tab"),
                    "workspace" to JsonPrimitive(request.workspace),
                    "session" to JsonPrimitive(request.session),
                ),
            )
            is ClientRequest.FocusTab -> JsonObject(
                linkedMapOf<String, JsonElement>(
                    "op" to JsonPrimitive("focus-tab"),
                    "session" to JsonPrimitive(request.session),
                ),
            )
            is ClientRequest.Close -> JsonObject(
                linkedMapOf<String, JsonElement>(
                    "op" to JsonPrimitive("close"),
                    "workspace" to JsonPrimitive(request.workspace),
                ),
            )
            is ClientRequest.Status -> JsonObject(
                linkedMapOf<String, JsonElement>(
                    "op" to JsonPrimitive("status"),
                    "session" to JsonPrimitive(request.session),
                    "status" to JsonPrimitive(request.status),
                ),
            )
            is ClientRequest.Clipboard -> JsonObject(
                linkedMapOf<String, JsonElement>(
                    "op" to JsonPrimitive("clipboard"),
                    "mime" to JsonPrimitive(request.mime),
                    "data" to JsonPrimitive(request.data),
                ),
            )
            is ClientRequest.OpenUrl -> JsonObject(
                linkedMapOf<String, JsonElement>(
                    "op" to JsonPrimitive("open-url"),
                    "url" to JsonPrimitive(request.url),
                ),
            )
            is ClientRequest.Notify -> JsonObject(
                linkedMapOf<String, JsonElement>(
                    "op" to JsonPrimitive("notify"),
                    "session" to JsonPrimitive(request.session),
                    "body" to JsonPrimitive(request.body),
                ),
            )
        }
    }

    fun cleanStatus(status: String): String {
        return dropControlsAndTake(status, MAX_STATUS_CHARS)
    }

    fun cleanNotification(body: String): String {
        return dropControlsAndTake(body, MAX_NOTIFICATION_CHARS).trim()
    }

    fun isImageType(mime: String): Boolean {
        val slash = mime.indexOf('/')
        if (slash < 0 || mime.substring(0, slash) != "image") {
            return false
        }
        val rest = mime.substring(slash + 1)
        if (rest.isEmpty() || rest.length > 64) {
            return false
        }
        return rest.all { char ->
            char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' ||
                char == '+' || char == '-' || char == '.'
        }
    }

    fun isMemberName(session: String, workspace: String): Boolean {
        if (session == workspace) {
            return true
        }
        if (!session.startsWith(workspace)) {
            return false
        }
        val rest = session.substring(workspace.length)
        return rest.length > 1 && rest[0] == ':'
    }

    fun decodeImageData(data: String): ByteArray {
        val bytes = decodeBoundedBase64(data)
            ?: throw SerializationException("clipboard data is not base64 of an image den carries")
        if (bytes.isEmpty()) {
            throw SerializationException("image of 0 bytes is not carried")
        }
        return bytes
    }

    private fun parseOpenWorkspace(root: JsonObject): ClientRequest {
        val workspace = root.requiredString("workspace")
        requireSessionName(workspace, "workspace")
        val members = root.requiredStringList("members")
        if (workspace.contains(':') ||
            members.isEmpty() ||
            members.size > MAX_MEMBERS ||
            members.any { member -> !isMemberName(member, workspace) }
        ) {
            throw SerializationException("open-workspace needs a workspace and its members, by name")
        }
        for (member in members) {
            requireSessionName(member, "members")
        }
        val from = root.nullableString("from")
        if (from != null) {
            requireSessionName(from, "from")
        }
        return ClientRequest.OpenWorkspace(workspace, members, from)
    }

    private fun parseEnsureTab(root: JsonObject): ClientRequest {
        val workspace = root.requiredString("workspace")
        val session = root.requiredString("session")
        requireSessionName(workspace, "workspace")
        requireSessionName(session, "session")
        if (!isMemberName(session, workspace)) {
            throw SerializationException("ensure-tab session is not a member of the workspace")
        }
        return ClientRequest.EnsureTab(workspace, session)
    }

    private fun parseFocusTab(root: JsonObject): ClientRequest {
        val session = root.requiredString("session")
        requireSessionName(session, "session")
        return ClientRequest.FocusTab(session)
    }

    private fun parseClose(root: JsonObject): ClientRequest {
        val workspace = root.requiredString("workspace")
        requireSessionName(workspace, "workspace")
        return ClientRequest.Close(workspace)
    }

    private fun parseStatus(root: JsonObject): ClientRequest {
        val session = root.requiredString("session")
        requireSessionName(session, "session")
        val status = cleanStatus(root.requiredString("status"))
        return ClientRequest.Status(session, status)
    }

    private fun parseClipboard(root: JsonObject): ClientRequest {
        val mime = root.requiredString("mime")
        val data = root.requiredString("data")
        if (!isImageType(mime)) {
            throw SerializationException("clipboard MIME type is not an image type")
        }
        decodeImageData(data)
        return ClientRequest.Clipboard(mime, data)
    }

    private fun parseOpenUrl(root: JsonObject): ClientRequest {
        val url = root.requiredString("url")
        if (!OpenUrlValidator.isValid(url)) {
            throw SerializationException("open-url carries an unsupported or invalid URL")
        }
        return ClientRequest.OpenUrl(url)
    }

    private fun parseNotify(root: JsonObject): ClientRequest {
        val session = root.requiredString("session")
        requireSessionName(session, "session")
        val body = cleanNotification(root.requiredString("body"))
        if (body.isEmpty()) {
            throw SerializationException("a notification needs a body")
        }
        return ClientRequest.Notify(session, body)
    }

    private fun requireSessionName(value: String, key: String) {
        try {
            SessionName.requireValid(value)
        } catch (error: IllegalArgumentException) {
            throw SerializationException("invalid $key session name")
        }
    }

    private fun JsonObject.requiredStringList(key: String): List<String> {
        val value = get(key) ?: throw SerializationException("missing $key")
        val array = value as? JsonArray
            ?: throw SerializationException("$key is not an array")
        return array.map { element ->
            val primitive = element as? JsonPrimitive
                ?: throw SerializationException("$key is not a string array")
            if (!primitive.isString) {
                throw SerializationException("$key is not a string array")
            }
            primitive.content
        }
    }

    private fun dropControlsAndTake(text: String, maxChars: Int): String {
        val out = StringBuilder(text.length)
        var taken = 0
        var index = 0
        while (index < text.length && taken < maxChars) {
            val codePoint = text.codePointAt(index)
            if (!Character.isISOControl(codePoint)) {
                out.appendCodePoint(codePoint)
                taken++
            }
            index += Character.charCount(codePoint)
        }
        return out.toString()
    }

    private fun decodeBoundedBase64(encoded: String): ByteArray? {
        if ((encoded.length / 4).toLong() * 3L > MAX_IMAGE_BYTES) {
            return null
        }
        val bytes = decodeStrictBase64(encoded) ?: return null
        if (bytes.size > MAX_IMAGE_BYTES) {
            return null
        }
        return bytes
    }

    private fun decodeStrictBase64(encoded: String): ByteArray? {
        val length = encoded.length
        if (length % 4 != 0) {
            return null
        }
        if (length == 0) {
            return ByteArray(0)
        }
        var pad = 0
        while (pad < length && encoded[length - 1 - pad] == '=') {
            pad++
        }
        if (pad > 2) {
            return null
        }
        val symbols = length - pad
        for (index in 0 until symbols) {
            if (base64Value(encoded[index]) < 0) {
                return null
            }
        }
        val last = base64Value(encoded[symbols - 1])
        if (pad == 2 && (last and 0x0f) != 0) {
            return null
        }
        if (pad == 1 && (last and 0x03) != 0) {
            return null
        }
        val out = ByteArray(symbols * 6 / 8)
        var outIndex = 0
        var index = 0
        while (index + 4 <= symbols) {
            val bits = (base64Value(encoded[index]) shl 18) or
                (base64Value(encoded[index + 1]) shl 12) or
                (base64Value(encoded[index + 2]) shl 6) or
                base64Value(encoded[index + 3])
            out[outIndex++] = (bits shr 16).toByte()
            out[outIndex++] = (bits shr 8).toByte()
            out[outIndex++] = bits.toByte()
            index += 4
        }
        when (symbols - index) {
            2 -> {
                val bits = (base64Value(encoded[index]) shl 6) or
                    base64Value(encoded[index + 1])
                out[outIndex] = (bits shr 4).toByte()
            }
            3 -> {
                val bits = (base64Value(encoded[index]) shl 12) or
                    (base64Value(encoded[index + 1]) shl 6) or
                    base64Value(encoded[index + 2])
                out[outIndex++] = (bits shr 10).toByte()
                out[outIndex] = (bits shr 2).toByte()
            }
        }
        return out
    }

    private fun base64Value(char: Char): Int {
        return when (char) {
            in 'A'..'Z' -> char.code - 'A'.code
            in 'a'..'z' -> char.code - 'a'.code + 26
            in '0'..'9' -> char.code - '0'.code + 52
            '+' -> 62
            '/' -> 63
            else -> -1
        }
    }
}

object OpenUrlValidator {
    const val MAX_URL_CHARS = 2048

    fun isValid(url: String): Boolean {
        if (url.isEmpty() || url.codePointCount(0, url.length) > MAX_URL_CHARS) {
            return false
        }
        if (url.any { char -> char.isISOControl() }) {
            return false
        }
        val colon = url.indexOf(':')
        if (colon < 0) {
            return false
        }
        val scheme = url.substring(0, colon)
        return scheme.equals("http", ignoreCase = true) ||
            scheme.equals("https", ignoreCase = true) ||
            scheme.equals("mailto", ignoreCase = true)
    }
}
