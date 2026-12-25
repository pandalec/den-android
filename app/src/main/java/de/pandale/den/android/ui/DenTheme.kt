package de.pandale.den.android.ui

import android.content.Context
import android.graphics.Color as AndroidColor
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import de.pandale.den.android.R
import org.connectbot.terminal.TerminalEmulator

enum class DenTheme {
    LIGHT,
    DARK,
    SYSTEM,
}

internal const val DEFAULT_FONT_SIZE_SP = 11
internal val TERMINAL_FONT_SIZE_CHOICES = listOf(9, 11, 14, 18)

internal data class TerminalColorScheme(
    val ansiColors: IntArray,
    val foreground: Int,
    val background: Int,
)

enum class TerminalTheme(
    val foregroundColor: Color,
    val backgroundColor: Color,
    private val ansiColors: LongArray,
) {
    DEFAULT(
        Color.White,
        Color.Black,
        longArrayOf(
            0xFF000000, 0xFFCD0000, 0xFF00CD00, 0xFFCDCD00,
            0xFF0000EE, 0xFFCD00CD, 0xFF00CDCD, 0xFFE5E5E5,
            0xFF7F7F7F, 0xFFFF0000, 0xFF00FF00, 0xFFFFFF00,
            0xFF5C5CFF, 0xFFFF00FF, 0xFF00FFFF, 0xFFFFFFFF,
        ),
    ),
    CATPPUCCIN(
        Color(0xFFCDD6F4),
        Color(0xFF1E1E2E),
        longArrayOf(
            0xFF45475A, 0xFFF38BA8, 0xFFA6E3A1, 0xFFF9E2AF,
            0xFF89B4FA, 0xFFF5C2E7, 0xFF94E2D5, 0xFFBAC2DE,
            0xFF585B70, 0xFFF38BA8, 0xFFA6E3A1, 0xFFF9E2AF,
            0xFF89B4FA, 0xFFF5C2E7, 0xFF94E2D5, 0xFFCDD6F4,
        ),
    ),
    ;

    internal fun colorScheme(): TerminalColorScheme = TerminalColorScheme(
        IntArray(ansiColors.size) { index -> ansiColors[index].toInt() },
        foregroundColor.toArgb(),
        backgroundColor.toArgb(),
    )

    fun applyTo(emulator: TerminalEmulator) {
        val scheme = colorScheme()
        emulator.applyColorScheme(scheme.ansiColors, scheme.foreground, scheme.background)
    }
}

interface ThemeStore {
    fun load(): DenTheme
    fun save(theme: DenTheme)
    fun loadTerminalTheme(): TerminalTheme
    fun saveTerminalTheme(theme: TerminalTheme)
    fun loadFontSizeSp(): Int
    fun saveFontSizeSp(size: Int)
    fun loadTerminalFont(): TerminalFont
    fun saveTerminalFont(font: TerminalFont)
    fun loadExtraKeys(): ExtraKeysConfig
    fun saveExtraKeys(config: ExtraKeysConfig)
}

class InMemoryThemeStore : ThemeStore {
    private var theme = DenTheme.SYSTEM
    private var terminalTheme = TerminalTheme.DEFAULT
    private var fontSizeSp = DEFAULT_FONT_SIZE_SP
    private var terminalFont = TerminalFont.SYSTEM
    private var extraKeys = ExtraKeysConfig()

    @Synchronized
    override fun load(): DenTheme = theme

    @Synchronized
    override fun save(theme: DenTheme) {
        this.theme = theme
    }

    @Synchronized
    override fun loadTerminalTheme(): TerminalTheme = terminalTheme

    @Synchronized
    override fun saveTerminalTheme(theme: TerminalTheme) {
        terminalTheme = theme
    }

    @Synchronized
    override fun loadFontSizeSp(): Int = fontSizeSp

    @Synchronized
    override fun saveFontSizeSp(size: Int) {
        fontSizeSp = size
    }

    @Synchronized
    override fun loadTerminalFont(): TerminalFont = terminalFont

    @Synchronized
    override fun saveTerminalFont(font: TerminalFont) {
        terminalFont = font
    }

    @Synchronized
    override fun loadExtraKeys(): ExtraKeysConfig = extraKeys

    @Synchronized
    override fun saveExtraKeys(config: ExtraKeysConfig) {
        extraKeys = config
    }
}

