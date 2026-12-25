package de.pandale.den.android.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalThemeTest {
    @Test
    fun catppuccinProvidesCompleteMochaPalette() {
        val scheme = TerminalTheme.CATPPUCCIN.colorScheme()

        assertEquals(16, scheme.ansiColors.size)
        assertEquals(0xFFCDD6F4.toInt(), scheme.foreground)
        assertEquals(0xFF1E1E2E.toInt(), scheme.background)
        assertEquals(0xFF45475A.toInt(), scheme.ansiColors[0])
        assertEquals(0xFFF38BA8.toInt(), scheme.ansiColors[1])
        assertEquals(0xFFA6E3A1.toInt(), scheme.ansiColors[2])
        assertEquals(0xFF89B4FA.toInt(), scheme.ansiColors[4])
        assertEquals(0xFFCDD6F4.toInt(), scheme.ansiColors[15])
    }

    @Test
    fun catppuccinLatteProvidesCompleteGhosttyPalette() {
        val scheme = TerminalTheme.CATPPUCCIN_LATTE.colorScheme()

        assertEquals(16, scheme.ansiColors.size)
        assertEquals(0xFF4C4F69.toInt(), scheme.foreground)
        assertEquals(0xFFFAFAFB.toInt(), scheme.background)
        assertEquals(0xFF5C5F77.toInt(), scheme.ansiColors[0])
        assertEquals(0xFFD20F39.toInt(), scheme.ansiColors[1])
        assertEquals(0xFF40A02B.toInt(), scheme.ansiColors[2])
        assertEquals(0xFF1E66F5.toInt(), scheme.ansiColors[4])
        assertEquals(0xFFBCC0CC.toInt(), scheme.ansiColors[15])
    }

    @Test
    fun modesPreserveCustomAndResolveCatppuccinLightDarkAndSystem() {
        assertEquals(
            TerminalTheme.DEFAULT,
            TerminalTheme.DEFAULT.resolve(TerminalThemeMode.CUSTOM, false),
        )
        assertEquals(
            TerminalTheme.CATPPUCCIN,
            TerminalTheme.CATPPUCCIN.resolve(TerminalThemeMode.CUSTOM, false),
        )
        assertEquals(
            TerminalTheme.CATPPUCCIN_LATTE,
            TerminalTheme.DEFAULT.resolve(TerminalThemeMode.LIGHT, true),
        )
        assertEquals(
            TerminalTheme.CATPPUCCIN,
            TerminalTheme.DEFAULT.resolve(TerminalThemeMode.DARK, false),
        )
        assertEquals(
            TerminalTheme.CATPPUCCIN_LATTE,
            TerminalTheme.CATPPUCCIN.resolve(TerminalThemeMode.SYSTEM, false),
        )
        assertEquals(
            TerminalTheme.CATPPUCCIN,
            TerminalTheme.CATPPUCCIN.resolve(TerminalThemeMode.SYSTEM, true),
        )
    }

    @Test
    fun defaultProvidesXtermPaletteAndColors() {
        val scheme = TerminalTheme.DEFAULT.colorScheme()

        assertEquals(16, scheme.ansiColors.size)
        assertEquals(0xFFFFFFFF.toInt(), scheme.foreground)
        assertEquals(0xFF000000.toInt(), scheme.background)
        assertEquals(0xFFCD0000.toInt(), scheme.ansiColors[1])
        assertEquals(0xFF00CD00.toInt(), scheme.ansiColors[2])
        assertEquals(0xFF5C5CFF.toInt(), scheme.ansiColors[12])
    }
}
