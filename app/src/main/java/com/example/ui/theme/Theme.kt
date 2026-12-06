package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Immutable
data class AegisExtendedColors(
    val voidBackground: Color = PureWhite,
    val baseSurface: Color = PureWhite,
    val titaniumCard: Color = PureWhite,
    val titaniumRaised: Color = PorcelainSurface,
    val emerald: Color = EmeraldCore,
    val emeraldBright: Color = EmeraldCore,
    val emeraldContainer: Color = EmeraldContainer,
    val sapphire: Color = SapphireCore,
    val sapphireContainer: Color = SapphireDeep,
    val amber: Color = AmberStandby,
    val amberBright: Color = AmberGlow,
    val amberContainer: Color = AmberContainer,
    val crimson: Color = CrimsonAlert,
    val crimsonContainer: Color = CrimsonContainer,
    val bevelSpecular: Color = BevelTopSpecular,
    val bevelSide: Color = BevelSideSheen,
    val bevelShadow: Color = BevelBottomEdge
)

val LocalAegisColors = staticCompositionLocalOf { AegisExtendedColors() }

private val AegisLightColorScheme = lightColorScheme(
    primary = PitchBlack,
    onPrimary = PureWhite,
    primaryContainer = PorcelainRecessed,
    onPrimaryContainer = InkBlack,
    secondary = InkBlack,
    onSecondary = PureWhite,
    secondaryContainer = PorcelainSurface,
    onSecondaryContainer = InkBlack,
    tertiary = EmeraldCore,
    onTertiary = PureWhite,
    tertiaryContainer = EmeraldContainer,
    onTertiaryContainer = EmeraldDeep,
    background = PureWhite,
    onBackground = InkBlack,
    surface = PureWhite,
    onSurface = InkBlack,
    surfaceVariant = PorcelainSurface,
    onSurfaceVariant = InkCharcoal,
    outline = CeramicBorder,
    outlineVariant = PorcelainRecessed,
    error = CrimsonAlert,
    onError = PureWhite,
    errorContainer = CrimsonContainer,
    onErrorContainer = CrimsonBright
)

private val AegisShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(30.dp)
)

@Composable
fun AegisShieldTheme(
    content: @Composable () -> Unit
) {
    CompositionLocalProvider(
        LocalAegisColors provides AegisExtendedColors()
    ) {
        MaterialTheme(
            colorScheme = AegisLightColorScheme,
            typography = AegisTypography,
            shapes = AegisShapes,
            content = content
        )
    }
}
