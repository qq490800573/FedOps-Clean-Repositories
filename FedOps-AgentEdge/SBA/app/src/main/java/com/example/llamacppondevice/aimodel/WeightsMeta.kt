package com.example.llamacppondevice.aimodel

import com.google.gson.annotations.SerializedName

data class ScalerConfig(
    val mean: List<Float>,
    val scale: List<Float>,
    @SerializedName("var")
    val variance: List<Float>
)

data class ModelConfig(
    val input_size: Int,
    val hidden_size: Int,
    val num_layers: Int,
    val dropout: Float,
    val sequence_length: Int
)

data class WeightsMeta(
    val model_config: ModelConfig,
    val scaler_X: ScalerConfig,
    val scaler_y: ScalerConfig,
    val input_features: List<String>,
    val output_features: List<String>,
    val description: String
)
