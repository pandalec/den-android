package de.pandale.den.android.core

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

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
}
