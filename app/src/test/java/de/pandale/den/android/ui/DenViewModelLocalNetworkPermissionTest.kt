package de.pandale.den.android.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DenViewModelLocalNetworkPermissionTest {
    @Test
    fun denialIsVisibleAndDoesNotOpenTransport() {
        val store = ViewModelStore()
        var attempts = 0
        val factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return modelClass.cast(
                    DenViewModel(
                        transportFactory = {
                            attempts += 1
                            throw AssertionError("transport must not be opened without permission")
                        },
                    ),
                )!!
            }
        }
        val target = ViewModelProvider(store, factory)[DenViewModel::class.java]
        try {
            target.onLocalNetworkPermissionDenied()

            assertEquals(0, attempts)
            assertTrue(
                target.state.value.connectError.orEmpty()
                    .contains("Local network permission is required"),
            )
        } finally {
            store.clear()
        }
    }
}
