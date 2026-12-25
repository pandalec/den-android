package de.pandale.den.android.ui

import de.pandale.den.android.ssh.DenSshConfig
import de.pandale.den.android.ssh.KeyguardKeyEntry
import de.pandale.den.android.ssh.OpenSshPublicKey

enum class ConnectAuthMethod {
    PRIVATE_KEY,
    PASSWORD,
    KEYGUARD,
}

enum class ConnectField {
    HOST,
    PORT,
    USERNAME,
    PRIVATE_KEY,
    PASSWORD,
    HOST_KEY,
    KEYGUARD_KEY,
}

enum class ConnectFieldError {
    REQUIRED,
    INVALID_HOST,
    INVALID_PORT,
    INVALID_HOST_KEY,
}

data class ConnectFormInput(
    val host: String,
    val port: String,
    val username: String,
    val privateKey: String,
    val hostKey: String,
    val passphrase: String,
    val authMethod: ConnectAuthMethod = ConnectAuthMethod.PRIVATE_KEY,
    val password: String = "",
    val keyguardEntry: KeyguardKeyEntry? = null,
)

data class ConnectFormState(
    val host: String = "",
    val port: String = "22",
    val username: String = "",
    val privateKey: String = "",
    val hostKey: String = "",
    val passphrase: String = "",
    val authMethod: ConnectAuthMethod = ConnectAuthMethod.PRIVATE_KEY,
    val password: String = "",
    val keyguardEntry: KeyguardKeyEntry? = null,
    val errors: Map<ConnectField, ConnectFieldError> = emptyMap(),
) {
    fun toInput(): ConnectFormInput = ConnectFormInput(
        host = host,
        port = port,
        username = username,
        privateKey = privateKey,
        hostKey = hostKey,
        passphrase = passphrase,
        authMethod = authMethod,
        password = password,
        keyguardEntry = keyguardEntry,
    )
}

sealed interface ConnectFormResult {
    data class Invalid(val errors: Map<ConnectField, ConnectFieldError>) : ConnectFormResult

    data class Valid(val config: DenSshConfig) : ConnectFormResult
}

object ConnectFormValidator {
    fun validate(input: ConnectFormInput): ConnectFormResult {
        val errors = mutableMapOf<ConnectField, ConnectFieldError>()
        val host = input.host.trim()
        if (host.isEmpty()) {
            errors[ConnectField.HOST] = ConnectFieldError.REQUIRED
        }
        val portText = input.port.trim()
        val port = portText.toIntOrNull()
        if (portText.isEmpty()) {
            errors[ConnectField.PORT] = ConnectFieldError.REQUIRED
        } else if (port == null || port !in 1..65535) {
            errors[ConnectField.PORT] = ConnectFieldError.INVALID_PORT
        }
        val username = input.username.trim()
        if (username.isEmpty()) {
            errors[ConnectField.USERNAME] = ConnectFieldError.REQUIRED
        }
        when (input.authMethod) {
            ConnectAuthMethod.PRIVATE_KEY -> {
                if (input.privateKey.isBlank()) {
                    errors[ConnectField.PRIVATE_KEY] = ConnectFieldError.REQUIRED
                }
            }
            ConnectAuthMethod.PASSWORD -> {
                if (input.password.isEmpty()) {
                    errors[ConnectField.PASSWORD] = ConnectFieldError.REQUIRED
                }
            }
            ConnectAuthMethod.KEYGUARD -> {
                if (input.keyguardEntry == null) {
                    errors[ConnectField.KEYGUARD_KEY] = ConnectFieldError.REQUIRED
                }
            }
        }
        val hostKeyText = input.hostKey.trim()
        var parsedHostKey: org.connectbot.sshlib.PublicKey? = null
        if (hostKeyText.isEmpty()) {
            if (input.authMethod != ConnectAuthMethod.PASSWORD) {
                errors[ConnectField.HOST_KEY] = ConnectFieldError.REQUIRED
            }
        } else {
            try {
                parsedHostKey = OpenSshPublicKey.parse(hostKeyText)
            } catch (error: IllegalArgumentException) {
                errors[ConnectField.HOST_KEY] = ConnectFieldError.INVALID_HOST_KEY
            }
        }
        if (errors.isNotEmpty()) {
            return ConnectFormResult.Invalid(errors.toMap())
        }
        val config = try {
            DenSshConfig(
                host = host,
                username = username,
                privateKeyData = if (input.authMethod == ConnectAuthMethod.PRIVATE_KEY) {
                    input.privateKey
                } else {
                    ""
                },
                hostKey = parsedHostKey,
                port = checkNotNull(port),
                passphrase = if (input.authMethod == ConnectAuthMethod.PRIVATE_KEY) {
                    input.passphrase.ifEmpty { null }
                } else {
                    null
                },
                password = if (input.authMethod == ConnectAuthMethod.PASSWORD) {
                    input.password
                } else {
                    null
                },
                keyguardEntry = if (input.authMethod == ConnectAuthMethod.KEYGUARD) {
                    input.keyguardEntry
                } else {
                    null
                },
            )
        } catch (error: IllegalArgumentException) {
            return ConnectFormResult.Invalid(
                mapOf(ConnectField.HOST to ConnectFieldError.INVALID_HOST),
            )
        }
        return ConnectFormResult.Valid(config)
    }
}
