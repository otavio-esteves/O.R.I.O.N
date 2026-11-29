package network.orion.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.view.WindowInsetsController
import network.orion.core.common.appearance.OrionAppearance
import network.orion.core.common.appearance.OrionDisplayMode
import network.orion.core.common.appearance.OrionMaterial
import network.orion.feature.home.LocalOrionPresenceInk
import network.orion.feature.home.LocalOrionPresenceMaterial
import network.orion.feature.home.OrionPresenceInk
import network.orion.feature.home.OrionPresenceMaterial
import network.orion.feature.settings.colors

private val orionShapes = Shapes(
    extraSmall = RoundedCornerShape(5.dp), small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(12.dp),
    extraLarge = RoundedCornerShape(16.dp),
)

@OptIn(ExperimentalTextApi::class)
private fun geistFamily(resource: Int) = FontFamily(
    listOf(400, 450, 470, 500, 520, 540, 550, 570, 580, 600, 620, 650, 700, 730).map(::FontWeight).map { weight ->
        Font(resource, weight, variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)))
    },
)

private val sans = geistFamily(R.font.geist)
private val mono = geistFamily(R.font.geistmono)
private val defaults = Typography()
private val orionTypography = Typography(
    displayLarge = defaults.displayLarge.copy(fontFamily = sans, fontWeight = FontWeight.SemiBold, letterSpacing = (-2).sp),
    displayMedium = defaults.displayMedium.copy(fontFamily = sans, fontWeight = FontWeight.SemiBold, letterSpacing = (-1.8).sp),
    displaySmall = defaults.displaySmall.copy(fontFamily = sans, fontWeight = FontWeight.SemiBold, letterSpacing = (-1.5).sp),
    headlineLarge = defaults.headlineLarge.copy(fontFamily = sans, fontWeight = FontWeight.SemiBold, letterSpacing = (-1.2).sp),
    headlineMedium = defaults.headlineMedium.copy(fontFamily = sans, fontWeight = FontWeight.SemiBold, letterSpacing = (-1).sp),
    headlineSmall = defaults.headlineSmall.copy(fontFamily = sans, fontWeight = FontWeight.SemiBold, letterSpacing = (-.8).sp),
    titleLarge = defaults.titleLarge.copy(fontFamily = sans, fontWeight = FontWeight.SemiBold, letterSpacing = (-.6).sp),
    titleMedium = defaults.titleMedium.copy(fontFamily = sans, fontWeight = FontWeight.SemiBold, letterSpacing = (-.2).sp),
    titleSmall = defaults.titleSmall.copy(fontFamily = sans, fontWeight = FontWeight.SemiBold),
    bodyLarge = defaults.bodyLarge.copy(fontFamily = sans, letterSpacing = 0.sp),
    bodyMedium = defaults.bodyMedium.copy(fontFamily = sans, lineHeight = 21.sp, letterSpacing = 0.sp),
    bodySmall = defaults.bodySmall.copy(fontFamily = sans, letterSpacing = 0.sp),
    labelLarge = defaults.labelLarge.copy(fontFamily = sans, letterSpacing = 0.sp),
    labelMedium = defaults.labelMedium.copy(fontFamily = sans, letterSpacing = 0.sp),
    labelSmall = defaults.labelSmall.copy(fontFamily = mono, letterSpacing = 0.sp),
)

// CSS color-mix(in srgb, …) mixes the encoded sRGB channels.
private fun mix(a: Color, b: Color, weight: Float) = Color(
    a.red + (b.red - a.red) * weight, a.green + (b.green - a.green) * weight,
    a.blue + (b.blue - a.blue) * weight,
)

@Composable
internal fun OrionTheme(appearance: OrionAppearance = OrionAppearance(), content: @Composable () -> Unit) {
    val dark = when (appearance.mode) {
        OrionDisplayMode.DARK -> true
        OrionDisplayMode.LIGHT -> false
        OrionDisplayMode.SYSTEM -> isSystemInDarkTheme()
    }
    val colors = appearance.palette.colors(dark)
    val scheme = remember(dark, colors) {
        val base = if (dark) darkColorScheme() else lightColorScheme()
        val negativeText = if (dark) Color(0xFFFFB4AA) else Color(0xFF913D32)
        val negativeSurface = if (dark) Color(0xFF382827) else Color(0xFFFAEAE5)
        base.copy(
            primary = mix(colors.text, colors.accent, .16f), onPrimary = colors.background,
            primaryContainer = colors.surface, onPrimaryContainer = colors.text,
            secondary = colors.accent, onSecondary = colors.background,
            secondaryContainer = lerp(colors.surface, colors.accent, .10f), onSecondaryContainer = colors.text,
            tertiary = colors.accent, onTertiary = colors.background,
            tertiaryContainer = lerp(colors.surface, colors.accent, .16f), onTertiaryContainer = colors.text,
            background = colors.background, onBackground = colors.text,
            error = negativeText, onError = negativeSurface,
            errorContainer = negativeSurface, onErrorContainer = negativeText,
            surface = colors.surface, onSurface = colors.text, surfaceTint = Color.Transparent,
            surfaceContainerLowest = colors.background, surfaceContainerLow = colors.paper,
            surfaceContainer = colors.surface, surfaceContainerHigh = mix(colors.surface, colors.text, .07f),
            surfaceContainerHighest = lerp(colors.surface, colors.text, .08f),
            surfaceVariant = colors.paper, onSurfaceVariant = colors.muted,
            outline = mix(colors.background, colors.text, .22f), outlineVariant = mix(colors.background, colors.text, if (dark) .14f else .13f),
            inverseSurface = colors.text, inverseOnSurface = colors.background, inversePrimary = colors.plate,
        )
    }
    val view = LocalView.current
    SideEffect {
        val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        view.windowInsetsController?.setSystemBarsAppearance(if (dark) 0 else mask, mask)
    }
    val ink = remember(colors, dark, appearance.palette) { OrionPresenceInk(colors.core, colors.hot, colors.mid, colors.dim, !dark, appearance.palette.name) }
    CompositionLocalProvider(
        LocalOrionPresenceInk provides ink,
        LocalOrionPresenceMaterial provides if (appearance.material == OrionMaterial.CLOUDS) OrionPresenceMaterial.CLOUDS else OrionPresenceMaterial.FILMS,
    ) {
        MaterialTheme(colorScheme = scheme, shapes = orionShapes, typography = orionTypography, content = content)
    }
}
