package de.pandale.den.android.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import org.junit.Assert.assertEquals
import org.junit.Test

class DenViewModelThemeTest {
    @Test
    fun themeSelectionPersistsInFreshViewModel() {
        val themeStore = InMemoryThemeStore()
        val firstStore = ViewModelStore()
        val first = viewModel(firstStore, themeStore)
        assertEquals(DenTheme.SYSTEM, first.state.value.theme)

        first.onThemeChange(DenTheme.DARK)

        assertEquals(DenTheme.DARK, first.state.value.theme)
        assertEquals(DenTheme.DARK, themeStore.load())
        firstStore.clear()

        val secondStore = ViewModelStore()
        val second = viewModel(secondStore, themeStore)
        try {
            assertEquals(DenTheme.DARK, second.state.value.theme)
            second.onThemeChange(DenTheme.LIGHT)
            assertEquals(DenTheme.LIGHT, second.state.value.theme)
            assertEquals(DenTheme.LIGHT, themeStore.load())
        } finally {
            secondStore.clear()
        }
    }

    private fun viewModel(store: ViewModelStore, themeStore: ThemeStore): DenViewModel {
        val factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return modelClass.cast(DenViewModel(themeStore = themeStore))!!
            }
        }
        return ViewModelProvider(store, factory)[DenViewModel::class.java]
    }
}
