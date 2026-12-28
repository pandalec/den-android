package de.pandale.den.android.core

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

object DenListJson {
    private val json = Json { }

    fun localDirectory(cwd: String?, hostname: String): String? {
        if (cwd.isNullOrBlank()) {
            return null
        }
        if (cwd.startsWith('/')) {
            return cwd
        }
        if (!cwd.startsWith("file://")) {
            return null
        }
        val rest = cwd.substring("file://".length)
        if (rest.startsWith('/')) {
            return rest
        }
        val slash = rest.indexOf('/')
        if (slash <= 0 || rest.substring(0, slash) != hostname) {
            return null
        }
        return rest.substring(slash)
    }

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
                cwd = row.nullableString("cwd"),
                remote = row.nullableBoolean("remote") ?: false,
            )
        }
    }
}
