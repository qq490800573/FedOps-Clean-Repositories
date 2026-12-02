package com.example.llamacppondevice.aimodel

data class StepsModelMeta(
    val window_size: Int,          // 48
    val input_dim: Int,            // 7
    val use_log1p_target: Boolean, // true/false
    val roll_window: Int,          // 6

    val feature_mean: List<Float>, // length 7
    val feature_std: List<Float>,  // length 7
    val target_mean: Float,
    val target_std: Float,
)
