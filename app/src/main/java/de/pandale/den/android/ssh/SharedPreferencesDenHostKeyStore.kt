package de.pandale.den.android.ssh

import android.content.Context
import android.util.Base64
import org.connectbot.sshlib.PublicKey

class SharedPreferencesDenHostKeyStore(context: Context) : DenHostKeyStore {
    private val preferences = context.getSharedPreferences("den-host-keys", Context.MODE_PRIVATE)

    override fun load(host: String, port: Int): PublicKey? {
        val encoded = preferences.getString(denHostKeyAlias(host, port), null) ?: return null
        return try {
            OpenSshPublicKey.parse(encoded)
        } catch (error: IllegalArgumentException) {
            throw IllegalStateException("Stored SSH host key is invalid", error)
        }
    }

    override fun save(host: String, port: Int, key: PublicKey) {
        val encoded = key.type + " " + Base64.encodeToString(key.encoded, Base64.NO_WRAP)
        val saved = preferences.edit().putString(denHostKeyAlias(host, port), encoded).commit()
        if (!saved) {
            throw IllegalStateException("Could not save SSH host key")
        }
    }

    override fun remove(host: String, port: Int) {
        val removed = preferences.edit().remove(denHostKeyAlias(host, port)).commit()
        if (!removed) {
            throw IllegalStateException("Could not remove SSH host key")
        }
    }
}
