package de.pandale.den.android.ssh

import org.connectbot.sshlib.PublicKey

interface DenHostKeyStore {
    fun load(host: String, port: Int): PublicKey?
    fun save(host: String, port: Int, key: PublicKey)
    fun remove(host: String, port: Int)
}

class InMemoryDenHostKeyStore : DenHostKeyStore {
    private val keys = mutableMapOf<String, PublicKey>()

    @Synchronized
    override fun load(host: String, port: Int): PublicKey? = keys[denHostKeyAlias(host, port)]

    @Synchronized
    override fun save(host: String, port: Int, key: PublicKey) {
        keys[denHostKeyAlias(host, port)] = key
    }

    @Synchronized
    override fun remove(host: String, port: Int) {
        keys.remove(denHostKeyAlias(host, port))
    }
}

internal fun denHostKeyAlias(host: String, port: Int): String {
    return if (port == 22) host else "[$host]:$port"
}
