package de.pandale.den.android.ui

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppInfoProviderTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Test
    fun loadReturnsPackageDetails() {
        val info = AppInfoProvider.load(context)
        assertEquals(context.packageName, info.packageName)
        assertTrue(info.versionName.isNotEmpty())
        assertTrue(info.appName.isNotEmpty())
        assertTrue(info.isDebug)
    }
}
