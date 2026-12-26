package de.pandale.den.android.ssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderResolutionTest {
    private val openKeychain = SshKeyProvider("org.sufficientlysecure.keychain", ".remote.SshAuthenticationService", "OpenKeychain")
    private val keyguard = SshKeyProvider("com.artemchep.keyguard", ".SshAgentService", "Keyguard")

    @Test
    fun noProvidersMeansNone() {
        assertEquals(ProviderResolution.None, resolveProvider(emptyList(), null))
        assertEquals(ProviderResolution.None, resolveProvider(emptyList(), "com.artemchep.keyguard"))
    }

    @Test
    fun singleProviderIsUsedAutomatically() {
        val resolution = resolveProvider(listOf(openKeychain), null)
        assertEquals(ProviderResolution.Use(openKeychain), resolution)
    }

    @Test
    fun multipleProvidersRequireAChoice() {
        val resolution = resolveProvider(listOf(openKeychain, keyguard), null)
        assertEquals(
            ProviderResolution.Choose(listOf(openKeychain, keyguard)),
            resolution,
        )
    }

    @Test
    fun requestedPackagePicksThatProvider() {
        val resolution = resolveProvider(listOf(openKeychain, keyguard), "com.artemchep.keyguard")
        assertEquals(ProviderResolution.Use(keyguard), resolution)
    }

    @Test
    fun requestedPackageWinsEvenWithOneProvider() {
        val resolution = resolveProvider(listOf(keyguard), "com.artemchep.keyguard")
        assertEquals(ProviderResolution.Use(keyguard), resolution)
    }

    @Test
    fun unknownRequestedPackageFallsBackToChoice() {
        val resolution = resolveProvider(listOf(openKeychain, keyguard), "com.example.gone")
        assertTrue(resolution is ProviderResolution.Choose)
    }

    @Test
    fun unknownRequestedPackageWithOneProviderUsesIt() {
        val resolution = resolveProvider(listOf(openKeychain), "com.example.gone")
        assertEquals(ProviderResolution.Use(openKeychain), resolution)
    }

    @Test
    fun emptyRequestedPackageBehavesAsNoRequest() {
        val resolution = resolveProvider(listOf(openKeychain, keyguard), "")
        assertTrue(resolution is ProviderResolution.Choose)
    }
}
