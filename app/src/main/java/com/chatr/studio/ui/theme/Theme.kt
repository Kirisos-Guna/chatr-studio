package com.chatr.studio.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

val ChatGptGreen = Color(0xFF10A37F)

@Immutable
data class ChatPalette(
    val isDark: Boolean,
    val bg: Color,
    val sidebarBg: Color,
    val surface: Color,
    val composerBg: Color,
    val userBubble: Color,
    val cardBg: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val border: Color,
    val sendBg: Color,
    val sendFg: Color,
    val accent: Color,
    val danger: Color,
    val warning: Color
)

private val DarkChatPalette = ChatPalette(
    isDark = true,
    bg = Color(0xFF000000),
    sidebarBg = Color(0xFF000000),
    surface = Color(0xFF101010),
    composerBg = Color(0xFF121212),
    userBubble = Color(0xFF1C1C1C),
    cardBg = Color(0xFF0B0B0B),
    textPrimary = Color(0xFFECECEC),
    textSecondary = Color(0xFFB4B4B4),
    textMuted = Color(0xFF8E8E8E),
    border = Color(0x26FFFFFF),
    sendBg = Color(0xFFFFFFFF),
    sendFg = Color(0xFF000000),
    accent = ChatGptGreen,
    danger = Color(0xFFF97B72),
    warning = Color(0xFFF0B45A)
)

private val LightChatPalette = ChatPalette(
    isDark = false,
    bg = Color(0xFFFFFFFF),
    sidebarBg = Color(0xFFF9F9F9),
    surface = Color(0xFFFFFFFF),
    composerBg = Color(0xFFF4F4F4),
    userBubble = Color(0xFFF4F4F4),
    cardBg = Color(0xFFFFFFFF),
    textPrimary = Color(0xFF0D0D0D),
    textSecondary = Color(0xFF5D5D5D),
    textMuted = Color(0xFF8F8F8F),
    border = Color(0x14000000),
    sendBg = Color(0xFF0D0D0D),
    sendFg = Color(0xFFFFFFFF),
    accent = Color(0xFF0E8A6D),
    danger = Color(0xFFD92D20),
    warning = Color(0xFFB54708)
)

val LocalChatPalette = staticCompositionLocalOf { DarkChatPalette }

private val DarkScheme: ColorScheme = darkColorScheme(
    primary = Color(0xFFFFFFFF),
    onPrimary = Color(0xFF000000),
    secondary = ChatGptGreen,
    background = Color(0xFF000000),
    onBackground = Color(0xFFECECEC),
    surface = Color(0xFF000000),
    onSurface = Color(0xFFECECEC),
    surfaceVariant = Color(0xFF121212),
    onSurfaceVariant = Color(0xFFB4B4B4),
    outline = Color(0xFF262626),
    error = Color(0xFFF97B72)
)

private val LightScheme: ColorScheme = lightColorScheme(
    primary = Color(0xFF0D0D0D),
    onPrimary = Color(0xFFFFFFFF),
    secondary = ChatGptGreen,
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF0D0D0D),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0D0D0D),
    surfaceVariant = Color(0xFFF4F4F4),
    onSurfaceVariant = Color(0xFF5D5D5D),
    outline = Color(0xFFE6E6E6),
    error = Color(0xFFD92D20)
)

private val ChatTypography = Typography(
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Medium, lineHeight = 26.sp),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium, lineHeight = 22.sp),
    bodyLarge = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Normal, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Normal, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Normal, lineHeight = 16.sp),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium, lineHeight = 20.sp)
)

private val ChatShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun ChatrTheme(themeMode: String = "dark", content: @Composable () -> Unit) {
    val dark = when (themeMode) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }
    val palette = if (dark) DarkChatPalette else LightChatPalette

    val view = androidx.compose.ui.platform.LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.setDecorFitsSystemWindows(window, false)
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
        }
    }

    CompositionLocalProvider(LocalChatPalette provides palette) {
        MaterialTheme(
            colorScheme = if (dark) DarkScheme else LightScheme,
            typography = ChatTypography,
            shapes = ChatShapes,
            content = content
        )
    }
}
