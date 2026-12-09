package com.example.llamacppondevice.federated.ecg

data class WeightTrainingRow(
    val date: String,
    val dateNumeric: Float,
    val weightKg: Float,
    val bmi: Float
)

data class WeightTrainingPayload(
    val modelType: String,
    val generatedAt: String,
    val featureNames: List<String>,
    val sampleCount: Int,
    val shape: List<Int>,
    val rows: List<WeightTrainingRow>
)

data class StepsTrainingRow(
    val date: String,
    val hour: Int,
    val dow: Int,
    val steps: Int
)

data class StepsTrainingPayload(
    val modelType: String,
    val generatedAt: String,
    val featureNames: List<String>,
    val sampleCount: Int,
    val shape: List<Int>,
    val rows: List<StepsTrainingRow>
)

data class EcgTrainingRow(
    val features: List<Float>,
    val label: Long
)

data class EcgTrainingPayload(
    val modelType: String,
    val generatedAt: String,
    val dataType: String,
    val schemaVersion: String,
    val featureType: String,
    val featureShape: List<Int>,
    val labelType: String,
    val classes: List<String>,
    val sampleCount: Int,
    val rows: List<EcgTrainingRow>
)