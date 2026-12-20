package com.ai.galgame.chat

import android.content.Context
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/** 系统是否支持动态取色（Material You，Android 12 及以上）。 */
internal val dynamicColorSupported: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/**
 * 动态取色开关。独立于资料库，使用 SharedPreferences 记录，备份恢复不会改动它。
 */
internal object ThemeStore {
    private const val Preferences = "ai-chat-prefs"
    private const val DynamicColorKey = "dynamic_color"

    fun dynamicColor(context: Context): Boolean =
        dynamicColorSupported &&
            context.getSharedPreferences(Preferences, Context.MODE_PRIVATE).getBoolean(DynamicColorKey, true)

    fun setDynamicColor(context: Context, enabled: Boolean) {
        context.getSharedPreferences(Preferences, Context.MODE_PRIVATE).edit()
            .putBoolean(DynamicColorKey, enabled).apply()
    }
}

/**
 * 应用配色方案。
 *
 * 开启动态取色且系统为 Android 12 及以上时，配色跟随系统壁纸提取的主题色；
 * 其余情况回退到应用内置的浅色 / 深色配色。
 */
@Composable
internal fun appColorScheme(dynamicColor: Boolean): ColorScheme {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    return when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> NightColors
        else -> DayColors
    }
}

internal val DayColors = lightColorScheme(
    primary = Color(0xFF245E54), onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD4ECE2), onPrimaryContainer = Color(0xFF102E27),
    secondary = Color(0xFF745B43), onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFF2E4D2),
    onSecondaryContainer = Color(0xFF392714),
    tertiary = Color(0xFF5A5B8C), onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFE2E0FF), onTertiaryContainer = Color(0xFF171A45),
    background = Color(0xFFFFFBF4), onBackground = Color(0xFF232722),
    surface = Color(0xFFFFFBF4), onSurface = Color(0xFF232722),
    surfaceVariant = Color(0xFFE6E9E0), onSurfaceVariant = Color(0xFF49514A),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF5F2E9), surfaceContainer = Color(0xFFF0EEE4),
    surfaceContainerHigh = Color(0xFFEAE8DE), surfaceContainerHighest = Color(0xFFE4E2D8),
    outline = Color(0xFF717B70), outlineVariant = Color(0xFFCED3C8),
    inverseSurface = Color(0xFF2F322D), inverseOnSurface = Color(0xFFF1F1E8),
    scrim = Color(0xFF000000)
)

internal val NightColors = darkColorScheme(
    primary = Color(0xFFA3D8C6), onPrimary = Color(0xFF09392F),
    primaryContainer = Color(0xFF244C42), onPrimaryContainer = Color(0xFFCEEEE3),
    secondary = Color(0xFFDDBFA2), onSecondary = Color(0xFF3A2815),
    secondaryContainer = Color(0xFF503B2A),
    onSecondaryContainer = Color(0xFFF5DCC3),
    tertiary = Color(0xFFC3C2F5), onTertiary = Color(0xFF2C2D5C),
    tertiaryContainer = Color(0xFF434474), onTertiaryContainer = Color(0xFFE2E0FF),
    background = Color(0xFF191D19), onBackground = Color(0xFFE6EAE2),
    surface = Color(0xFF191D19), onSurface = Color(0xFFE6EAE2),
    surfaceVariant = Color(0xFF363F38), onSurfaceVariant = Color(0xFFBCC7BD),
    surfaceContainerLowest = Color(0xFF141813),
    surfaceContainerLow = Color(0xFF212721), surfaceContainer = Color(0xFF272E28),
    surfaceContainerHigh = Color(0xFF303832), surfaceContainerHighest = Color(0xFF3B443D),
    outline = Color(0xFF929E92), outlineVariant = Color(0xFF47524A),
    inverseSurface = Color(0xFFE6EAE2), inverseOnSurface = Color(0xFF2F322D),
    scrim = Color(0xFF000000)
)
