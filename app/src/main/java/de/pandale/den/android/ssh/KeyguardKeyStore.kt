package de.pandale.den.android.ssh

import android.content.Context
import android.content.SharedPreferences
import org.connectbot.sshlib.PublicKey

data class KeyguardKeyEntry(
    val keyId: String,
    val description: String,
    val publicKeyType: String,
    val publicKeyBlob: ByteArray,
)

class KeyguardKeyStore(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences(
        "keyguard_keys",
        Context.MODE_PRIVATE,
    )

    fun save(host: String, port: Int, entry: KeyguardKeyEntry) {
        val key = keyFor(host, port)
        prefs.edit()
            .putString("${key}_id", entry.keyId)
            .putString("${key}_description", entry.description)
            .putString("${key}_type", entry.publicKeyType)
            .putString("${key}_blob", android.util.Base64.encodeToString(entry.publicKeyBlob, android.util.Base64.NO_WRAP))
            .apply()
    }

    fun load(host: String, port: Int): KeyguardKeyEntry? {
        val key = keyFor(host, port)
        val keyId = prefs.getString("${key}_id", null) ?: return null
        val description = prefs.getString("${key}_description", "") ?: ""
        val type = prefs.getString("${key}_type", "") ?: ""
        val blobBase64 = prefs.getString("${key}_blob", null) ?: return null
        val blob = android.util.Base64.decode(blobBase64, android.util.Base64.NO_WRAP)
        return KeyguardKeyEntry(keyId, description, type, blob)
    }

    fun remove(host: String, port: Int) {
        val key = keyFor(host, port)
        prefs.edit()
            .remove("${key}_id")
            .remove("${key}_description")
            .remove("${key}_type")
            .remove("${key}_blob")
            .apply()
    }

    fun loadAll(): Map<String, KeyguardKeyEntry> {
        val result = mutableMapOf<String, KeyguardKeyEntry>()
        val all = prefs.all
        val hosts = all.keys
            .filter { it.endsWith("_id") }
            .map { it.removeSuffix("_id") }
            .toSet()
        for (hostKey in hosts) {
            val keyId = all["${hostKey}_id"] as? String ?: continue
            val description = all["${hostKey}_description"] as? String ?: ""
            val type = all["${hostKey}_type"] as? String ?: ""
            val blobBase64 = all["${hostKey}_blob"] as? String ?: continue
            val blob = android.util.Base64.decode(blobBase64, android.util.Base64.NO_WRAP)
            result[hostKey] = KeyguardKeyEntry(keyId, description, type, blob)
        }
        return result
    }

    private fun keyFor(host: String, port: Int): String = "${host}:${port}"
}