class SharedPreferencesThemeStore(context: Context) : ThemeStore {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun load(): DenTheme {
        val stored = preferences.getString(THEME_KEY, null)
        return DenTheme.entries.firstOrNull { it.name == stored } ?: DenTheme.SYSTEM
    }

    override fun save(theme: DenTheme) {
        preferences.edit().putString(THEME_KEY, theme.name).apply()
    }

    override fun loadTerminalTheme(): TerminalTheme {
        val stored = preferences.getString(TERMINAL_THEME_KEY, null)
        return TerminalTheme.entries.firstOrNull { it.name == stored } ?: TerminalTheme.DEFAULT
    }

    override fun saveTerminalTheme(theme: TerminalTheme) {
        preferences.edit().putString(TERMINAL_THEME_KEY, theme.name).apply()
    }

    override fun loadFontSizeSp(): Int {
        val stored = preferences.getInt(FONT_SIZE_KEY, DEFAULT_FONT_SIZE_SP)
        return stored.takeIf { it in 8..24 } ?: DEFAULT_FONT_SIZE_SP
    }

    override fun saveFontSizeSp(size: Int) {
        require(size in 8..24)
        preferences.edit().putInt(FONT_SIZE_KEY, size).apply()
    }

    override fun loadTerminalFont(): TerminalFont {
        val stored = preferences.getString(TERMINAL_FONT_KEY, null)
        return TerminalFont.entries.firstOrNull { it.name == stored } ?: TerminalFont.SYSTEM
    }

    override fun saveTerminalFont(font: TerminalFont) {
        preferences.edit().putString(TERMINAL_FONT_KEY, font.name).apply()
    }

    override fun loadExtraKeys(): ExtraKeysConfig = ExtraKeysConfig.decode(
        preferences.getBoolean(EXTRA_KEYS_ENABLED_KEY, true),
        preferences.getString(EXTRA_KEYS_ORDER_KEY, null),
        preferences.getString(EXTRA_KEYS_VISIBLE_KEY, null),
    )

    override fun saveExtraKeys(config: ExtraKeysConfig) {
        preferences.edit()
            .putBoolean(EXTRA_KEYS_ENABLED_KEY, config.enabled)
            .putString(EXTRA_KEYS_ORDER_KEY, ExtraKeysConfig.encodeOrder(config.order))
            .putString(EXTRA_KEYS_VISIBLE_KEY, ExtraKeysConfig.encodeVisible(config.visible))
            .apply()
    }

    internal companion object {
        const val PREFERENCES_NAME = "den-theme"
        const val THEME_KEY = "theme"
        const val TERMINAL_THEME_KEY = "terminal-theme"
        const val FONT_SIZE_KEY = "font-size-sp"
        const val TERMINAL_FONT_KEY = "terminal-font"
        const val EXTRA_KEYS_ENABLED_KEY = "extra-keys-enabled"
        const val EXTRA_KEYS_ORDER_KEY = "extra-keys-order"
        const val EXTRA_KEYS_VISIBLE_KEY = "extra-keys-visible"
    }
}

@Composable
fun DenAppTheme(viewModel: DenViewModel, content: @Composable () -> Unit) {
    val state by viewModel.state.collectAsState()
    val dark = when (state.theme) {
        DenTheme.LIGHT -> false
        DenTheme.DARK -> true
        DenTheme.SYSTEM -> isSystemInDarkTheme()
    }
    val context = LocalContext.current
    val activity = context as? ComponentActivity
    LaunchedEffect(activity, dark) {
        val style = if (dark) {
            SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        } else {
            SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        }
        activity?.enableEdgeToEdge(
            statusBarStyle = style,
            navigationBarStyle = style,
        )
    }
    val colors = when {
        Build.VERSION.SDK_INT >= 31 && dark -> dynamicDarkColorScheme(context)
        Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = colors) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            content()
        }
    }
}

fun DenTheme.labelRes(): Int = when (this) {
    DenTheme.LIGHT -> R.string.theme_light
    DenTheme.DARK -> R.string.theme_dark
    DenTheme.SYSTEM -> R.string.theme_system
}

fun TerminalTheme.labelRes(): Int = when (this) {
    TerminalTheme.DEFAULT -> R.string.terminal_theme_default
    TerminalTheme.CATPPUCCIN -> R.string.terminal_theme_catppuccin
}
