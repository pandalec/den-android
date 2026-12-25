package de.pandale.den.android.ssh

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.openintents.ssh.authentication.ISshAuthenticationService
import org.openintents.ssh.authentication.SshAuthenticationApiError

private const val SERVICE_INTENT = "org.openintents.ssh.authentication.ISshAuthenticationService"
private const val EXTRA_API_VERSION = "api_version"
private const val API_VERSION = 1

private const val ACTION_SELECT_KEY = "org.openintents.ssh.action.SELECT_KEY"
private const val ACTION_GET_SSH_PUBLIC_KEY = "org.openintents.ssh.action.GET_SSH_PUBLIC_KEY"
private const val ACTION_SIGN = "org.openintents.ssh.action.SIGN"

private const val EXTRA_RESULT_CODE = "result_code"
private const val RESULT_CODE_ERROR = 0
private const val RESULT_CODE_SUCCESS = 1
private const val RESULT_CODE_USER_INTERACTION_REQUIRED = 2

private const val EXTRA_KEY_ID = "key_id"
private const val EXTRA_KEY_DESCRIPTION = "key_description"
private const val EXTRA_SSH_PUBLIC_KEY = "ssh_public_key"
private const val EXTRA_CHALLENGE = "challenge"
private const val EXTRA_HASH_ALGORITHM = "hash_algorithm"
private const val EXTRA_SIGNATURE = "signature"
private const val EXTRA_ERROR = "error"
private const val EXTRA_PENDING_INTENT = "intent"

const val HASH_ALGORITHM_SHA256 = 2
const val HASH_ALGORITHM_SHA512 = 4

data class KeyguardKey(
    val keyId: String,
    val description: String,
    val sshPublicKey: String,
)

class KeyguardException(message: String) : Exception(message)

class KeyguardUserInteractionRequired(
    val pendingIntent: android.app.PendingIntent,
) : Exception("User interaction required")

class KeyguardAgent(private val context: Context) {
    private var service: ISshAuthenticationService? = null
    private val connectionDeferred = CompletableDeferred<Unit>()
    private var bound = false

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = ISshAuthenticationService.Stub.asInterface(binder)
            connectionDeferred.complete(Unit)
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
        }
    }

    fun isAvailable(): Boolean {
        val intent = Intent(SERVICE_INTENT)
        val activities = context.packageManager.queryIntentServices(intent, 0)
        return activities.isNotEmpty()
    }

    suspend fun bind() = withContext(Dispatchers.Main) {
        if (bound) return@withContext
        val intent = Intent(SERVICE_INTENT)
        val resolved = context.packageManager.queryIntentServices(intent, 0)
        if (resolved.isEmpty()) {
            throw KeyguardException("No SSH key vault app found. Install Keyguard (Bitwarden client) from Google Play.")
        }
        val serviceInfo = resolved.first()
        intent.setClassName(serviceInfo.serviceInfo.packageName, serviceInfo.serviceInfo.name)
        val success = context.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
        if (!success) {
            throw KeyguardException("Could not bind to SSH authentication service")
        }
        bound = true
        connectionDeferred.await()
    }

    fun unbind() {
        if (bound) {
            context.unbindService(serviceConnection)
            bound = false
            service = null
        }
    }

    private suspend fun execute(request: Intent): Intent = withContext(Dispatchers.IO) {
        val svc = service ?: throw KeyguardException("Service not bound")
        request.putExtra(EXTRA_API_VERSION, API_VERSION)
        val result = svc.execute(request)
        result.setExtrasClassLoader(context.classLoader)
        result
    }

    internal fun checkResult(result: Intent) {
        when (result.getIntExtra(EXTRA_RESULT_CODE, RESULT_CODE_ERROR)) {
            RESULT_CODE_SUCCESS -> return
            RESULT_CODE_USER_INTERACTION_REQUIRED -> {
                val pendingIntent = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                    result.getParcelableExtra(EXTRA_PENDING_INTENT, android.app.PendingIntent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    result.getParcelableExtra(EXTRA_PENDING_INTENT)
                } ?: throw KeyguardException("User interaction required but no pending intent")
                throw KeyguardUserInteractionRequired(pendingIntent)
            }
            else -> {
                throw KeyguardException("Keyguard error: ${readErrorMessage(result)}")
            }
        }
    }

    internal fun readErrorMessage(result: Intent): String {
        val code = result.getIntExtra(EXTRA_RESULT_CODE, RESULT_CODE_ERROR)
        val error = try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                result.getParcelableExtra(EXTRA_ERROR, SshAuthenticationApiError::class.java)
            } else {
                @Suppress("DEPRECATION")
                result.getParcelableExtra(EXTRA_ERROR) as? SshAuthenticationApiError
            }
        } catch (_: RuntimeException) {
            null
        }
        return when (error) {
            null -> "error result $code without a readable reason"
            else -> "${error.message ?: "no message"} (code ${error.error})"
        }
    }

    suspend fun selectKey(): Pair<String, String> {
        val request = Intent(ACTION_SELECT_KEY)
        val result = execute(request)
        checkResult(result)
        val keyId = result.getStringExtra(EXTRA_KEY_ID)
            ?: throw KeyguardException("No key ID returned")
        val description = result.getStringExtra(EXTRA_KEY_DESCRIPTION) ?: ""
        return keyId to description
    }

    suspend fun getSshPublicKey(keyId: String): String {
        val request = Intent(ACTION_GET_SSH_PUBLIC_KEY)
        request.putExtra(EXTRA_KEY_ID, keyId)
        val result = execute(request)
        checkResult(result)
        return result.getStringExtra(EXTRA_SSH_PUBLIC_KEY)
            ?: throw KeyguardException("No public key returned")
    }

    suspend fun sign(keyId: String, challenge: ByteArray, hashAlgorithm: Int = HASH_ALGORITHM_SHA256): ByteArray {
        val request = Intent(ACTION_SIGN)
        request.putExtra(EXTRA_KEY_ID, keyId)
        request.putExtra(EXTRA_CHALLENGE, challenge)
        request.putExtra(EXTRA_HASH_ALGORITHM, hashAlgorithm)
        val result = execute(request)
        checkResult(result)
        return result.getByteArrayExtra(EXTRA_SIGNATURE)
            ?: throw KeyguardException("No signature returned")
    }
}
