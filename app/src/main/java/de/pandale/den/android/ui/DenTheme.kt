package de.pandale.den.android.ui

import android.content.Context
import android.graphics.Color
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
import androidx.compose.ui.platform.LocalContext
import de.pandale.den.android.R

enum class DenTheme {
    LIGHT,
    DARK,
    SYSTEM,
}

interface ThemeStore {
    fun load(): DenTheme
    fun save(theme: DenTheme)
}

class InMemoryThemeStore : ThemeStore {
    private var theme = DenTheme.SYSTEM

    @Synchronized
    override fun load(): DenTheme = theme

    @Synchronized
    override fun save(theme: DenTheme) {
        this.theme = theme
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

    internal companion object {
        const val PREFERENCES_NAME = "den-theme"
        const val THEME_KEY = "theme"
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
            SystemBarStyle.dark(Color.TRANSPARENT)
        } else {
            SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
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
