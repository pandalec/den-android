package de.pandale.den.android.ui

import android.content.Context
import de.pandale.den.android.ssh.OpenSshPublicKey
import de.pandale.den.android.ssh.denHostKeyAlias
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class KnownHost(
    val host: String,
    val port: Int,
    val username: String,
    val authMethod: ConnectAuthMethod,
    val hostKey: String,
)

interface KnownHostStore {
    fun loadAll(): List<KnownHost>
    fun save(entry: KnownHost)
    fun remove(host: String, port: Int)
}

object KnownHostCodec {
    fun encode(entry: KnownHost): String = buildJsonObject {
        put("host", entry.host)
        put("port", entry.port)
        put("username", entry.username)
        put("auth", entry.authMethod.name)
        put("hostKey", entry.hostKey)
    }.toString()

    fun decode(text: String): KnownHost? {
        val row = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (error: Exception) {
            null
        } ?: return null
        return try {
            val host = (row["host"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() } ?: return null
            val port = (row["port"] as? JsonPrimitive)?.content?.toIntOrNull()
                ?.takeIf { it in 1..65535 } ?: return null
            val username = (row["username"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                ?: return null
            val authMethod = when ((row["auth"] as? JsonPrimitive)?.content) {
                ConnectAuthMethod.PRIVATE_KEY.name -> ConnectAuthMethod.PRIVATE_KEY
                ConnectAuthMethod.PASSWORD.name -> ConnectAuthMethod.PASSWORD
                else -> return null
            }
            val hostKey = (row["hostKey"] as? JsonPrimitive)?.content.orEmpty()
            if (hostKey.isNotEmpty()) {
                OpenSshPublicKey.parse(hostKey)
            }
            KnownHost(host, port, username, authMethod, hostKey)
        } catch (error: Exception) {
            null
        }
    }
}

class InMemoryKnownHostStore : KnownHostStore {
    private val entries = linkedMapOf<String, KnownHost>()

    @Synchronized
    override fun loadAll(): List<KnownHost> =
        entries.values.sortedWith(compareBy({ it.host }, { it.port }))

    @Synchronized
    override fun save(entry: KnownHost) {
        entries[denHostKeyAlias(entry.host, entry.port)] = entry
    }

    @Synchronized
    override fun remove(host: String, port: Int) {
        entries.remove(denHostKeyAlias(host, port))
    }
}

class SharedPreferencesKnownHostStore(context: Context) : KnownHostStore {
    private val preferences = context.getSharedPreferences("den-known-hosts", Context.MODE_PRIVATE)

    override fun loadAll(): List<KnownHost> {
        return preferences.all.values.mapNotNull { raw ->
            (raw as? String)?.let(KnownHostCodec::decode)
        }.sortedWith(compareBy({ it.host }, { it.port }))
    }

    override fun save(entry: KnownHost) {
        val saved = preferences.edit()
            .putString(denHostKeyAlias(entry.host, entry.port), KnownHostCodec.encode(entry))
            .commit()
        if (!saved) {
            throw IllegalStateException("Could not save known host")
        }
    }

    override fun remove(host: String, port: Int) {
        val removed = preferences.edit().remove(denHostKeyAlias(host, port)).commit()
        if (!removed) {
            throw IllegalStateException("Could not remove known host")
        }
    }
}
