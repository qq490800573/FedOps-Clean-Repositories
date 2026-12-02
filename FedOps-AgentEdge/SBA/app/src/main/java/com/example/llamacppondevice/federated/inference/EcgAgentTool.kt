package com.example.llamacppondevice.federated.inference

import android.content.Context
import java.io.File

/** Tool AI entry point. Model binding and HealthCollector input are separate, verified steps. */
class EcgAgentTool(context: Context) : AutoCloseable {
    private val runtime = EcgDynamicOrtRuntime(context.applicationContext)
    private val dataProvider = EcgAgentDataProvider(context.applicationContext)

    fun bind(modelPth: File, registryVersionId: String) = runtime.load(modelPth, registryVersionId)
    fun invoke(ecg256: FloatArray): EcgDynamicOrtRuntime.Result = runtime.predict(ecg256)

    data class DataInference(
        val sampleIndex: Int,
        val totalSamples: Int,
        val result: EcgDynamicOrtRuntime.Result
    )

    suspend fun invokePreparedDataset(datasetUri: String, sampleIndex: Int = 0): DataInference {
        val sample = dataProvider.readSample(datasetUri, sampleIndex)
        val prediction = runtime.predict(sample.signal)
        return DataInference(sample.sampleIndex, sample.totalSamples, prediction)
    }

    override fun close() = runtime.close()
}
