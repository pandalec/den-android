package de.pandale.den.android.ssh

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Parcel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.openintents.ssh.authentication.SshAuthenticationApiError
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeyguardAgentTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val agent = KeyguardAgent(context)

    private fun resultIntent(code: Int): Intent {
        return Intent().putExtra("result_code", code)
    }

    @Test
    fun errorParcelableRoundTripsThroughParcel() {
        val original = SshAuthenticationApiError(
            SshAuthenticationApiError.NO_SUCH_KEY,
            "no such key",
        )
        val parcel = Parcel.obtain()
        try {
            original.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            val restored = SshAuthenticationApiError.CREATOR.createFromParcel(parcel)
            assertEquals(SshAuthenticationApiError.NO_SUCH_KEY, restored.error)
            assertEquals("no such key", restored.message)
        } finally {
            parcel.recycle()
        }
    }

    @Test
    fun successResultDoesNotThrow() {
        agent.checkResult(resultIntent(1))
    }

    @Test
    fun errorResultWithApiErrorCarriesTheProviderMessage() {
        val intent = resultIntent(0).putExtra(
            "error",
            SshAuthenticationApiError(SshAuthenticationApiError.INTERNAL_ERROR, "signing failed"),
        )
        try {
            agent.checkResult(intent)
            fail("expected KeyguardException")
        } catch (error: KeyguardException) {
            assertTrue(error.message!!.contains("signing failed"))
            assertTrue(error.message!!.contains("code ${SshAuthenticationApiError.INTERNAL_ERROR}"))
        }
    }

    @Test
    fun errorResultWithoutExtraGivesAFallbackMessage() {
        try {
            agent.checkResult(resultIntent(0))
            fail("expected KeyguardException")
        } catch (error: KeyguardException) {
            assertTrue(error.message!!.contains("error result 0"))
        }
    }

    @Test
    fun userInteractionResultThrowsWithThePendingIntent() {
        val pendingIntent = PendingIntent.getActivity(
            context,
            0,
            Intent("org.openintents.ssh.action.SELECT_KEY"),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val intent = resultIntent(2).putExtra("intent", pendingIntent)
        try {
            agent.checkResult(intent)
            fail("expected KeyguardUserInteractionRequired")
        } catch (error: KeyguardUserInteractionRequired) {
            assertEquals(pendingIntent, error.pendingIntent)
        }
    }

    @Test
    fun userInteractionResultWithoutPendingIntentIsAnError() {
        try {
            agent.checkResult(resultIntent(2))
            fail("expected KeyguardException")
        } catch (error: KeyguardException) {
            assertTrue(error.message!!.contains("no pending intent"))
        }
    }

    @Test
    fun readErrorMessageSurvivesAnUnreadableExtra() {
        val intent = resultIntent(0).putExtra("error", "not a parcelable")
        val message = agent.readErrorMessage(intent)
        assertTrue(message.contains("error result 0"))
    }

    @Test
    fun bindWithoutProvidersFailsWithInstallHint() = kotlinx.coroutines.runBlocking {
        val noProviders = KeyguardAgent(context) { emptyList() }
        try {
            noProviders.bind()
            fail("expected KeyguardException")
        } catch (error: KeyguardException) {
            assertTrue(error.message!!.contains("No SSH key app found"))
            assertTrue(error.message!!.contains("OpenKeychain"))
        }
    }

    @Test
    fun bindWithSeveralProvidersRequiresAChoice() = kotlinx.coroutines.runBlocking {
        val providers = listOf(
            SshKeyProvider("org.sufficientlysecure.keychain", ".remote.SshAuthenticationService", "OpenKeychain"),
            SshKeyProvider("com.artemchep.keyguard", ".SshAgentService", "Keyguard"),
        )
        val agent = KeyguardAgent(context) { providers }
        try {
            agent.bind()
            fail("expected ProviderChoiceRequired")
        } catch (error: ProviderChoiceRequired) {
            assertEquals(providers, error.providers)
        }
    }

    @Test
    fun bindWithRequestedPackageDoesNotAskForAChoice() = kotlinx.coroutines.runBlocking {
        val providers = listOf(
            SshKeyProvider("org.sufficientlysecure.keychain", ".remote.SshAuthenticationService", "OpenKeychain"),
            SshKeyProvider("com.artemchep.keyguard", ".SshAgentService", "Keyguard"),
        )
        val resolution = resolveProvider(providers, "com.artemchep.keyguard")
        assertTrue(resolution is ProviderResolution.Use)
        assertEquals("com.artemchep.keyguard", (resolution as ProviderResolution.Use).provider.packageName)
    }

    @Test
    fun listProvidersReturnsWhatTheResolverSees() {
        val providers = listOf(
            SshKeyProvider("com.artemchep.keyguard", ".SshAgentService", "Keyguard"),
        )
        val agent = KeyguardAgent(context) { providers }
        assertEquals(providers, agent.listProviders())
        assertTrue(agent.isAvailable())
    }

    @Test
    fun isAvailableIsFalseWithoutProviders() {
        val agent = KeyguardAgent(context) { emptyList() }
        assertTrue(!agent.isAvailable())
    }
}
