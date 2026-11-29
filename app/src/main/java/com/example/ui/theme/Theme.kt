package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val DueWiseDarkColorScheme = darkColorScheme(
    primary = ElectricLime,
    onPrimary = ObsidianInk,
    primaryContainer = ElectricLimeDim,
    onPrimaryContainer = ElectricLime,
    secondary = AmberAlert,
    onSecondary = ObsidianInk,
    secondaryContainer = AmberAlertDim,
    onSecondaryContainer = AmberAlert,
    tertiary = CoralOverdue,
    onTertiary = PureMist,
    background = ObsidianVoid,
    onBackground = PureMist,
    surface = LayeredCharcoal,
    onSurface = PureMist,
    surfaceVariant = SlateOnyx,
    onSurfaceVariant = CoolAsh,
    outline = HairlineBorder,
    outlineVariant = HairlineBorder,
    error = CoralOverdue,
    onError = PureMist,
    errorContainer = CoralOverdueDim,
    onErrorContainer = CoralOverdue
)

private val DueWiseShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun DueWiseTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = DueWiseDarkColorScheme,
        typography = DueWiseTypography,
        shapes = DueWiseShapes,
        content = content
    )
}
