package com.example.llamacppondevice.federated.runtime

import com.example.llamacppondevice.federated.flower.FlowerParameters
import com.example.llamacppondevice.federated.flower.FlowerTensorLayout


/**
 * Runtime-independent training contract used by FedOpsClientManager.
 *
 * FedOpsClientManager should not know whether the actual task is
 * ECG, MNIST, Fitbit, ORT, etc.
 */
interface FederatedTrainingRuntime {
    val defaultFitConfig: FitConfig get() = FitConfig()
    suspend fun authorizeExecution() {}
    suspend fun authorizeMainExecution() { authorizeExecution() }
    suspend fun evaluateFederated(parameters: FlowerParameters): EvaluateExecutionResult = evaluate(parameters)

    /**
     * Parameter layout expected from FIT_INS.
     *
     * Flower parameters do not contain tensor names, so the runtime
     * must provide the ordered parameter contract.
     */
    val parameterLayout: List<FlowerTensorLayout>


    /**
     * Validate decoded FIT_INS parameters before local training.
     */
    fun validate(
        parameters: FlowerParameters
    )


    /**
     * Execute one local federated training round.
     */
    suspend fun fit(
        parameters: FlowerParameters,
        config: FitConfig
    ): FitExecutionResult


    /**
     * Evaluate the current global parameters using local data.
     */
    suspend fun evaluate(
        parameters: FlowerParameters
    ): EvaluateExecutionResult
}


/**
 * Runtime-neutral FIT_INS training configuration.
 *
 * Current ECG FedOps task provides:
 *
 * local_epochs
 * batch_size
 * num_rounds
 *
 * learning_rate is not currently provided by FIT_INS,
 * therefore Android uses the compatibility default 0.001.
 */
data class FitConfig(

    val localEpochs: Int =
        1,

    val batchSize: Int =
        32,

    val learningRate: Float =
        0.001f,

    val numRounds: Int? =
        null
)


/**
 * Runtime-neutral local training result.
 *
 * FedOpsClientManager will later convert this into FIT_RES.
 */
data class FitExecutionResult(

    val parameters: FlowerParameters,

    val numExamples: Int,

    val loss: Float,

    val accuracy: Float?,

    val message: String =
        "",

    val primaryMetric: String? = if (accuracy != null) "accuracy" else null,
    val additionalMetrics: Map<String, Double> = emptyMap()
)


/**
 * Runtime-neutral local evaluation result.
 */
data class EvaluateExecutionResult(

    val numExamples: Int,

    val loss: Float,

    val accuracy: Float?,

    val message: String =
        "",

    val primaryMetric: String? = if (accuracy != null) "accuracy" else null,
    val additionalMetrics: Map<String, Double> = emptyMap()
)
/** Only measured, finite metrics. Reserved protocol/loss fields cannot be shadowed. */
fun measuredRuntimeMetrics(accuracy: Float?, primary: String?, additional: Map<String, Double>): Map<String, Double> {
    require(primary == null || primary.matches(Regex("[a-z][a-z0-9_]{0,63}")))
    require(additional.keys.none { it in setOf("loss", "final_loss", "accuracy", "num_examples") || it.startsWith("fedops") })
    require(additional.all { (k,v) -> k.matches(Regex("[a-z][a-z0-9_]{0,63}")) && v.isFinite() })
    val result = additional.toMutableMap()
    if (accuracy != null) { require(accuracy.isFinite()); result["accuracy"] = accuracy.toDouble() }
    require(primary == null || primary in result) { "EVALUATION_PRIMARY_METRIC_MISSING" }
    return result
}
