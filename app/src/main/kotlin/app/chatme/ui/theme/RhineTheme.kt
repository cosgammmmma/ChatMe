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

// Pioneer panel accents. Text and controls use the higher-contrast shades below.
internal val RhineOrange = Color(0xFFE07639)
internal val RhineYellow = Color(0xFFD4AE53)
internal val RhineTeal = Color(0xFF67A6A1)

internal val rhineDay = lightColorScheme(
    primary = Color(0xFF913E0A),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFF4D7BB),
    onPrimaryContainer = Color(0xFF512505),
    secondary = Color(0xFF2B625F),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFC9DFD9),
    onSecondaryContainer = Color(0xFF153B39),
    tertiary = Color(0xFF78591C),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFF1DFAC),
    onTertiaryContainer = Color(0xFF442F06),
    background = Color(0xFFEAE5D9),
    onBackground = Color(0xFF27251C),
    surface = Color(0xFFF4EEE2),
    onSurface = Color(0xFF27251C),
    surfaceVariant = Color(0xFFDED8C8),
    onSurfaceVariant = Color(0xFF555348),
    outline = Color(0xFF777264),
    outlineVariant = Color(0xFFBCB5A5),
    surfaceContainerLowest = Color(0xFFFCF8EF),
    surfaceContainerLow = Color(0xFFEDE7DB),
    surfaceContainer = Color(0xFFE2DCCD),
    surfaceContainerHigh = Color(0xFFDCD6C7),
    surfaceContainerHighest = Color(0xFFD6D0C2),
    surfaceBright = Color(0xFFF9F4EA),
    surfaceDim = Color(0xFFD3CCBD),
    surfaceTint = Color(0xFF913E0A),
    inverseSurface = Color(0xFF292F2D),
    inverseOnSurface = Color(0xFFE3E1D9),
    inversePrimary = Color(0xFFFF9D61),
)

internal val rhineNight = darkColorScheme(
    primary = Color(0xFFFF9D61),
    onPrimary = Color(0xFF351802),
    primaryContainer = Color(0xFF60361E),
    onPrimaryContainer = Color(0xFFFFDFC7),
    secondary = Color(0xFF89C8BF),
    onSecondary = Color(0xFF092D2A),
    secondaryContainer = Color(0xFF2A4946),
    onSecondaryContainer = Color(0xFFCEF2EA),
    tertiary = Color(0xFFE5C473),
    onTertiary = Color(0xFF362400),
    tertiaryContainer = Color(0xFF514122),
    onTertiaryContainer = Color(0xFFFCE6AD),
    background = Color(0xFF1A201F),
    onBackground = Color(0xFFE3E1D9),
    surface = Color(0xFF212827),
    onSurface = Color(0xFFE3E1D9),
    surfaceVariant = Color(0xFF333B39),
    onSurfaceVariant = Color(0xFFBEC4BC),
    outline = Color(0xFF929A94),
    outlineVariant = Color(0xFF4B5450),
    surfaceContainerLowest = Color(0xFF141918),
    surfaceContainerLow = Color(0xFF1E2524),
    surfaceContainer = Color(0xFF292F2D),
    surfaceContainerHigh = Color(0xFF303735),
    surfaceContainerHighest = Color(0xFF373F3D),
    surfaceBright = Color(0xFF404846),
    surfaceDim = Color(0xFF181E1D),
    surfaceTint = Color(0xFFFF9D61),
    inverseSurface = Color(0xFFEAE5D9),
    inverseOnSurface = Color(0xFF27251C),
    inversePrimary = Color(0xFF913E0A),
)

internal val rhineType = Typography().run {
    copy(
        titleLarge = titleLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = .4.sp),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = .3.sp),
        labelLarge = labelLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = .3.sp),
        labelMedium = labelMedium.copy(fontFamily = FontFamily.Monospace, letterSpacing = .4.sp),
        labelSmall = labelSmall.copy(fontFamily = FontFamily.Monospace, letterSpacing = .5.sp),
    )
}

internal val rhineShapes = Shapes(
    extraSmall = RoundedCornerShape(2.dp),
    small = RoundedCornerShape(4.dp),
    medium = RoundedCornerShape(6.dp),
    large = RoundedCornerShape(8.dp),
    extraLarge = RoundedCornerShape(12.dp),
)
