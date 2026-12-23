package de.pandale.den.android.core

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

object DenListJson {
    private val json = Json { }

    fun parse(text: String): List<SessionRow> {
        val root = json.parseToJsonElement(text) as? JsonArray
            ?: throw SerializationException("den list is not an array")
        return root.map { element ->
            val row = element as? JsonObject
                ?: throw SerializationException("den list row is not an object")
            SessionRow(
                name = row.requiredString("name"),
                kind = row.requiredString("kind"),
                displayName = row.requiredString("display"),
                workspace = row.nullableString("workspace"),
                created = row.requiredLong("created"),
                pid = row.nullableLong("pid") ?: 0,
                host = row.nullableString("host"),
            )
        }
    }

    private fun JsonObject.requiredString(key: String): String {
        val value = get(key) ?: throw SerializationException("missing $key")
        return stringValue(value, key)
    }

    private fun JsonObject.nullableString(key: String): String? {
        val value = get(key) ?: return null
        if (value == JsonNull) return null
        return stringValue(value, key)
    }

    private fun stringValue(value: JsonElement, key: String): String {
        val primitive = value as? JsonPrimitive
            ?: throw SerializationException("$key is not a string")
        if (!primitive.isString) throw SerializationException("$key is not a string")
        return primitive.content
    }

    private fun JsonObject.requiredLong(key: String): Long {
        val value = get(key) ?: throw SerializationException("missing $key")
        return longValue(value, key)
    }

    private fun JsonObject.nullableLong(key: String): Long? {
        val value = get(key) ?: return null
        if (value == JsonNull) return null
        return longValue(value, key)
    }

    private fun longValue(value: JsonElement, key: String): Long {
        val primitive = value as? JsonPrimitive
            ?: throw SerializationException("$key is not a number")
        if (primitive.isString) throw SerializationException("$key is not a number")
        return primitive.content.toLongOrNull()
            ?: throw SerializationException("$key is not a number")
    }
}
