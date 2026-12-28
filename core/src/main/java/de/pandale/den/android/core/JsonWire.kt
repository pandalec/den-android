package de.pandale.den.android.core

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal fun JsonObject.requiredString(key: String): String {
    val value = get(key) ?: throw SerializationException("missing $key")
    return stringValue(value, key)
}

internal fun JsonObject.nullableString(key: String): String? {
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

internal fun JsonObject.nullableBoolean(key: String): Boolean? {
    val value = get(key) ?: return null
    if (value == JsonNull) return null
    val primitive = value as? JsonPrimitive
        ?: throw SerializationException("$key is not a boolean")
    if (primitive.isString) throw SerializationException("$key is not a boolean")
    return when (primitive.content) {
        "true" -> true
        "false" -> false
        else -> throw SerializationException("$key is not a boolean")
    }
}

internal fun JsonObject.requiredLong(key: String): Long {
    val value = get(key) ?: throw SerializationException("missing $key")
    return longValue(value, key)
}

internal fun JsonObject.nullableLong(key: String): Long? {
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

internal fun JsonObject.requiredBoolean(key: String): Boolean {
    val value = get(key) ?: throw SerializationException("missing $key")
    val primitive = value as? JsonPrimitive
        ?: throw SerializationException("$key is not a boolean")
    if (primitive.isString) throw SerializationException("$key is not a boolean")
    return when (primitive.content) {
        "true" -> true
        "false" -> false
        else -> throw SerializationException("$key is not a boolean")
    }
}

internal fun JsonObject.requiredU32(key: String): Long {
    return u32Value(requiredLong(key), key)
}

internal fun JsonObject.nullableU32(key: String): Long? {
    return nullableLong(key)?.let { u32Value(it, key) }
}

private fun u32Value(value: Long, key: String): Long {
    if (value < 0 || value > 0xffffffffL) {
        throw SerializationException("$key is outside u32")
    }
    return value
}
