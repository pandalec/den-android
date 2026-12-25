package de.pandale.den.android.core

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

object DenToolsJson {
    private val json = Json { }

    fun parse(text: String): List<String> {
        val root = json.parseToJsonElement(text) as? JsonArray
            ?: throw SerializationException("den tools is not an array")
        val tools = root.map { element ->
            val primitive = element as? JsonPrimitive
                ?: throw SerializationException("den tools entry is not a string")
            if (!primitive.isString || primitive.content.isBlank()) {
                throw SerializationException("den tools entry is not a non-blank string")
            }
            primitive.content
        }
        if (tools.toSet().size != tools.size) {
            throw SerializationException("den tools contains duplicate names")
        }
        return tools
    }
}
