package com.panpan.tsukimi.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Typography
import androidx.tv.material3.darkColorScheme

object Palette {
    val Bg = Color(0xFF0E1118)
    val Surface = Color(0xFF181D29)
    val SurfaceHigh = Color(0xFF222838)
    val Line = Color(0xFF2A3142)
    val Moon = Color(0xFFF3D27A)
    val MoonDim = Color(0x33F3D27A)
    val Text = Color(0xFFE8EBF2)
    val TextDim = Color(0xFF9AA3B5)
    val Ok = Color(0xFF7BD88F)
    val Bad = Color(0xFFFF8A80)
}

/** 以 960×540dp 为设计基准的 10 英尺尺寸。 */
object Dimens {
    val SafeH = 56.dp
    val SafeV = 28.dp
    val Gap = 16.dp
    val PosterW = 140.dp
    val PosterH = 210.dp
    val FocusBorder = 3.dp
}

private val typography = Typography(
    displaySmall = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.Bold, lineHeight = 42.sp),
    headlineMedium = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold, lineHeight = 36.sp),
    headlineSmall = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold, lineHeight = 30.sp),
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, lineHeight = 28.sp),
    titleMedium = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Medium, lineHeight = 24.sp),
    titleSmall = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium, lineHeight = 21.sp),
    bodyLarge = TextStyle(fontSize = 17.sp, lineHeight = 26.sp),
    bodyMedium = TextStyle(fontSize = 15.sp, lineHeight = 23.sp),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 19.sp),
    labelLarge = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 12.sp),
)

/**
 * 应用主题 + 全局界面缩放：通过放大 density 让所有 dp/sp 等比变大，
 * 远距离或小尺寸屏幕（如 27 英寸显示器）时调大即可。
 */
@Composable
fun TsukimiTheme(uiScale: Float, content: @Composable () -> Unit) {
    val base = LocalDensity.current
    val scaled = Density(base.density * uiScale, base.fontScale)
    CompositionLocalProvider(LocalDensity provides scaled) {
        MaterialTheme(
            colorScheme = darkColorScheme(
                primary = Palette.Moon,
                onPrimary = Color(0xFF1A1A1A),
                secondary = Palette.Moon,
                background = Palette.Bg,
                onBackground = Palette.Text,
                surface = Palette.Surface,
                onSurface = Palette.Text,
                surfaceVariant = Palette.SurfaceHigh,
                onSurfaceVariant = Palette.TextDim,
                border = Palette.Line,
                inverseSurface = Palette.Text,
                inverseOnSurface = Palette.Bg,
            ),
            typography = typography,
        ) {
            // tv-material 的 Text 默认取 LocalContentColor（默认为黑色），全局设为浅色
            CompositionLocalProvider(LocalContentColor provides Palette.Text, content = content)
        }
    }
}
