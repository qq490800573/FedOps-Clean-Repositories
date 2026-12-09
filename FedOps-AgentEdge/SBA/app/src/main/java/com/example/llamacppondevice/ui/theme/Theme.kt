package com.example.llamacppondevice.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

private val LightColorScheme = lightColorScheme(
    primary = FedOpsColors.Primary,
    onPrimary = FedOpsColors.Surface,
    primaryContainer = FedOpsColors.PrimaryLighter,
    onPrimaryContainer = FedOpsColors.PrimaryDarker,
    secondary = FedOpsColors.Secondary,
    onSecondary = FedOpsColors.Grey900,
    secondaryContainer = FedOpsColors.SecondaryLighter,
    onSecondaryContainer = FedOpsColors.SecondaryDarker,
    tertiary = FedOpsColors.Warning,
    onTertiary = FedOpsColors.Grey900,
    tertiaryContainer = FedOpsColors.WarningLighter,
    onTertiaryContainer = FedOpsColors.WarningDarker,
    background = FedOpsColors.Background,
    onBackground = FedOpsColors.Text,
    surface = FedOpsColors.Surface,
    onSurface = FedOpsColors.Text,
    surfaceDim = FedOpsColors.Grey300,
    surfaceBright = FedOpsColors.Surface,
    surfaceContainerLowest = FedOpsColors.Surface,
    surfaceContainerLow = FedOpsColors.Background,
    surfaceContainer = FedOpsColors.Surface,
    surfaceContainerHigh = FedOpsColors.Grey50,
    surfaceContainerHighest = FedOpsColors.Grey100,
    surfaceVariant = FedOpsColors.Grey100,
    onSurfaceVariant = FedOpsColors.Muted,
    surfaceTint = FedOpsColors.Primary,
    outline = FedOpsColors.Outline,
    outlineVariant = FedOpsColors.Border,
    error = FedOpsColors.Error,
    onError = FedOpsColors.Surface,
    errorContainer = FedOpsColors.ErrorLighter,
    onErrorContainer = FedOpsColors.ErrorDarker,
    inverseSurface = FedOpsColors.Grey700,
    inverseOnSurface = FedOpsColors.Grey50,
    inversePrimary = FedOpsColors.PrimaryLight,
    scrim = FedOpsColors.Grey900
)

private val DarkColorScheme = darkColorScheme(
    primary = FedOpsColors.PrimaryLight,
    onPrimary = FedOpsColors.PrimaryDarker,
    primaryContainer = FedOpsColors.PrimaryDarker,
    onPrimaryContainer = FedOpsColors.PrimaryLighter,
    secondary = FedOpsColors.Secondary,
    onSecondary = FedOpsColors.Grey900,
    secondaryContainer = FedOpsColors.SecondaryDarker,
    onSecondaryContainer = FedOpsColors.SecondaryLighter,
    tertiary = FedOpsColors.WarningLight,
    onTertiary = FedOpsColors.Grey900,
    tertiaryContainer = FedOpsColors.WarningDarker,
    onTertiaryContainer = FedOpsColors.WarningLighter,
    background = FedOpsColors.DarkBackground,
    onBackground = FedOpsColors.DarkText,
    surface = FedOpsColors.DarkSurface,
    onSurface = FedOpsColors.DarkText,
    surfaceDim = FedOpsColors.Grey900,
    surfaceBright = FedOpsColors.GreyA400,
    surfaceContainerLowest = FedOpsColors.Grey900,
    surfaceContainerLow = FedOpsColors.Grey800,
    surfaceContainer = FedOpsColors.DarkSurface,
    surfaceContainerHigh = FedOpsColors.Grey700,
    surfaceContainerHighest = FedOpsColors.GreyA400,
    surfaceVariant = FedOpsColors.GreyA400,
    onSurfaceVariant = FedOpsColors.DarkMuted,
    outline = FedOpsColors.DarkBorder,
    outlineVariant = FedOpsColors.DarkBorder,
    error = FedOpsColors.ErrorLight,
    onError = FedOpsColors.ErrorDarker,
    errorContainer = FedOpsColors.ErrorDarker,
    onErrorContainer = FedOpsColors.ErrorLighter,
    inverseSurface = FedOpsColors.Grey100,
    inverseOnSurface = FedOpsColors.Grey700,
    inversePrimary = FedOpsColors.Primary,
    scrim = FedOpsColors.Grey900
)

private val FedOpsShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(8.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(8.dp)
)

@Composable
fun LlamacppondeviceTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    // Brand colors stay independent from the device wallpaper by default.
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    CompositionLocalProvider(
        LocalFedOpsStatusColors provides if (darkTheme) DarkStatusColors else LightStatusColors
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = FedOpsShapes,
            content = content
        )
    }
}
