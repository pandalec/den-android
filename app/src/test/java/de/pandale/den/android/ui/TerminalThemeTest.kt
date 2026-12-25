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
