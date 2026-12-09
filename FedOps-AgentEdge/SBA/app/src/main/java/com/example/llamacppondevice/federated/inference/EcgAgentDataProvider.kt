package com.example.llamacppondevice.federated.inference

import android.content.Context
import android.net.Uri
import com.example.llamacppondevice.federated.ecg.EcgTrainingExtractor

/** Reuses HealthCollector's already prepared content URI and the verified FL dataset parser. */
class EcgAgentDataProvider(context: Context) {
    private val extractor = EcgTrainingExtractor(context.applicationContext)

    data class Sample(
        val signal: FloatArray,
        val sampleIndex: Int,
        val totalSamples: Int,
        val sourceUri: String
    )

    suspend fun readSample(preparedDatasetUri: String, sampleIndex: Int = 0): Sample {
        require(preparedDatasetUri.isNotBlank()) { "Prepare ECG Dataset in Local Data first" }
        val uri = Uri.parse(preparedDatasetUri)
        require(uri.scheme == "content") { "Expected a HealthCollector content:// dataset URI" }
        val payload = extractor.extract(uri)
        require(payload.rows.isNotEmpty()) { "ECG dataset contains no samples" }
        require(sampleIndex in payload.rows.indices) {
            "ECG sample index $sampleIndex is outside 0..${payload.rows.lastIndex}"
        }
        val values = payload.rows[sampleIndex].features.toFloatArray()
        require(values.size == 256 && values.all(Float::isFinite)) {
            "Selected ECG heartbeat must contain 256 finite float32 samples"
        }
        // Deliberately pass raw extractor features; EcgDynamicOrtRuntime.predict() applies z-score once.
        // If the HealthCollector dataset already contains standardized features, consult its data contract.
        return Sample(values, sampleIndex, payload.sampleCount, uri.toString())
    }
}
