package app.chatme.ui.theme

import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat

private val blue = Color(0xFF4D6BFE)
private val defaultDay = lightColorScheme(
    primary = blue,
    onPrimary = Color.White,
    background = Color(0xFFF7F7F8),
    surface = Color.White,
    onSurface = Color(0xFF1C1C1E),
    primaryContainer = Color(0xFFDFE9FF),
    onPrimaryContainer = Color(0xFF192F55),
)
private val defaultNight = darkColorScheme(
    primary = blue,
    background = Color(0xFF212121),
    surface = Color(0xFF2B2B2B),
    primaryContainer = Color(0xFF2B406C),
    onPrimaryContainer = Color(0xFFE4ECFF),
)

private val terminalNight = darkColorScheme(
    primary = Color(0xFFA0FF89),
    onPrimary = Color(0xFF0D2811),
    primaryContainer = Color(0xFF243C2C),
    onPrimaryContainer = Color(0xFFDFFFD9),
    secondary = Color(0xFF81DCCE),
    onSecondary = Color(0xFF092823),
    secondaryContainer = Color(0xFF193C36),
    onSecondaryContainer = Color(0xFFBBF9EC),
    tertiary = Color(0xFFFFC777),
    onTertiary = Color(0xFF442B0D),
    tertiaryContainer = Color(0xFF493820),
    onTertiaryContainer = Color(0xFFFFE3B7),
    background = Color(0xFF0C1210),
    onBackground = Color(0xFFE1ECE4),
    surface = Color(0xFF111B17),
    onSurface = Color(0xFFE1ECE4),
    surfaceVariant = Color(0xFF26332C),
    onSurfaceVariant = Color(0xFFA9BDB0),
    outline = Color(0xFF728C7C),
    outlineVariant = Color(0xFF384B40),
    surfaceContainerLowest = Color(0xFF0A100D),
    surfaceContainerLow = Color(0xFF131E18),
    surfaceContainer = Color(0xFF19261F),
    surfaceContainerHigh = Color(0xFF213028),
    surfaceContainerHighest = Color(0xFF2A3931),
    surfaceBright = Color(0xFF313F36),
    surfaceDim = Color(0xFF0C1210),
    surfaceTint = Color(0xFFA0FF89),
    inverseSurface = Color(0xFFDCE9DE),
    inverseOnSurface = Color(0xFF19261F),
    inversePrimary = Color(0xFF246334),
)

private val terminalDay = lightColorScheme(
    primary = Color(0xFF216136),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD4EBCF),
    onPrimaryContainer = Color(0xFF14351D),
    secondary = Color(0xFF17685B),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCEEAE3),
    onSecondaryContainer = Color(0xFF0E3F36),
    tertiary = Color(0xFF81500C),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFAE4BC),
    onTertiaryContainer = Color(0xFF4B300B),
    background = Color(0xFFF1F5ED),
    onBackground = Color(0xFF17271D),
    surface = Color(0xFFFAFCF6),
    onSurface = Color(0xFF17271D),
    surfaceVariant = Color(0xFFDEE7DB),
    onSurfaceVariant = Color(0xFF495D4F),
    outline = Color(0xFF718674),
    outlineVariant = Color(0xFFBBCBBA),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF3F7F0),
    surfaceContainer = Color(0xFFECF1E8),
    surfaceContainerHigh = Color(0xFFE4EBE0),
    surfaceContainerHighest = Color(0xFFDCE5D8),
    surfaceBright = Color(0xFFFAFCF6),
    surfaceDim = Color(0xFFD7DFD4),
    surfaceTint = Color(0xFF216136),
    inverseSurface = Color(0xFF233329),
    inverseOnSurface = Color(0xFFE9F2E6),
    inversePrimary = Color(0xFFA0FF89),
)

internal fun palette(style: UiStyle, dark: Boolean): ColorScheme = when (style) {
    UiStyle.DEFAULT, UiStyle.CUSTOM -> if (dark) defaultNight else defaultDay
    UiStyle.TERMINAL -> if (dark) terminalNight else terminalDay
    UiStyle.TRAVELS -> if (dark) travelsNight else travelsDay
    UiStyle.RHINE -> if (dark) rhineNight else rhineDay
}

internal val LocalTerminal = staticCompositionLocalOf { false }
internal val LocalTravels = staticCompositionLocalOf { false }
internal val LocalRhine = staticCompositionLocalOf { false }

@Composable
internal fun DialogSystemBars() {
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window ?: return
    val light = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    SideEffect {
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
    }
}

private val defaultType = Typography()
private val terminalType = defaultType.copy(
    titleLarge = defaultType.titleLarge.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold),
    titleMedium = defaultType.titleMedium.copy(fontFamily = FontFamily.Monospace),
    labelLarge = defaultType.labelLarge.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold),
    labelMedium = defaultType.labelMedium.copy(fontFamily = FontFamily.Monospace),
    labelSmall = defaultType.labelSmall.copy(fontFamily = FontFamily.Monospace),
)
private val defaultShapes = Shapes()
private val terminalShapes = Shapes(
    extraSmall = CutCornerShape(2.dp),
    small = CutCornerShape(4.dp),
    medium = CutCornerShape(6.dp),
    large = CutCornerShape(8.dp),
    extraLarge = CutCornerShape(12.dp),
)

@Composable
internal fun ChatMeTheme(style: UiStyle, dark: Boolean, content: @Composable () -> Unit) {
    val terminal = style == UiStyle.TERMINAL
    val travels = style == UiStyle.TRAVELS
    val rhine = style == UiStyle.RHINE
    CompositionLocalProvider(LocalTerminal provides terminal, LocalTravels provides travels, LocalRhine provides rhine) {
        MaterialTheme(
            colorScheme = palette(style, dark),
            typography = when {
                terminal -> terminalType
                travels -> travelsType
                rhine -> rhineType
                else -> defaultType
            },
            shapes = when {
                terminal -> terminalShapes
                travels -> travelsShapes
                rhine -> rhineShapes
                else -> defaultShapes
            },
            content = content,
        )
    }
}
