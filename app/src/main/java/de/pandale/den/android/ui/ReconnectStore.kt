package de.pandale.den.android.ui

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import de.pandale.den.android.ssh.DenSshConfig
import de.pandale.den.android.ssh.OpenSshPublicKey
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class ReconnectRequest(
    val workspace: String,
    val selectedTab: String,
    val config: DenSshConfig,
    val restoreOnLaunch: Boolean = true,
)

interface ReconnectStore {
    fun hasSavedRequest(): Boolean
    fun load(): ReconnectRequest?
    fun save(request: ReconnectRequest)
    fun clear()
}

class InMemoryReconnectStore : ReconnectStore {
    private var request: ReconnectRequest? = null

    @Synchronized
    override fun hasSavedRequest(): Boolean = request != null

    @Synchronized
    override fun load(): ReconnectRequest? = request

    @Synchronized
    override fun save(request: ReconnectRequest) {
        this.request = request
    }

    @Synchronized
    override fun clear() {
        request = null
    }
}

object ReconnectCodec {
    fun encode(request: ReconnectRequest): String = buildJsonObject {
        put("workspace", request.workspace)
        put("selectedTab", request.selectedTab)
        put("restoreOnLaunch", request.restoreOnLaunch)
        put("host", request.config.host)
        put("port", request.config.port)
        put("username", request.config.username)
        put("privateKey", request.config.privateKeyData)
        put("passphrase", request.config.passphrase.orEmpty())
        put("password", request.config.password.orEmpty())
        put("hostKey", request.config.hostKey?.let(OpenSshPublicKey::format).orEmpty())
    }.toString()

    fun decode(text: String): ReconnectRequest? {
        val row = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (error: Exception) {
            null
        } ?: return null
        return try {
            val workspace = (row["workspace"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                ?: return null
            val selectedTab = (row["selectedTab"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                ?: return null
            val restoreOnLaunch = (row["restoreOnLaunch"] as? JsonPrimitive)?.booleanOrNull ?: false
            val host = (row["host"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                ?: return null
            val port = (row["port"] as? JsonPrimitive)?.content?.toIntOrNull() ?: return null
            val username = (row["username"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                ?: return null
            val privateKey = (row["privateKey"] as? JsonPrimitive)?.content.orEmpty()
            val passphrase = (row["passphrase"] as? JsonPrimitive)?.content.orEmpty().ifEmpty { null }
            val password = (row["password"] as? JsonPrimitive)?.content.orEmpty().ifEmpty { null }
            val hostKeyText = (row["hostKey"] as? JsonPrimitive)?.content.orEmpty()
            val hostKey = if (hostKeyText.isEmpty()) null else OpenSshPublicKey.parse(hostKeyText)
            val config = DenSshConfig(
                host = host,
                username = username,
                privateKeyData = privateKey,
                hostKey = hostKey,
                port = port,
                passphrase = passphrase,
                password = password,
            )
            ReconnectRequest(workspace, selectedTab, config, restoreOnLaunch)
        } catch (error: Exception) {
            null
        }
    }
}

class SharedPreferencesReconnectStore(context: Context) : ReconnectStore {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    @Synchronized
    override fun hasSavedRequest(): Boolean = preferences.contains(REQUEST_KEY)

    @Synchronized
    override fun load(): ReconnectRequest? {
        val payload = preferences.getString(REQUEST_KEY, null) ?: return null
        return try {
            val parts = payload.split(DELIMITER, limit = 2)
            require(parts.size == 2)
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val encrypted = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            val plaintext = cipher.doFinal(encrypted)
            val request = ReconnectCodec.decode(String(plaintext, StandardCharsets.UTF_8))
            plaintext.fill(0)
            request
        } catch (error: Exception) {
            null
        }
    }

    @Synchronized
    override fun save(request: ReconnectRequest) {
        val plaintext = ReconnectCodec.encode(request).toByteArray(StandardCharsets.UTF_8)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val encrypted = cipher.doFinal(plaintext)
        plaintext.fill(0)
        val payload = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + DELIMITER +
            Base64.encodeToString(encrypted, Base64.NO_WRAP)
        val saved = preferences.edit().putString(REQUEST_KEY, payload).commit()
        if (!saved) {
            throw IllegalStateException("Could not save auto reconnect")
        }
    }

    @Synchronized
    override fun clear() {
        val cleared = preferences.edit().remove(REQUEST_KEY).commit()
        if (!cleared) {
            throw IllegalStateException("Could not clear auto reconnect")
        }
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE)
        keyStore.load(null)
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) {
            return existing
        }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    internal companion object {
        const val PREFERENCES_NAME = "den-auto-reconnect"
        const val REQUEST_KEY = "request"
        const val KEY_ALIAS = "den-auto-reconnect-key"
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128
        const val DELIMITER = "."
    }
}
