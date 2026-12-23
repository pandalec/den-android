package de.pandale.den.android.core

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

data class DenPing(
    val protocolVersion: Long,
    val protocolMin: Long,
    val version: String,
    val backend: String,
    val compositor: Boolean,
    val capabilities: Long?,
) {
    fun supportsAttachExisting(): Boolean = hasCapability(ATTACH_EXISTING)

    fun supportsAttachReady(): Boolean = hasCapability(ATTACH_READY)

    private fun hasCapability(capability: Long): Boolean {
        val bits = capabilities ?: return false
        return protocolMin <= PROTOCOL_VERSION &&
            PROTOCOL_MIN <= protocolVersion &&
            (bits and capability) == capability
    }

    companion object {
        const val PROTOCOL_VERSION = 2L
        const val PROTOCOL_MIN = 2L
        const val ATTACH_EXISTING = 1L shl 4
        const val ATTACH_READY = 1L shl 5
    }
}

object DenPingJson {
    private val json = Json { }

    fun parse(text: String): DenPing {
        val row = json.parseToJsonElement(text) as? JsonObject
            ?: throw SerializationException("den ping is not an object")
        return DenPing(
            protocolVersion = row.requiredU32("protocol_version"),
            protocolMin = if (row.containsKey("protocol_min")) {
                row.requiredU32("protocol_min")
            } else {
                DenPing.PROTOCOL_MIN
            },
            version = row.requiredString("version"),
            backend = row.requiredString("backend"),
            compositor = row.requiredBoolean("compositor"),
            capabilities = row.nullableU32("capabilities"),
        )
    }
}
