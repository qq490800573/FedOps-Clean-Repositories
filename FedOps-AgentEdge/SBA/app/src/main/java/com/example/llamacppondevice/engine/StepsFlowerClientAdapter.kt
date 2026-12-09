package com.example.llamacppondevice.engine

import android.util.Log

class StepsFlowerClientAdapter(
    private val trainer: StepsLocalTrainer
) {
    companion object {
        private const val TAG = "StepsFlowerClientAdapter"
    }

    fun setParameters(parameters: StepsLinearParameters) {
        Log.i(TAG, "setParameters called tensorCount=${parameters.tensors.size}")
        trainer.setParameters(parameters)
    }

    fun getParameters(): StepsLinearParameters {
        Log.i(TAG, "getParameters called")
        return trainer.getParameters() ?: StepsLinearParameterLayout.zeroParameters()
    }

    fun fit(
        payloadJson: String,
        serverParameters: StepsLinearParameters? = null,
        localEpochs: Int? = null,
        onStatus: ((String) -> Unit)? = null
    ): FlowerFitResult {
        serverParameters?.let { setParameters(it) }
        val trainingResult = trainer.train(
            payloadJson = payloadJson,
            serverParameters = null,
            epochsOverride = localEpochs,
            onStatus = { status ->
                Log.i(TAG, "fit status: $status")
                onStatus?.invoke(status)
            }
        )
        val updated = trainer.getParameters() ?: StepsLinearParameterLayout.zeroParameters()
        return FlowerFitResult(
            parameters = FlowerParameters(updated.tensors),
            numExamples = trainingResult.sequenceCount,
            loss = trainingResult.finalLoss,
            trainingResult = WeightLocalTrainingResult(
                success = trainingResult.success,
                message = trainingResult.message,
                sampleCount = trainingResult.sampleCount,
                sequenceCount = trainingResult.sequenceCount,
                featureCount = trainingResult.featureCount,
                epochs = trainingResult.epochs,
                finalLoss = trainingResult.finalLoss,
                modelFilePath = trainingResult.modelFilePath,
                weights = DoubleArray(0),
                bias = 0.0,
                xMean = DoubleArray(0),
                xStd = DoubleArray(0),
                yMean = 0.0,
                yStd = 1.0,
                finalTrainLoss = trainingResult.finalTrainLoss,
                finalTestLoss = trainingResult.finalTestLoss,
                trainSequenceCount = trainingResult.trainSequenceCount,
                testSequenceCount = trainingResult.testSequenceCount
            )
        )
    }

    fun evaluate(
        payloadJson: String,
        serverParameters: StepsLinearParameters? = null
    ): FlowerEvaluateResult {
        serverParameters?.let { setParameters(it) }
        val eval = trainer.evaluate(payloadJson)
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
