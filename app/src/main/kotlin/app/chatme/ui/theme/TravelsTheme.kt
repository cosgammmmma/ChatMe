package app.chatme.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val travelsDay = lightColorScheme(
    primary = Color(0xFF304FB9),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDFE7FF),
    onPrimaryContainer = Color(0xFF152957),
    secondary = Color(0xFF3F526A),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDDE5EF),
    onSecondaryContainer = Color(0xFF1C283A),
    tertiary = Color(0xFF94465D),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFDAE2),
    onTertiaryContainer = Color(0xFF471526),
    background = Color(0xFFF6F7F2),
    onBackground = Color(0xFF1D222A),
    surface = Color(0xFFFDFDF9),
    onSurface = Color(0xFF1D222A),
    surfaceVariant = Color(0xFFE7EBEB),
    onSurfaceVariant = Color(0xFF505968),
    outline = Color(0xFF727B88),
    outlineVariant = Color(0xFFC0C7CA),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF3F5F3),
    surfaceContainer = Color(0xFFEDEFEF),
    surfaceContainerHigh = Color(0xFFE5E9EA),
    surfaceContainerHighest = Color(0xFFDFE3E4),
    surfaceBright = Color(0xFFFDFDF9),
    surfaceDim = Color(0xFFD8DCD9),
    surfaceTint = Color(0xFF304FB9),
    inverseSurface = Color(0xFF242B37),
    inverseOnSurface = Color(0xFFF6F7F2),
    inversePrimary = Color(0xFFB6C6FF),
)

internal val travelsNight = darkColorScheme(
    primary = Color(0xFFA7BCFF),
    onPrimary = Color(0xFF0D2456),
    primaryContainer = Color(0xFF263D74),
    onPrimaryContainer = Color(0xFFE5EBFF),
    secondary = Color(0xFFB3C9DD),
    onSecondary = Color(0xFF132A3D),
    secondaryContainer = Color(0xFF2A3B51),
    onSecondaryContainer = Color(0xFFDDEAFF),
    tertiary = Color(0xFFFFAABF),
    onTertiary = Color(0xFF490F25),
    tertiaryContainer = Color(0xFF69293D),
    onTertiaryContainer = Color(0xFFFFDBE4),
    background = Color(0xFF111622),
    onBackground = Color(0xFFF1F2F1),
    surface = Color(0xFF181F2E),
    onSurface = Color(0xFFF1F2F1),
    surfaceVariant = Color(0xFF293548),
    onSurfaceVariant = Color(0xFFB4BFD2),
    outline = Color(0xFF8A9BB7),
    outlineVariant = Color(0xFF424F65),
    surfaceContainerLowest = Color(0xFF0D121C),
    surfaceContainerLow = Color(0xFF171F2B),
    surfaceContainer = Color(0xFF1C2536),
    surfaceContainerHigh = Color(0xFF252F41),
    surfaceContainerHighest = Color(0xFF2D3A51),
    surfaceBright = Color(0xFF354157),
    surfaceDim = Color(0xFF101420),
    surfaceTint = Color(0xFFA7BCFF),
    inverseSurface = Color(0xFFE6EBF0),
    inverseOnSurface = Color(0xFF222835),
    inversePrimary = Color(0xFF304FB9),
)

internal val travelsType = Typography().run {
    copy(
        titleLarge = titleLarge.copy(fontFamily = FontFamily.Serif, letterSpacing = 1.sp),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = .6.sp),
        labelLarge = labelLarge.copy(letterSpacing = .5.sp),
        labelSmall = labelSmall.copy(fontFamily = FontFamily.Monospace, letterSpacing = .3.sp),
    )
}

internal val travelsShapes = Shapes(
    extraSmall = RoundedCornerShape(1.dp),
    small = RoundedCornerShape(2.dp),
    medium = RoundedCornerShape(3.dp),
    large = RoundedCornerShape(4.dp),
    extraLarge = RoundedCornerShape(6.dp),
)
