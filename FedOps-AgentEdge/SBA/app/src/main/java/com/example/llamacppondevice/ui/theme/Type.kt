package com.example.llamacppondevice.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private fun appText(size: Int, lineHeight: Int, weight: FontWeight = FontWeight.Normal) = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontSize = size.sp,
    lineHeight = lineHeight.sp,
    fontWeight = weight,
    letterSpacing = 0.sp
)

val Typography = Typography(
    displaySmall = appText(32, 40, FontWeight.SemiBold),
    headlineLarge = appText(28, 36, FontWeight.SemiBold),
    headlineMedium = appText(26, 34, FontWeight.SemiBold),
    headlineSmall = appText(22, 30, FontWeight.SemiBold),
    titleLarge = appText(20, 28, FontWeight.SemiBold),
    titleMedium = appText(16, 24, FontWeight.SemiBold),
    titleSmall = appText(14, 20, FontWeight.Medium),
    bodyLarge = appText(15, 24),
    bodyMedium = appText(14, 22),
    bodySmall = appText(12, 18),
    labelLarge = appText(13, 20, FontWeight.Medium),
    labelMedium = appText(10, 14, FontWeight.Medium),
    labelSmall = appText(11, 16, FontWeight.Medium)
)
