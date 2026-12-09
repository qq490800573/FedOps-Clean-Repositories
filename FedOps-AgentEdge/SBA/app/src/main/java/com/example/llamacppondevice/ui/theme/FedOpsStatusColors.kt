package com.example.llamacppondevice.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

@Immutable
data class FedOpsStatusColors(
    val info: Color,
    val onInfo: Color,
    val infoContainer: Color,
    val onInfoContainer: Color,
    val warning: Color,
    val onWarning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
    val success: Color,
    val onSuccess: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    val disabledText: Color
)

internal val LightStatusColors = FedOpsStatusColors(
    info = FedOpsColors.Info,
    onInfo = FedOpsColors.Grey0,
    infoContainer = FedOpsColors.InfoLighter,
    onInfoContainer = FedOpsColors.InfoDarker,
    warning = FedOpsColors.Warning,
    onWarning = FedOpsColors.Grey900,
    warningContainer = FedOpsColors.WarningLighter,
    onWarningContainer = FedOpsColors.WarningDarker,
    success = FedOpsColors.Success,
    onSuccess = FedOpsColors.Grey900,
    successContainer = FedOpsColors.SuccessLighter,
    onSuccessContainer = FedOpsColors.SuccessDarker,
    disabledText = FedOpsColors.TextDisabled
)

internal val DarkStatusColors = FedOpsStatusColors(
    info = FedOpsColors.InfoLight,
    onInfo = FedOpsColors.InfoDarker,
    infoContainer = FedOpsColors.InfoDarker,
    onInfoContainer = FedOpsColors.InfoLighter,
    warning = FedOpsColors.WarningLight,
    onWarning = FedOpsColors.Grey900,
    warningContainer = FedOpsColors.WarningDarker,
    onWarningContainer = FedOpsColors.WarningLighter,
    success = FedOpsColors.SuccessLight,
    onSuccess = FedOpsColors.SuccessDarker,
    successContainer = FedOpsColors.SuccessDarker,
    onSuccessContainer = FedOpsColors.SuccessLighter,
    disabledText = FedOpsColors.Grey600
)

internal val LocalFedOpsStatusColors = staticCompositionLocalOf { LightStatusColors }

val MaterialTheme.fedOpsStatusColors: FedOpsStatusColors
    @Composable
    @ReadOnlyComposable
    get() = LocalFedOpsStatusColors.current
