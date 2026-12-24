package de.pandale.den.android

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.pandale.den.android.ui.SharedPreferencesReconnectStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DenReconnectStoreAcceptanceTest {
    @Test
    fun corruptPayloadSurvivesLoadUntilExplicitClear() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = context.getSharedPreferences(
            SharedPreferencesReconnectStore.PREFERENCES_NAME,
            Context.MODE_PRIVATE,
        )
        val store = SharedPreferencesReconnectStore(context)
        preferences.edit().clear().commit()
        try {
            preferences.edit().putString(SharedPreferencesReconnectStore.REQUEST_KEY, "corrupt").commit()

            assertTrue(store.hasSavedRequest())
            assertNull(store.load())
            assertTrue(store.hasSavedRequest())
            assertEquals("corrupt", preferences.getString(SharedPreferencesReconnectStore.REQUEST_KEY, null))
        } finally {
            store.clear()
        }
        assertFalse(store.hasSavedRequest())
    }
}
