package de.pandale.den.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectFormValidatorTest {
    private fun validInput(
        host: String = "192.168.1.20",
        port: String = "22",
        username: String = "den",
        privateKey: String = "key-data",
        hostKey: String = "ssh-ed25519 AQID",
        passphrase: String = "",
        authMethod: ConnectAuthMethod = ConnectAuthMethod.PRIVATE_KEY,
        password: String = "",
    ): ConnectFormInput = ConnectFormInput(
        host = host,
        port = port,
        username = username,
        privateKey = privateKey,
        hostKey = hostKey,
        passphrase = passphrase,
        authMethod = authMethod,
        password = password,
    )

    private fun errorsOf(result: ConnectFormResult): Map<ConnectField, ConnectFieldError> {
        assertTrue("expected Invalid but was $result", result is ConnectFormResult.Invalid)
        return (result as ConnectFormResult.Invalid).errors
    }

    private fun configOf(result: ConnectFormResult): de.pandale.den.android.ssh.DenSshConfig {
        assertTrue("expected Valid but was $result", result is ConnectFormResult.Valid)
        return (result as ConnectFormResult.Valid).config
    }

    @Test
    fun validInputReturnsConfig() {
        val config = configOf(ConnectFormValidator.validate(validInput()))

        assertEquals("192.168.1.20", config.host)
        assertEquals(22, config.port)
        assertEquals("den", config.username)
        assertEquals("key-data", config.privateKeyData)
        assertEquals("ssh-ed25519", config.hostKey?.type)
        assertNull(config.passphrase)
        assertNull(config.password)
    }

    @Test
    fun passwordInputReturnsConfigWithoutPrivateKeyMaterial() {
        val config = configOf(
            ConnectFormValidator.validate(
                validInput(
                    privateKey = "",
                    hostKey = "",
                    passphrase = "ignored",
                    authMethod = ConnectAuthMethod.PASSWORD,
                    password = " secret ",
                ),
            ),
        )

        assertEquals("", config.privateKeyData)
        assertEquals(" secret ", config.password)
        assertNull(config.passphrase)
        assertNull(config.hostKey)
    }

    @Test
    fun privateKeyInputIgnoresPassword() {
        val config = configOf(
            ConnectFormValidator.validate(validInput(password = "ignored")),
        )

        assertEquals("key-data", config.privateKeyData)
        assertNull(config.password)
    }

    @Test
    fun blankHostIsRequired() {
        val errors = errorsOf(ConnectFormValidator.validate(validInput(host = "  ")))

        assertEquals(ConnectFieldError.REQUIRED, errors[ConnectField.HOST])
    }

    @Test
    fun publicIpHostIsInvalid() {
        val errors = errorsOf(ConnectFormValidator.validate(validInput(host = "8.8.8.8")))

        assertEquals(ConnectFieldError.INVALID_HOST, errors[ConnectField.HOST])
    }

    @Test
    fun hostnameHostIsInvalid() {
        val errors = errorsOf(ConnectFormValidator.validate(validInput(host = "localhost")))

        assertEquals(ConnectFieldError.INVALID_HOST, errors[ConnectField.HOST])
    }

    @Test
    fun blankPortIsRequired() {
        val errors = errorsOf(ConnectFormValidator.validate(validInput(port = "")))

        assertEquals(ConnectFieldError.REQUIRED, errors[ConnectField.PORT])
    }

    @Test
    fun invalidPortValuesAreRejected() {
        for (port in listOf("0", "65536", "-1", "abc", "22.5")) {
            val errors = errorsOf(ConnectFormValidator.validate(validInput(port = port)))
            assertEquals("port $port", ConnectFieldError.INVALID_PORT, errors[ConnectField.PORT])
        }
    }

    @Test
    fun blankUsernameIsRequired() {
        val errors = errorsOf(ConnectFormValidator.validate(validInput(username = " ")))

        assertEquals(ConnectFieldError.REQUIRED, errors[ConnectField.USERNAME])
    }

    @Test
    fun blankPrivateKeyIsRequired() {
        for (key in listOf("", "   ", "\n \n")) {
            val errors = errorsOf(ConnectFormValidator.validate(validInput(privateKey = key)))
            assertEquals("key '$key'", ConnectFieldError.REQUIRED, errors[ConnectField.PRIVATE_KEY])
        }
    }

    @Test
    fun emptyPasswordIsRequired() {
        val errors = errorsOf(
            ConnectFormValidator.validate(
                validInput(
                    privateKey = "",
                    authMethod = ConnectAuthMethod.PASSWORD,
                    password = "",
                ),
            ),
        )

        assertEquals(ConnectFieldError.REQUIRED, errors[ConnectField.PASSWORD])
    }

    @Test
    fun whitespaceOnlyPasswordIsPreserved() {
        val config = configOf(
            ConnectFormValidator.validate(
                validInput(
                    privateKey = "",
                    authMethod = ConnectAuthMethod.PASSWORD,
                    password = "   ",
                ),
            ),
        )

        assertEquals("   ", config.password)
    }

    @Test
    fun blankHostKeyIsAllowedForTrustOnFirstUse() {
        val config = configOf(ConnectFormValidator.validate(validInput(hostKey = "")))

        assertNull(config.hostKey)
    }

    @Test
    fun keyguardAuthWithoutHostKeyIsValid() {
        val entry = de.pandale.den.android.ssh.KeyguardKeyEntry(
            keyId = "key-1",
            description = "okc key",
            publicKeyType = "ssh-ed25519",
            publicKeyBlob = byteArrayOf(1, 2, 3),
        )
        val input = validInput(
            privateKey = "",
            hostKey = "",
            authMethod = ConnectAuthMethod.KEYGUARD,
        ).copy(keyguardEntry = entry)

        val config = configOf(ConnectFormValidator.validate(input))

        assertEquals(entry, config.keyguardEntry)
        assertNull(config.hostKey)
        assertNull(config.password)
    }

    @Test
    fun malformedHostKeyIsInvalid() {
        val errors = errorsOf(ConnectFormValidator.validate(validInput(hostKey = "not-a-key")))

        assertEquals(ConnectFieldError.INVALID_HOST_KEY, errors[ConnectField.HOST_KEY])
    }

    @Test
    fun multipleErrorsAreReportedTogether() {
        val errors = errorsOf(
            ConnectFormValidator.validate(
                validInput(host = "", port = "", username = "", privateKey = "", hostKey = ""),
            ),
        )

        assertEquals(4, errors.size)
        assertEquals(ConnectFieldError.REQUIRED, errors[ConnectField.HOST])
        assertEquals(ConnectFieldError.REQUIRED, errors[ConnectField.PORT])
        assertEquals(ConnectFieldError.REQUIRED, errors[ConnectField.USERNAME])
        assertEquals(ConnectFieldError.REQUIRED, errors[ConnectField.PRIVATE_KEY])
    }

    @Test
    fun privateKeyIsPreservedExactly() {
        val key = "  -----BEGIN OPENSSH PRIVATE KEY-----\nabc123\n-----END OPENSSH PRIVATE KEY-----\n"

        val config = configOf(ConnectFormValidator.validate(validInput(privateKey = key)))

        assertEquals(key, config.privateKeyData)
    }

    @Test
    fun whitespaceOnlyPassphraseIsPreserved() {
        val config = configOf(ConnectFormValidator.validate(validInput(passphrase = "   ")))

        assertEquals("   ", config.passphrase)
    }

    @Test
    fun emptyPassphraseBecomesNull() {
        val config = configOf(ConnectFormValidator.validate(validInput(passphrase = "")))

        assertNull(config.passphrase)
    }

    @Test
    fun passphraseIsPreservedExactly() {
        val config = configOf(ConnectFormValidator.validate(validInput(passphrase = " secret ")))

        assertEquals(" secret ", config.passphrase)
    }

    @Test
    fun hostUsernameAndHostKeyAreTrimmed() {
        val config = configOf(
            ConnectFormValidator.validate(
                validInput(
                    host = "  10.0.0.1 ",
                    username = " den ",
                    hostKey = "  ssh-ed25519 AQID  ",
                ),
            ),
        )

        assertEquals("10.0.0.1", config.host)
        assertEquals("den", config.username)
        assertEquals("ssh-ed25519", config.hostKey?.type)
    }
}
