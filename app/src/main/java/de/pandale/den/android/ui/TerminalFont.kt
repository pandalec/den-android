package de.pandale.den.android.ui

import android.content.Context
import android.graphics.Typeface
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.core.content.res.ResourcesCompat
import de.pandale.den.android.R

enum class TerminalFont {
    SYSTEM,
    JETBRAINS_MONO_NERD,
}

private object TerminalFontCache {
    @Volatile
    private var jetbrainsMonoNerd: Typeface? = null

    @Synchronized
    fun jetbrainsMonoNerd(context: Context): Typeface {
        return jetbrainsMonoNerd ?: checkNotNull(
            ResourcesCompat.getFont(
                context.applicationContext,
                R.font.jetbrains_mono_nerd_font_mono_regular,
            ),
        ).also { jetbrainsMonoNerd = it }
    }
}

fun TerminalFont.typeface(context: Context): Typeface = when (this) {
    TerminalFont.SYSTEM -> Typeface.MONOSPACE
    TerminalFont.JETBRAINS_MONO_NERD -> TerminalFontCache.jetbrainsMonoNerd(context)
}

fun TerminalFont.composeFontFamily(): FontFamily = when (this) {
    TerminalFont.SYSTEM -> FontFamily.Monospace
    TerminalFont.JETBRAINS_MONO_NERD -> FontFamily(
        Font(R.font.jetbrains_mono_nerd_font_mono_regular),
    )
}

fun TerminalFont.labelRes(): Int = when (this) {
    TerminalFont.SYSTEM -> R.string.terminal_font_system
    TerminalFont.JETBRAINS_MONO_NERD -> R.string.terminal_font_jetbrains_mono_nerd
}
