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

data class SshKeyProvider(
    val packageName: String,
    val serviceName: String,
    val label: String,
)

fun interface SshProviderResolver {
    fun resolve(): List<SshKeyProvider>
}

class AndroidSshProviderResolver(private val context: Context) : SshProviderResolver {
    override fun resolve(): List<SshKeyProvider> {
        val pm = context.packageManager
        return pm.queryIntentServices(Intent(SERVICE_INTENT), 0).map { info ->
            val appInfo = info.serviceInfo.applicationInfo
            val label = pm.getApplicationLabel(appInfo).toString()
            SshKeyProvider(
                packageName = info.serviceInfo.packageName,
                serviceName = info.serviceInfo.name,
                label = label.ifEmpty { info.serviceInfo.packageName },
            )
        }.distinctBy { it.packageName }
    }
}

sealed interface ProviderResolution {
    data class Use(val provider: SshKeyProvider) : ProviderResolution
    data class Choose(val providers: List<SshKeyProvider>) : ProviderResolution
    data object None : ProviderResolution
}

class ProviderChoiceRequired(val providers: List<SshKeyProvider>) :
    Exception("Multiple SSH key apps found; one must be chosen")

internal fun resolveProvider(
    providers: List<SshKeyProvider>,
    requestedPackage: String?,
): ProviderResolution {
    if (providers.isEmpty()) {
        return ProviderResolution.None
    }
    if (!requestedPackage.isNullOrEmpty()) {
        providers.firstOrNull { it.packageName == requestedPackage }?.let {
            return ProviderResolution.Use(it)
        }
    }
    return if (providers.size == 1) {
        ProviderResolution.Use(providers[0])
    } else {
        ProviderResolution.Choose(providers)
    }
}

class KeyguardAgent(
    private val context: Context,
    private val resolver: SshProviderResolver = AndroidSshProviderResolver(context),
) {
    private var service: ISshAuthenticationService? = null
    private val connectionDeferred = CompletableDeferred<Unit>()
    private var bound = false

    var boundProvider: SshKeyProvider? = null
        private set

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
        return resolver.resolve().isNotEmpty()
    }

    fun listProviders(): List<SshKeyProvider> = resolver.resolve()

    suspend fun bind(requestedPackage: String? = null) {
        if (bound) return
        when (val resolution = resolveProvider(resolver.resolve(), requestedPackage)) {
            is ProviderResolution.None ->
                throw KeyguardException(
                    "No SSH key app found. Install Keyguard (Bitwarden client) or OpenKeychain.",
                )
            is ProviderResolution.Choose -> throw ProviderChoiceRequired(resolution.providers)
            is ProviderResolution.Use -> bindTo(resolution.provider)
        }
    }

    private suspend fun bindTo(provider: SshKeyProvider) = withContext(Dispatchers.Main) {
        val intent = Intent(SERVICE_INTENT)
        intent.setClassName(provider.packageName, provider.serviceName)
        val success = context.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
        if (!success) {
            throw KeyguardException("Could not bind to ${provider.label}")
        }
        bound = true
        boundProvider = provider
        connectionDeferred.await()
    }

    fun unbind() {
        if (bound) {
            context.unbindService(serviceConnection)
            bound = false
            service = null
            boundProvider = null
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
