package de.pandale.den.android.ui

import android.content.Context
import android.graphics.Color as AndroidColor
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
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

enum class TerminalThemeMode {
    CUSTOM,
    LIGHT,
    DARK,
    SYSTEM,
}

internal const val DEFAULT_FONT_SIZE_SP = 11
internal val TERMINAL_FONT_SIZE_CHOICES = listOf(9, 11, 14, 18)

private val ErrorLight = Color(0xFFB3261E)
private val OnErrorLight = Color(0xFFFFFFFF)
private val ErrorContainerLight = Color(0xFFF9DEDC)
private val OnErrorContainerLight = Color(0xFF410E0B)
private val ErrorDark = Color(0xFFF2B8B5)
private val OnErrorDark = Color(0xFF601410)
private val ErrorContainerDark = Color(0xFF93000A)
private val OnErrorContainerDark = Color(0xFFFFDAD6)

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
    CATPPUCCIN_LATTE(
        Color(0xFF4C4F69),
        Color(0xFFFAFAFB),
        longArrayOf(
            0xFF5C5F77, 0xFFD20F39, 0xFF40A02B, 0xFFDF8E1D,
            0xFF1E66F5, 0xFFEA76CB, 0xFF179299, 0xFFACB0BE,
            0xFF6C6F85, 0xFFDE293E, 0xFF49AF3D, 0xFFEEA02D,
            0xFF456EFF, 0xFFFE85D8, 0xFF2D9FA8, 0xFFBCC0CC,
        ),
    ),
    ;

    internal fun colorScheme(): TerminalColorScheme = TerminalColorScheme(
        IntArray(ansiColors.size) { index -> ansiColors[index].toInt() },
        foregroundColor.toArgb(),
        backgroundColor.toArgb(),
    )

    val isLight: Boolean
        get() {
            val r = (backgroundColor.toArgb() shr 16) and 0xFF
            val g = (backgroundColor.toArgb() shr 8) and 0xFF
            val b = backgroundColor.toArgb() and 0xFF
            val luminance = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
            return luminance > 0.5
        }

    fun applyTo(emulator: TerminalEmulator) {
        val scheme = colorScheme()
        emulator.applyColorScheme(scheme.ansiColors, scheme.foreground, scheme.background)
    }

    companion object {
        val settingEntries = listOf(DEFAULT, CATPPUCCIN)
    }
}

fun TerminalTheme.resolve(
    mode: TerminalThemeMode,
    systemInDarkTheme: Boolean,
): TerminalTheme = when (mode) {
    TerminalThemeMode.CUSTOM -> this
    TerminalThemeMode.LIGHT -> TerminalTheme.CATPPUCCIN_LATTE
    TerminalThemeMode.DARK -> TerminalTheme.CATPPUCCIN
    TerminalThemeMode.SYSTEM -> if (systemInDarkTheme) {
        TerminalTheme.CATPPUCCIN
    } else {
        TerminalTheme.CATPPUCCIN_LATTE
    }
}

interface ThemeStore {
    fun load(): DenTheme
    fun save(theme: DenTheme)
    fun loadTerminalTheme(): TerminalTheme
    fun saveTerminalTheme(theme: TerminalTheme)
    fun loadTerminalThemeMode(): TerminalThemeMode
    fun saveTerminalThemeMode(mode: TerminalThemeMode)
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
    private var terminalThemeMode = TerminalThemeMode.CUSTOM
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
    override fun loadTerminalThemeMode(): TerminalThemeMode = terminalThemeMode

    @Synchronized
    override fun saveTerminalThemeMode(mode: TerminalThemeMode) {
        terminalThemeMode = mode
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

    override fun loadTerminalThemeMode(): TerminalThemeMode {
        val stored = preferences.getString(TERMINAL_THEME_MODE_KEY, null)
        return TerminalThemeMode.entries.firstOrNull { it.name == stored } ?: TerminalThemeMode.CUSTOM
    }

    override fun saveTerminalThemeMode(mode: TerminalThemeMode) {
        preferences.edit().putString(TERMINAL_THEME_MODE_KEY, mode.name).apply()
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
        const val TERMINAL_THEME_MODE_KEY = "terminal-theme-mode"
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
    val systemInDarkTheme = isSystemInDarkTheme()
    val dark = when (state.theme) {
        DenTheme.LIGHT -> false
        DenTheme.DARK -> true
        DenTheme.SYSTEM -> systemInDarkTheme
    }
    val context = LocalContext.current
    val activity = context as? ComponentActivity
    LaunchedEffect(viewModel, systemInDarkTheme) {
        viewModel.onSystemDarkThemeChange(systemInDarkTheme)
    }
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
    val base = if (dark) {
        dynamicDarkColorScheme(context)
    } else {
        dynamicLightColorScheme(context)
    }
    val colors = base.copy(
        error = if (dark) ErrorDark else ErrorLight,
        onError = if (dark) OnErrorDark else OnErrorLight,
        errorContainer = if (dark) ErrorContainerDark else ErrorContainerLight,
        onErrorContainer = if (dark) OnErrorContainerDark else OnErrorContainerLight,
    )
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
    TerminalTheme.CATPPUCCIN_LATTE -> R.string.terminal_theme_catppuccin_latte
}

fun TerminalThemeMode.labelRes(): Int = when (this) {
    TerminalThemeMode.CUSTOM -> R.string.terminal_theme_mode_custom
    TerminalThemeMode.LIGHT -> R.string.theme_light
    TerminalThemeMode.DARK -> R.string.theme_dark
    TerminalThemeMode.SYSTEM -> R.string.theme_system
}
