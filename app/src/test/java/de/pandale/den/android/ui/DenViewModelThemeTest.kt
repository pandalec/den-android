package de.pandale.den.android.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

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

    @Test
    fun terminalSettingsPersistInFreshViewModel() {
        val themeStore = InMemoryThemeStore()
        val firstStore = ViewModelStore()
        val first = viewModel(firstStore, themeStore)
        assertEquals(TerminalTheme.DEFAULT, first.state.value.terminalTheme)
        assertEquals(DEFAULT_FONT_SIZE_SP, first.state.value.fontSizeSp)
        assertEquals(TerminalFont.SYSTEM, first.state.value.terminalFont)

        first.onTerminalThemeChange(TerminalTheme.CATPPUCCIN)
        first.onFontSizeChange(14)
        first.onTerminalFontChange(TerminalFont.JETBRAINS_MONO_NERD)

        assertEquals(TerminalTheme.CATPPUCCIN, first.state.value.terminalTheme)
        assertEquals(14, first.state.value.fontSizeSp)
        assertEquals(TerminalFont.JETBRAINS_MONO_NERD, first.state.value.terminalFont)
        assertEquals(TerminalTheme.CATPPUCCIN, themeStore.loadTerminalTheme())
        assertEquals(14, themeStore.loadFontSizeSp())
        assertEquals(TerminalFont.JETBRAINS_MONO_NERD, themeStore.loadTerminalFont())
        firstStore.clear()

        val secondStore = ViewModelStore()
        val second = viewModel(secondStore, themeStore)
        try {
            assertEquals(TerminalTheme.CATPPUCCIN, second.state.value.terminalTheme)
            assertEquals(14, second.state.value.fontSizeSp)
            assertEquals(TerminalFont.JETBRAINS_MONO_NERD, second.state.value.terminalFont)
            second.onFontSizeChange(7)
            assertEquals(14, second.state.value.fontSizeSp)
            second.onTerminalThemeChange(TerminalTheme.DEFAULT)
            second.onFontSizeChange(DEFAULT_FONT_SIZE_SP)
            second.onTerminalFontChange(TerminalFont.SYSTEM)
            assertEquals(TerminalTheme.DEFAULT, second.state.value.terminalTheme)
            assertEquals(DEFAULT_FONT_SIZE_SP, second.state.value.fontSizeSp)
            assertEquals(TerminalFont.SYSTEM, second.state.value.terminalFont)
        } finally {
            secondStore.clear()
        }
    }

    @Test
    fun terminalThemeModePersistsAndResolvesSystemColors() {
        val themeStore = InMemoryThemeStore()
        val firstStore = ViewModelStore()
        val first = viewModel(firstStore, themeStore)
        assertEquals(TerminalThemeMode.CUSTOM, first.state.value.terminalThemeMode)
        assertEquals(TerminalTheme.DEFAULT, first.state.value.resolvedTerminalTheme)

        first.onTerminalThemeModeChange(TerminalThemeMode.SYSTEM)
        first.onSystemDarkThemeChange(false)

        assertEquals(TerminalThemeMode.SYSTEM, first.state.value.terminalThemeMode)
        assertEquals(TerminalTheme.CATPPUCCIN_LATTE, first.state.value.resolvedTerminalTheme)
        assertEquals(TerminalThemeMode.SYSTEM, themeStore.loadTerminalThemeMode())
        firstStore.clear()

        val secondStore = ViewModelStore()
        val second = viewModel(secondStore, themeStore)
        try {
            assertEquals(TerminalThemeMode.SYSTEM, second.state.value.terminalThemeMode)
            second.onSystemDarkThemeChange(false)
            assertEquals(TerminalTheme.CATPPUCCIN_LATTE, second.state.value.resolvedTerminalTheme)
            second.onSystemDarkThemeChange(true)
            assertEquals(TerminalTheme.CATPPUCCIN, second.state.value.resolvedTerminalTheme)
            second.onTerminalThemeModeChange(TerminalThemeMode.LIGHT)
            assertEquals(TerminalTheme.CATPPUCCIN_LATTE, second.state.value.resolvedTerminalTheme)
            second.onTerminalThemeModeChange(TerminalThemeMode.DARK)
            assertEquals(TerminalTheme.CATPPUCCIN, second.state.value.resolvedTerminalTheme)
            second.onTerminalThemeModeChange(TerminalThemeMode.CUSTOM)
            assertEquals(TerminalTheme.DEFAULT, second.state.value.resolvedTerminalTheme)
        } finally {
            secondStore.clear()
        }
    }

    @Test
    fun extraKeysPersistInFreshViewModel() {
        val themeStore = InMemoryThemeStore()
        val firstStore = ViewModelStore()
        val first = viewModel(firstStore, themeStore)
        first.onExtraKeysEnabledChange(false)
        first.onExtraKeyVisibilityChange(ExtraKey.ESC, false)
        first.onExtraKeyMove(ExtraKey.DEL, 0)
        val expected = first.state.value.extraKeys
        firstStore.clear()

        val secondStore = ViewModelStore()
        val second = viewModel(secondStore, themeStore)
        try {
            assertEquals(expected, second.state.value.extraKeys)
            assertEquals(expected, themeStore.loadExtraKeys())
            assertFalse(second.state.value.extraKeys.enabled)
            assertFalse(ExtraKey.ESC in second.state.value.extraKeys.visible)
            assertEquals(ExtraKey.DEL, second.state.value.extraKeys.order.first())
        } finally {
            secondStore.clear()
        }
    }

    @Test
    fun settingsPageReturnsToConnect() = runBlocking {
        val viewModelStore = ViewModelStore()
        val target = viewModel(viewModelStore, InMemoryThemeStore())
        try {
            target.openSettings()
            awaitPage(target, DenPage.SETTINGS)
            assertEquals(DenPage.SETTINGS, target.state.value.page)
            target.closeSettings()
            awaitPage(target, DenPage.CONNECT)
            assertEquals(DenPage.CONNECT, target.state.value.page)
        } finally {
            viewModelStore.clear()
        }
    }

    private suspend fun awaitPage(target: DenViewModel, page: DenPage) {
        withTimeout(5_000) {
            while (target.state.value.page != page || target.state.value.busy) {
                delay(10)
            }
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
