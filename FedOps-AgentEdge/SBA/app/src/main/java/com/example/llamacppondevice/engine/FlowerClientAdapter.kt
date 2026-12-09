package com.example.llamacppondevice.engine

import android.util.Log

data class FlowerParameters(
    val tensors: List<TensorSpec>
)

data class FlowerFitResult(
    val parameters: FlowerParameters,
    val numExamples: Int,
    val loss: Double,
    val trainingResult: WeightLocalTrainingResult
)

data class FlowerEvaluateResult(
    val loss: Double,
    val numExamples: Int,
    val metrics: Map<String, Double>
)

class FlowerClientAdapter(
    private val trainer: WeightLocalTrainer
) {
    companion object {
        private const val TAG = "FlowerClientAdapter"
    }

    fun setParameters(parameters: FlowerParameters) {
        Log.i(TAG, "setParameters called tensorCount=${parameters.tensors.size}")
        parameters.tensors.forEachIndexed { index, tensor ->
            Log.i(
                TAG,
                "GLOBAL_PARAMS_RECEIVED[$index] name=${tensor.name} shape=${tensor.shape.contentToString()} valueCount=${tensor.values.size}"
            )
        }
        trainer.setLstmParameters(
            WeightLstmParameters(parameters.tensors)
        )
    }

    fun getParameters(): FlowerParameters {
        Log.i(TAG, "getParameters called")

        val current = trainer.getOrInitializeLstmParameters()

        current.tensors.forEachIndexed { index, tensor ->
            Log.i(
                TAG,
                "GLOBAL_PARAMS_EXPORTED[$index] name=${tensor.name} shape=${tensor.shape.contentToString()} valueCount=${tensor.values.size}"
            )
        }

        return FlowerParameters(
            tensors = current.tensors.map { tensor ->
                TensorSpec(
                    name = tensor.name,
                    shape = tensor.shape.copyOf(),
                    values = tensor.values.copyOf()
                )
            }
        )
    }

    fun fit(
        payloadJson: String,
        serverParameters: FlowerParameters? = null,
        localEpochs: Int? = null,
        onStatus: ((String) -> Unit)? = null
    ): FlowerFitResult {
        Log.i(
            TAG,
            "fit() called serverTensorCount=${serverParameters?.tensors?.size ?: 0} localEpochs=$localEpochs"
        )

        if (serverParameters != null) {
            setParameters(serverParameters)
        }

        val trainingResult = trainer.trainLstm(
            payloadJson = payloadJson,
            onStatus = { status ->
                Log.i(TAG, "fit status: $status")
                onStatus?.invoke(status)
            },
            epochsOverride = localEpochs
        )

        val updated = trainer.getOrInitializeLstmParameters()

        return FlowerFitResult(
            parameters = FlowerParameters(updated.tensors),
            numExamples = trainingResult.sampleCount,
            loss = trainingResult.finalLoss,
            trainingResult = trainingResult
        )
    }

    fun evaluate(
        payloadJson: String,
        serverParameters: FlowerParameters? = null
    ): FlowerEvaluateResult {
        Log.i(
            TAG,
            "evaluate() called serverTensorCount=${serverParameters?.tensors?.size ?: 0}"
        )

        if (serverParameters != null) {
            setParameters(serverParameters)
        }

        val eval = trainer.evaluateLstm(payloadJson)

        return FlowerEvaluateResult(
            loss = eval.loss,
            numExamples = eval.numExamples,
            metrics = mapOf(
                "mae" to eval.mae,
                "mse" to eval.mse,
                "rmse" to eval.rmse,
            )
        )
    }
}
