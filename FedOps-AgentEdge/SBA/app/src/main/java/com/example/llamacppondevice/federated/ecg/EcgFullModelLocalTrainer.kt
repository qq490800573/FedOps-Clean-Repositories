package com.example.llamacppondevice.federated.ecg

import android.content.Context
import android.util.Log
import com.example.llamacppondevice.federated.flower.FlowerParameters
import com.example.llamacppondevice.federated.flower.FlowerTensor
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Compatibility-first full-model ECG trainer.
 *
 * Goal of this phase:
 *   Android must behave like an existing FedOps PyTorch client without any
 *   Server/runtime changes.
 *
 * Therefore all 14 tensors transported by the current FedOps ECG Task are
 * initialized from FIT_INS, trained locally, and returned in the same order.
 *
 * Model implemented here mirrors the current ECG1DCNN:
 *
 *   Conv1d(1, 32, 7, padding=3, bias=false)
 *   GroupNorm(4, 32)
 *   GELU
 *   MaxPool1d(2)
 *
 *   Conv1d(32, 64, 5, padding=2, bias=false)
 *   GroupNorm(8, 64)
 *   GELU
 *   MaxPool1d(2)
 *
 *   Conv1d(64, 128, 3, padding=1, bias=false)
 *   GroupNorm(8, 128)
 *   GELU
 *   MaxPool1d(2)
 *
 *   Conv1d(128, 128, 3, padding=1, bias=false)
 *   GroupNorm(8, 128)
 *   GELU
 *   AdaptiveAvgPool1d(1)
 *
 *   Dropout(0.20)
 *   Linear(128, 5)
 *
 * This implementation intentionally does not depend on a separately packaged
 * model/checkpoint. The authoritative initial state for every federated round
 * is the 14-tensor FIT_INS payload from the existing FedOps Server.
 *
 * Once the compatibility loop is proven, this class can be replaced by a
 * production Android training backend (for example an ORT training package
 * with an explicit parameter import/export bridge) without changing the
 * Flower/FedOps contract around it.
 */
class EcgFullModelLocalTrainer(
    context: Context
) {

    companion object {
        private const val TAG = "EcgFullModelTrainer"

        private const val DEFAULT_EPOCHS = 1
        private const val DEFAULT_BATCH_SIZE = 32
        private const val DEFAULT_LEARNING_RATE = 0.001f
        private const val SHUFFLE_SEED = 42

        private const val GROUP_NORM_EPS = 1e-5f
        private const val DROPOUT_P = 0.20f

        private const val GN1_GROUPS = 4
        private const val GN2_GROUPS = 8
        private const val GN3_GROUPS = 8
        private const val GN4_GROUPS = 8
    }

    private val appContext =
        context.applicationContext

    data class Metrics(
        val loss: Float,
        val accuracy: Float
    )

    data class Result(
        val success: Boolean,
        val sampleCount: Int,
        val epochs: Int,
        val batchSize: Int,
        val learningRate: Float,
        val initialLoss: Float,
        val finalLoss: Float,
        val initialAccuracy: Float,
        val finalAccuracy: Float,
        val updatedParameters: FlowerParameters,
        val updateFilePath: String,
        val message: String
    )

    private class ModelState(
        val conv1: FloatArray,
        val gn1Weight: FloatArray,
        val gn1Bias: FloatArray,

        val conv2: FloatArray,
        val gn2Weight: FloatArray,
        val gn2Bias: FloatArray,

        val conv3: FloatArray,
        val gn3Weight: FloatArray,
        val gn3Bias: FloatArray,

        val conv4: FloatArray,
        val gn4Weight: FloatArray,
        val gn4Bias: FloatArray,

        val classifierWeight: FloatArray,
        val classifierBias: FloatArray
    )

    private class Gradients(
        val conv1: FloatArray,
        val gn1Weight: FloatArray,
        val gn1Bias: FloatArray,

        val conv2: FloatArray,
        val gn2Weight: FloatArray,
        val gn2Bias: FloatArray,

        val conv3: FloatArray,
        val gn3Weight: FloatArray,
        val gn3Bias: FloatArray,

        val conv4: FloatArray,
        val gn4Weight: FloatArray,
        val gn4Bias: FloatArray,

        val classifierWeight: FloatArray,
        val classifierBias: FloatArray
    )

    private class GroupNormCache(
        val xHat: Array<FloatArray>,
        val invStdByGroup: FloatArray,
        val groups: Int
    )

    private class BlockCache(
        val input: Array<FloatArray>,
        val groupNorm: GroupNormCache,
        val geluInput: Array<FloatArray>,
        val poolArgmax: Array<IntArray>?
    )

    private class BlockResult(
        val output: Array<FloatArray>,
        val cache: BlockCache
    )

    private class ForwardCache(
        val block1: BlockCache,
        val block2: BlockCache,
        val block3: BlockCache,
        val block4: BlockCache,
        val pooled: FloatArray,
        val dropoutMask: FloatArray
    )

    private class ForwardResult(
        val logits: FloatArray,
        val cache: ForwardCache
    )

    fun train(
        payload: EcgTrainingPayload,
        initialParameters: FlowerParameters,
        epochs: Int = DEFAULT_EPOCHS,
        batchSize: Int = DEFAULT_BATCH_SIZE,
        learningRate: Float = DEFAULT_LEARNING_RATE,
        onProgress: (String) -> Unit = {}
    ): Result {

        validatePayload(
            payload = payload,
            epochs = epochs,
            batchSize = batchSize,
            learningRate = learningRate
        )

        EcgParameterContract.validate(
            initialParameters
        )

        onProgress(
            "ECG_FULL_MODEL_LOADING " +
                    "tensors=${initialParameters.tensors.size}"
        )

        val state =
            stateFromFlowerParameters(
                initialParameters
            )

        val initialMetrics =
            evaluate(
                payload = payload,
                parameters = state
            )

        onProgress(
            "ECG_FULL_TRAIN_START " +
                    "samples=${payload.sampleCount} " +
                    "epochs=$epochs " +
                    "batchSize=$batchSize " +
                    "lr=$learningRate " +
                    "loss=${format(initialMetrics.loss)} " +
                    "accuracy=${format(initialMetrics.accuracy)}"
        )

        val order =
            IntArray(
                payload.sampleCount
            ) { index ->
                index
            }

        for (
        epochIndex in
        0 until epochs
        ) {

            shuffle(
                order = order,
                random = Random(
                    SHUFFLE_SEED +
                            epochIndex
                )
            )

            var batchStart =
                0

            while (
                batchStart <
                order.size
            ) {

                val batchEnd =
                    minOf(
                        batchStart +
                                batchSize,
                        order.size
                    )

                val gradients =
                    zeroGradients(
                        state
                    )

                var batchCount =
                    0

                for (
                position in
                batchStart until batchEnd
                ) {

                    val sampleIndex =
                        order[position]

                    val row =
                        payload.rows[
                            sampleIndex
                        ]

                    val label =
                        row.label
                            .toInt()

                    val random =
                        Random(
                            SHUFFLE_SEED *
                                    1000003 +
                                    epochIndex *
                                    1009 +
                                    sampleIndex
                        )

                    accumulateSampleGradients(
                        signal =
                            row.features.toFloatArray(),

                        label =
                            label,

                        state =
                            state,

                        gradients =
                            gradients,

                        random =
                            random
                    )

                    batchCount += 1
                }

                applyGradients(
                    state = state,
                    gradients = gradients,
                    learningRate = learningRate,
                    divisor = batchCount
                )

                batchStart =
                    batchEnd

                onProgress(
                    "ECG_FULL_BATCH " +
                            "epoch=${epochIndex + 1}/$epochs " +
                            "processed=$batchEnd/${order.size}"
                )
            }

            val epochMetrics =
                evaluate(
                    payload = payload,
                    parameters = state
                )

            onProgress(
                "ECG_FULL_EPOCH ${epochIndex + 1}/$epochs " +
                        "loss=${format(epochMetrics.loss)} " +
                        "accuracy=${format(epochMetrics.accuracy)}"
            )
        }

        val finalMetrics =
            evaluate(
                payload = payload,
                parameters = state
            )

        val updatedParameters =
            toFlowerParameters(
                state
            )

        EcgParameterContract.validate(
            updatedParameters
        )

        val updateFile =
            writeTrainingSummary(
                payload = payload,
                epochs = epochs,
                batchSize = batchSize,
                learningRate = learningRate,
                initialMetrics = initialMetrics,
                finalMetrics = finalMetrics,
                updatedParameters = updatedParameters
            )

        Log.i(
            TAG,
            "Full-model ECG local training complete: " +
                    "samples=${payload.sampleCount}, " +
                    "epochs=$epochs, " +
                    "batchSize=$batchSize, " +
                    "lr=$learningRate, " +
                    "initialLoss=${initialMetrics.loss}, " +
                    "finalLoss=${finalMetrics.loss}, " +
                    "initialAccuracy=${initialMetrics.accuracy}, " +
                    "finalAccuracy=${finalMetrics.accuracy}, " +
                    "tensors=${updatedParameters.tensors.size}"
        )

        return Result(
            success = true,
            sampleCount = payload.sampleCount,
            epochs = epochs,
            batchSize = batchSize,
            learningRate = learningRate,
            initialLoss = initialMetrics.loss,
            finalLoss = finalMetrics.loss,
            initialAccuracy = initialMetrics.accuracy,
            finalAccuracy = finalMetrics.accuracy,
            updatedParameters = updatedParameters,
            updateFilePath = updateFile.absolutePath,
            message = "ECG full-model local training complete"
        )
    }

    fun evaluate(
        payload: EcgTrainingPayload,
        initialParameters: FlowerParameters
    ): Metrics {

        require(
            payload.sampleCount >
                    0
        ) {
            "ECG local evaluation requires at least one sample"
        }

        EcgParameterContract.validate(
            initialParameters
        )

        return evaluate(
            payload =
                payload,

            parameters =
                stateFromFlowerParameters(
                    initialParameters
                )
        )
    }

    private fun validatePayload(
        payload: EcgTrainingPayload,
        epochs: Int,
        batchSize: Int,
        learningRate: Float
    ) {

        require(
            payload.sampleCount >
                    0
        ) {
            "ECG local training requires at least one sample"
        }

        require(
            payload.rows.size ==
                    payload.sampleCount
        ) {
            "ECG payload sampleCount mismatch: " +
                    "declared=${payload.sampleCount}, " +
                    "actual=${payload.rows.size}"
        }

        require(
            epochs >
                    0
        ) {
            "epochs must be greater than zero"
        }

        require(
            batchSize >
                    0
        ) {
            "batchSize must be greater than zero"
        }

        require(
            learningRate.isFinite() &&
                    learningRate >
                    0f
        ) {
            "learningRate must be finite and greater than zero"
        }

        payload.rows
            .forEachIndexed {
                    index,
                    row ->

                require(
                    row.features.size ==
                            EcgParameterContract.INPUT_LENGTH
                ) {
                    "ECG row[$index] must contain " +
                            "${EcgParameterContract.INPUT_LENGTH} values, " +
                            "actual=${row.features.size}"
                }

                require(
                    row.features.all {
                        it.isFinite()
                    }
                ) {
                    "ECG row[$index] contains NaN/Inf"
                }

                val label =
                    row.label
                        .toInt()

                require(
                    label in
                            0 until
                            EcgParameterContract.NUM_CLASSES
                ) {
                    "ECG row[$index] label out of range: $label"
                }
            }
    }

    private fun stateFromFlowerParameters(
        parameters: FlowerParameters
    ): ModelState {

        val byName =
            parameters
                .tensors
                .associateBy {
                    it.name
                }

        fun values(
            name: String
        ): FloatArray {

            return byName[name]
                ?.values
                ?.copyOf()
                ?: error(
                    "Missing ECG parameter: $name"
                )
        }

        return ModelState(
            conv1 =
                values(
                    EcgParameterContract.CONV1_WEIGHT
                ),

            gn1Weight =
                values(
                    EcgParameterContract.GN1_WEIGHT
                ),

            gn1Bias =
                values(
                    EcgParameterContract.GN1_BIAS
                ),

            conv2 =
                values(
                    EcgParameterContract.CONV2_WEIGHT
                ),

            gn2Weight =
                values(
                    EcgParameterContract.GN2_WEIGHT
                ),

            gn2Bias =
                values(
                    EcgParameterContract.GN2_BIAS
                ),

            conv3 =
                values(
                    EcgParameterContract.CONV3_WEIGHT
                ),

            gn3Weight =
                values(
                    EcgParameterContract.GN3_WEIGHT
                ),

            gn3Bias =
                values(
                    EcgParameterContract.GN3_BIAS
                ),

            conv4 =
                values(
                    EcgParameterContract.CONV4_WEIGHT
                ),

            gn4Weight =
                values(
                    EcgParameterContract.GN4_WEIGHT
                ),

            gn4Bias =
                values(
                    EcgParameterContract.GN4_BIAS
                ),

            classifierWeight =
                values(
                    EcgParameterContract.WEIGHT_PARAMETER_NAME
                ),

            classifierBias =
                values(
                    EcgParameterContract.BIAS_PARAMETER_NAME
                )
        )
    }

    private fun toFlowerParameters(
        state: ModelState
    ): FlowerParameters {

        val valuesByName =
            mapOf(
                EcgParameterContract.CONV1_WEIGHT to state.conv1,
                EcgParameterContract.GN1_WEIGHT to state.gn1Weight,
                EcgParameterContract.GN1_BIAS to state.gn1Bias,

                EcgParameterContract.CONV2_WEIGHT to state.conv2,
                EcgParameterContract.GN2_WEIGHT to state.gn2Weight,
                EcgParameterContract.GN2_BIAS to state.gn2Bias,

                EcgParameterContract.CONV3_WEIGHT to state.conv3,
                EcgParameterContract.GN3_WEIGHT to state.gn3Weight,
                EcgParameterContract.GN3_BIAS to state.gn3Bias,

                EcgParameterContract.CONV4_WEIGHT to state.conv4,
                EcgParameterContract.GN4_WEIGHT to state.gn4Weight,
                EcgParameterContract.GN4_BIAS to state.gn4Bias,

                EcgParameterContract.WEIGHT_PARAMETER_NAME to
                        state.classifierWeight,

                EcgParameterContract.BIAS_PARAMETER_NAME to
                        state.classifierBias
            )

        return FlowerParameters(
            tensors =
                EcgParameterContract
                    .layout
                    .map { spec ->

                        FlowerTensor(
                            name =
                                spec.name,

                            shape =
                                spec.shape
                                    .copyOf(),

                            values =
                                valuesByName[
                                    spec.name
                                ]
                                    ?.copyOf()
                                    ?: error(
                                        "Missing trained parameter: ${spec.name}"
                                    )
                        )
                    }
        )
    }

    private fun zeroGradients(
        state: ModelState
    ): Gradients {

        return Gradients(
            conv1 =
                FloatArray(
                    state.conv1.size
                ),

            gn1Weight =
                FloatArray(
                    state.gn1Weight.size
                ),

            gn1Bias =
                FloatArray(
                    state.gn1Bias.size
                ),

            conv2 =
                FloatArray(
                    state.conv2.size
                ),

            gn2Weight =
                FloatArray(
                    state.gn2Weight.size
                ),

            gn2Bias =
                FloatArray(
                    state.gn2Bias.size
                ),

            conv3 =
                FloatArray(
                    state.conv3.size
                ),

            gn3Weight =
                FloatArray(
                    state.gn3Weight.size
                ),

            gn3Bias =
                FloatArray(
                    state.gn3Bias.size
                ),

            conv4 =
                FloatArray(
                    state.conv4.size
                ),

            gn4Weight =
                FloatArray(
                    state.gn4Weight.size
                ),

            gn4Bias =
                FloatArray(
                    state.gn4Bias.size
                ),

            classifierWeight =
                FloatArray(
                    state.classifierWeight.size
                ),

            classifierBias =
                FloatArray(
                    state.classifierBias.size
                )
        )
    }

    private fun accumulateSampleGradients(
        signal: FloatArray,
        label: Int,
        state: ModelState,
        gradients: Gradients,
        random: Random
    ) {

        val forward =
            forward(
                signal = signal,
                state = state,
                training = true,
                random = random
            )

        val probabilities =
            softmax(
                forward.logits
            )

        val dLogits =
            probabilities
                .copyOf()

        dLogits[label] -=
            1f

        val dropped =
            FloatArray(
                EcgParameterContract.EMBEDDING_SIZE
            ) { index ->

                forward.cache
                    .pooled[index] *
                        forward.cache
                            .dropoutMask[index]
            }

        val dDropped =
            FloatArray(
                EcgParameterContract.EMBEDDING_SIZE
            )

        for (
        classIndex in
        0 until
                EcgParameterContract.NUM_CLASSES
        ) {

            val grad =
                dLogits[
                    classIndex
                ]

            gradients
                .classifierBias[
                classIndex
            ] +=
                grad

            for (
            featureIndex in
            0 until
                    EcgParameterContract.EMBEDDING_SIZE
            ) {

                val weightIndex =
                    classIndex *
                            EcgParameterContract.EMBEDDING_SIZE +
                            featureIndex

                gradients
                    .classifierWeight[
                    weightIndex
                ] +=
                    grad *
                            dropped[
                                featureIndex
                            ]

                dDropped[
                    featureIndex
                ] +=
                    state
                        .classifierWeight[
                        weightIndex
                    ] *
                            grad
            }
        }

        val dPooled =
            FloatArray(
                EcgParameterContract.EMBEDDING_SIZE
            ) { index ->

                dDropped[index] *
                        forward.cache
                            .dropoutMask[index]
            }

        val block4Length =
            forward.cache
                .block4
                .geluInput[0]
                .size

        var gradient =
            Array(
                128
            ) { channel ->

                FloatArray(
                    block4Length
                ) {
                    dPooled[channel] /
                            block4Length
                                .toFloat()
                }
            }

        gradient =
            blockBackward(
                gradOutput = gradient,
                cache = forward.cache.block4,
                weight = state.conv4,
                weightGrad = gradients.conv4,
                outChannels = 128,
                inChannels = 128,
                kernelSize = 3,
                padding = 1,
                gamma = state.gn4Weight,
                gammaGrad = gradients.gn4Weight,
                betaGrad = gradients.gn4Bias
            )

        gradient =
            blockBackward(
                gradOutput = gradient,
                cache = forward.cache.block3,
                weight = state.conv3,
                weightGrad = gradients.conv3,
                outChannels = 128,
                inChannels = 64,
                kernelSize = 3,
                padding = 1,
                gamma = state.gn3Weight,
                gammaGrad = gradients.gn3Weight,
                betaGrad = gradients.gn3Bias
            )

        gradient =
            blockBackward(
                gradOutput = gradient,
                cache = forward.cache.block2,
                weight = state.conv2,
                weightGrad = gradients.conv2,
                outChannels = 64,
                inChannels = 32,
                kernelSize = 5,
                padding = 2,
                gamma = state.gn2Weight,
                gammaGrad = gradients.gn2Weight,
                betaGrad = gradients.gn2Bias
            )

        blockBackward(
            gradOutput = gradient,
            cache = forward.cache.block1,
            weight = state.conv1,
            weightGrad = gradients.conv1,
            outChannels = 32,
            inChannels = 1,
            kernelSize = 7,
            padding = 3,
            gamma = state.gn1Weight,
            gammaGrad = gradients.gn1Weight,
            betaGrad = gradients.gn1Bias
        )
    }

    private fun applyGradients(
        state: ModelState,
        gradients: Gradients,
        learningRate: Float,
        divisor: Int
    ) {

        require(
            divisor >
                    0
        )

        fun update(
            parameter: FloatArray,
            gradient: FloatArray,
            name: String
        ) {

            require(
                parameter.size ==
                        gradient.size
            )

            val scale =
                learningRate /
                        divisor
                            .toFloat()

            for (
            index in
            parameter.indices
            ) {

                val grad =
                    gradient[
                        index
                    ]

                require(
                    grad.isFinite()
                ) {
                    "Non-finite gradient for $name at index $index"
                }

                val next =
                    parameter[
                        index
                    ] -
                            scale *
                            grad

                require(
                    next.isFinite()
                ) {
                    "Non-finite updated parameter for $name at index $index"
                }

                parameter[index] =
                    next
            }
        }

        update(
            state.conv1,
            gradients.conv1,
            EcgParameterContract.CONV1_WEIGHT
        )

        update(
            state.gn1Weight,
            gradients.gn1Weight,
            EcgParameterContract.GN1_WEIGHT
        )

        update(
            state.gn1Bias,
            gradients.gn1Bias,
            EcgParameterContract.GN1_BIAS
        )

        update(
            state.conv2,
            gradients.conv2,
            EcgParameterContract.CONV2_WEIGHT
        )

        update(
            state.gn2Weight,
            gradients.gn2Weight,
            EcgParameterContract.GN2_WEIGHT
        )

        update(
            state.gn2Bias,
            gradients.gn2Bias,
            EcgParameterContract.GN2_BIAS
        )

        update(
            state.conv3,
            gradients.conv3,
            EcgParameterContract.CONV3_WEIGHT
        )

        update(
            state.gn3Weight,
            gradients.gn3Weight,
            EcgParameterContract.GN3_WEIGHT
        )

        update(
            state.gn3Bias,
            gradients.gn3Bias,
            EcgParameterContract.GN3_BIAS
        )

        update(
            state.conv4,
            gradients.conv4,
            EcgParameterContract.CONV4_WEIGHT
        )

        update(
            state.gn4Weight,
            gradients.gn4Weight,
            EcgParameterContract.GN4_WEIGHT
        )

        update(
            state.gn4Bias,
            gradients.gn4Bias,
            EcgParameterContract.GN4_BIAS
        )

        update(
            state.classifierWeight,
            gradients.classifierWeight,
            EcgParameterContract.WEIGHT_PARAMETER_NAME
        )

        update(
            state.classifierBias,
            gradients.classifierBias,
            EcgParameterContract.BIAS_PARAMETER_NAME
        )
    }

    private fun evaluate(
        payload: EcgTrainingPayload,
        parameters: ModelState
    ): Metrics {

        var lossSum =
            0.0

        var correct =
            0

        payload.rows
            .forEachIndexed {
                    index,
                    row ->

                val label =
                    row.label
                        .toInt()

                val logits =
                    forward(
                        signal = row.features.toFloatArray(),
                        state = parameters,
                        training = false,
                        random = Random(
                            SHUFFLE_SEED +
                                    index
                        )
                    )
                        .logits

                lossSum +=
                    crossEntropy(
                        logits = logits,
                        label = label
                    )

                if (
                    argmax(
                        logits
                    ) ==
                    label
                ) {
                    correct +=
                        1
                }
            }

        return Metrics(
            loss =
                (
                        lossSum /
                                payload.sampleCount
                                    .toDouble()
                        )
                    .toFloat(),

            accuracy =
                correct
                    .toFloat() /
                        payload.sampleCount
                            .toFloat()
        )
    }

    private fun forward(
        signal: FloatArray,
        state: ModelState,
        training: Boolean,
        random: Random
    ): ForwardResult {

        val input =
            arrayOf(
                signal.copyOf()
            )

        val block1 =
            blockForward(
                input = input,
                weight = state.conv1,
                outChannels = 32,
                inChannels = 1,
                kernelSize = 7,
                padding = 3,
                gamma = state.gn1Weight,
                beta = state.gn1Bias,
                groups = GN1_GROUPS,
                withPool = true
            )

        val block2 =
            blockForward(
                input = block1.output,
                weight = state.conv2,
                outChannels = 64,
                inChannels = 32,
                kernelSize = 5,
                padding = 2,
                gamma = state.gn2Weight,
                beta = state.gn2Bias,
                groups = GN2_GROUPS,
                withPool = true
            )

        val block3 =
            blockForward(
                input = block2.output,
                weight = state.conv3,
                outChannels = 128,
                inChannels = 64,
                kernelSize = 3,
                padding = 1,
                gamma = state.gn3Weight,
                beta = state.gn3Bias,
                groups = GN3_GROUPS,
                withPool = true
            )

        val block4 =
            blockForward(
                input = block3.output,
                weight = state.conv4,
                outChannels = 128,
                inChannels = 128,
                kernelSize = 3,
                padding = 1,
                gamma = state.gn4Weight,
                beta = state.gn4Bias,
                groups = GN4_GROUPS,
                withPool = false
            )

        val pooled =
            adaptiveAveragePool1(
                block4.output
            )

        val dropoutMask =
            FloatArray(
                pooled.size
            ) {
                if (!training) {
                    1f
                } else if (
                    random.nextFloat() <
                    DROPOUT_P
                ) {
                    0f
                } else {
                    1f /
                            (
                                    1f -
                                            DROPOUT_P
                                    )
                }
            }

        val dropped =
            FloatArray(
                pooled.size
            ) { index ->

                pooled[index] *
                        dropoutMask[index]
            }

        val logits =
            linearForward(
                input = dropped,
                weight = state.classifierWeight,
                bias = state.classifierBias,
                outFeatures = EcgParameterContract.NUM_CLASSES,
                inFeatures = EcgParameterContract.EMBEDDING_SIZE
            )

        return ForwardResult(
            logits = logits,
            cache =
                ForwardCache(
                    block1 = block1.cache,
                    block2 = block2.cache,
                    block3 = block3.cache,
                    block4 = block4.cache,
                    pooled = pooled,
                    dropoutMask = dropoutMask
                )
        )
    }

    private fun blockForward(
        input: Array<FloatArray>,
        weight: FloatArray,
        outChannels: Int,
        inChannels: Int,
        kernelSize: Int,
        padding: Int,
        gamma: FloatArray,
        beta: FloatArray,
        groups: Int,
        withPool: Boolean
    ): BlockResult {

        val conv =
            conv1dForward(
                input = input,
                weight = weight,
                outChannels = outChannels,
                inChannels = inChannels,
                kernelSize = kernelSize,
                padding = padding
            )

        val groupNorm =
            groupNormForward(
                input = conv,
                gamma = gamma,
                beta = beta,
                groups = groups
            )

        val geluInput =
            groupNorm.first

        val geluOutput =
            Array(
                geluInput.size
            ) { channel ->

                FloatArray(
                    geluInput[channel].size
                ) { position ->

                    gelu(
                        geluInput[
                            channel
                        ][
                            position
                        ]
                    )
                }
            }

        val poolResult =
            if (
                withPool
            ) {
                maxPool2Forward(
                    geluOutput
                )
            } else {
                null
            }

        return BlockResult(
            output =
                poolResult
                    ?.first
                    ?: geluOutput,

            cache =
                BlockCache(
                    input = input,
                    groupNorm = groupNorm.second,
                    geluInput = geluInput,
                    poolArgmax =
                        poolResult
                            ?.second
                )
        )
    }

    private fun blockBackward(
        gradOutput: Array<FloatArray>,
        cache: BlockCache,
        weight: FloatArray,
        weightGrad: FloatArray,
        outChannels: Int,
        inChannels: Int,
        kernelSize: Int,
        padding: Int,
        gamma: FloatArray,
        gammaGrad: FloatArray,
        betaGrad: FloatArray
    ): Array<FloatArray> {

        var gradient =
            if (
                cache.poolArgmax !=
                null
            ) {

                maxPool2Backward(
                    gradOutput = gradOutput,
                    argmax = cache.poolArgmax,
                    inputLength =
                        cache
                            .geluInput[0]
                            .size
                )

            } else {
                gradOutput
            }

        gradient =
            geluBackward(
                gradOutput = gradient,
                input = cache.geluInput
            )

        gradient =
            groupNormBackward(
                gradOutput = gradient,
                cache = cache.groupNorm,
                gamma = gamma,
                gammaGrad = gammaGrad,
                betaGrad = betaGrad
            )

        return conv1dBackward(
            gradOutput = gradient,
            input = cache.input,
            weight = weight,
            weightGrad = weightGrad,
            outChannels = outChannels,
            inChannels = inChannels,
            kernelSize = kernelSize,
            padding = padding
        )
    }

    private fun conv1dForward(
        input: Array<FloatArray>,
        weight: FloatArray,
        outChannels: Int,
        inChannels: Int,
        kernelSize: Int,
        padding: Int
    ): Array<FloatArray> {

        require(
            input.size ==
                    inChannels
        )

        val inputLength =
            input[0]
                .size

        val outputLength =
            inputLength

        val output =
            Array(
                outChannels
            ) {
                FloatArray(
                    outputLength
                )
            }

        for (
        outChannel in
        0 until outChannels
        ) {

            for (
            position in
            0 until outputLength
            ) {

                var sum =
                    0f

                for (
                inChannel in
                0 until inChannels
                ) {

                    for (
                    kernelIndex in
                    0 until kernelSize
                    ) {

                        val inputIndex =
                            position +
                                    kernelIndex -
                                    padding

                        if (
                            inputIndex !in
                            0 until inputLength
                        ) {
                            continue
                        }

                        val weightIndex =
                            (
                                    (
                                            outChannel *
                                                    inChannels +
                                                    inChannel
                                            ) *
                                            kernelSize +
                                            kernelIndex
                                    )

                        sum +=
                            input[
                                inChannel
                            ][
                                inputIndex
                            ] *
                                    weight[
                                        weightIndex
                                    ]
                    }
                }

                output[
                    outChannel
                ][
                    position
                ] =
                    sum
            }
        }

        return output
    }

    private fun conv1dBackward(
        gradOutput: Array<FloatArray>,
        input: Array<FloatArray>,
        weight: FloatArray,
        weightGrad: FloatArray,
        outChannels: Int,
        inChannels: Int,
        kernelSize: Int,
        padding: Int
    ): Array<FloatArray> {

        val inputLength =
            input[0]
                .size

        val outputLength =
            gradOutput[0]
                .size

        val gradInput =
            Array(
                inChannels
            ) {
                FloatArray(
                    inputLength
                )
            }

        for (
        outChannel in
        0 until outChannels
        ) {

            for (
            position in
            0 until outputLength
            ) {

                val grad =
                    gradOutput[
                        outChannel
                    ][
                        position
                    ]

                for (
                inChannel in
                0 until inChannels
                ) {

                    for (
                    kernelIndex in
                    0 until kernelSize
                    ) {

                        val inputIndex =
                            position +
                                    kernelIndex -
                                    padding

                        if (
                            inputIndex !in
                            0 until inputLength
                        ) {
                            continue
                        }

                        val weightIndex =
                            (
                                    (
                                            outChannel *
                                                    inChannels +
                                                    inChannel
                                            ) *
                                            kernelSize +
                                            kernelIndex
                                    )

                        weightGrad[
                            weightIndex
                        ] +=
                            grad *
                                    input[
                                        inChannel
                                    ][
                                        inputIndex
                                    ]

                        gradInput[
                            inChannel
                        ][
                            inputIndex
                        ] +=
                            grad *
                                    weight[
                                        weightIndex
                                    ]
                    }
                }
            }
        }

        return gradInput
    }

    private fun groupNormForward(
        input: Array<FloatArray>,
        gamma: FloatArray,
        beta: FloatArray,
        groups: Int
    ): Pair<
            Array<FloatArray>,
            GroupNormCache
            > {

        val channels =
            input.size

        val length =
            input[0]
                .size

        require(
            channels %
                    groups ==
                    0
        )

        require(
            gamma.size ==
                    channels &&
                    beta.size ==
                    channels
        )

        val channelsPerGroup =
            channels /
                    groups

        val xHat =
            Array(
                channels
            ) {
                FloatArray(
                    length
                )
            }

        val output =
            Array(
                channels
            ) {
                FloatArray(
                    length
                )
            }

        val invStdByGroup =
            FloatArray(
                groups
            )

        for (
        group in
        0 until groups
        ) {

            val channelStart =
                group *
                        channelsPerGroup

            val channelEnd =
                channelStart +
                        channelsPerGroup

            val elementCount =
                channelsPerGroup *
                        length

            var mean =
                0.0

            for (
            channel in
            channelStart until channelEnd
            ) {

                for (
                position in
                0 until length
                ) {

                    mean +=
                        input[
                            channel
                        ][
                            position
                        ]
                            .toDouble()
                }
            }

            mean /=
                elementCount
                    .toDouble()

            var variance =
                0.0

            for (
            channel in
            channelStart until channelEnd
            ) {

                for (
                position in
                0 until length
                ) {

                    val centered =
                        input[
                            channel
                        ][
                            position
                        ]
                            .toDouble() -
                                mean

                    variance +=
                        centered *
                                centered
                }
            }

            variance /=
                elementCount
                    .toDouble()

            val invStd =
                (
                        1.0 /
                                sqrt(
                                    variance +
                                            GROUP_NORM_EPS
                                                .toDouble()
                                )
                        )
                    .toFloat()

            invStdByGroup[
                group
            ] =
                invStd

            for (
            channel in
            channelStart until channelEnd
            ) {

                for (
                position in
                0 until length
                ) {

                    val normalized =
                        (
                                (
                                        input[
                                            channel
                                        ][
                                            position
                                        ] -
                                                mean
                                                    .toFloat()
                                        ) *
                                        invStd
                                )

                    xHat[
                        channel
                    ][
                        position
                    ] =
                        normalized

                    output[
                        channel
                    ][
                        position
                    ] =
                        normalized *
                                gamma[
                                    channel
                                ] +
                                beta[
                                    channel
                                ]
                }
            }
        }

        return Pair(
            output,
            GroupNormCache(
                xHat = xHat,
                invStdByGroup = invStdByGroup,
                groups = groups
            )
        )
    }

    private fun groupNormBackward(
        gradOutput: Array<FloatArray>,
        cache: GroupNormCache,
        gamma: FloatArray,
        gammaGrad: FloatArray,
        betaGrad: FloatArray
    ): Array<FloatArray> {

        val channels =
            gradOutput.size

        val length =
            gradOutput[0]
                .size

        val groups =
            cache.groups

        val channelsPerGroup =
            channels /
                    groups

        val gradInput =
            Array(
                channels
            ) {
                FloatArray(
                    length
                )
            }

        for (
        channel in
        0 until channels
        ) {

            for (
            position in
            0 until length
            ) {

                val grad =
                    gradOutput[
                        channel
                    ][
                        position
                    ]

                gammaGrad[
                    channel
                ] +=
                    grad *
                            cache
                                .xHat[
                                channel
                            ][
                                position
                            ]

                betaGrad[
                    channel
                ] +=
                    grad
            }
        }

        for (
        group in
        0 until groups
        ) {

            val channelStart =
                group *
                        channelsPerGroup

            val channelEnd =
                channelStart +
                        channelsPerGroup

            val n =
                (
                        channelsPerGroup *
                                length
                        )
                    .toFloat()

            var sumDxHat =
                0f

            var sumDxHatXHat =
                0f

            for (
            channel in
            channelStart until channelEnd
            ) {

                for (
                position in
                0 until length
                ) {

                    val dxHat =
                        gradOutput[
                            channel
                        ][
                            position
                        ] *
                                gamma[
                                    channel
                                ]

                    sumDxHat +=
                        dxHat

                    sumDxHatXHat +=
                        dxHat *
                                cache
                                    .xHat[
                                    channel
                                ][
                                    position
                                ]
                }
            }

            val invStd =
                cache
                    .invStdByGroup[
                    group
                ]

            for (
            channel in
            channelStart until channelEnd
            ) {

                for (
                position in
                0 until length
                ) {

                    val dxHat =
                        gradOutput[
                            channel
                        ][
                            position
                        ] *
                                gamma[
                                    channel
                                ]

                    val xHat =
                        cache
                            .xHat[
                            channel
                        ][
                            position
                        ]

                    gradInput[
                        channel
                    ][
                        position
                    ] =
                        (
                                invStd /
                                        n
                                ) *
                                (
                                        n *
                                                dxHat -
                                                sumDxHat -
                                                xHat *
                                                sumDxHatXHat
                                        )
                }
            }
        }

        return gradInput
    }

    private fun maxPool2Forward(
        input: Array<FloatArray>
    ): Pair<
            Array<FloatArray>,
            Array<IntArray>
            > {

        val channels =
            input.size

        val inputLength =
            input[0]
                .size

        val outputLength =
            inputLength /
                    2

        val output =
            Array(
                channels
            ) {
                FloatArray(
                    outputLength
                )
            }

        val argmax =
            Array(
                channels
            ) {
                IntArray(
                    outputLength
                )
            }

        for (
        channel in
        0 until channels
        ) {

            for (
            outputIndex in
            0 until outputLength
            ) {

                val left =
                    outputIndex *
                            2

                val right =
                    left +
                            1

                if (
                    input[
                        channel
                    ][
                        left
                    ] >=
                    input[
                        channel
                    ][
                        right
                    ]
                ) {

                    output[
                        channel
                    ][
                        outputIndex
                    ] =
                        input[
                            channel
                        ][
                            left
                        ]

                    argmax[
                        channel
                    ][
                        outputIndex
                    ] =
                        left

                } else {

                    output[
                        channel
                    ][
                        outputIndex
                    ] =
                        input[
                            channel
                        ][
                            right
                        ]

                    argmax[
                        channel
                    ][
                        outputIndex
                    ] =
                        right
                }
            }
        }

        return Pair(
            output,
            argmax
        )
    }

    private fun maxPool2Backward(
        gradOutput: Array<FloatArray>,
        argmax: Array<IntArray>,
        inputLength: Int
    ): Array<FloatArray> {

        val gradInput =
            Array(
                gradOutput.size
            ) {
                FloatArray(
                    inputLength
                )
            }

        for (
        channel in
        gradOutput.indices
        ) {

            for (
            outputIndex in
            gradOutput[channel]
                .indices
            ) {

                gradInput[
                    channel
                ][
                    argmax[
                        channel
                    ][
                        outputIndex
                    ]
                ] +=
                    gradOutput[
                        channel
                    ][
                        outputIndex
                    ]
            }
        }

        return gradInput
    }

    private fun adaptiveAveragePool1(
        input: Array<FloatArray>
    ): FloatArray {

        return FloatArray(
            input.size
        ) { channel ->

            var sum =
                0f

            for (
            value in
            input[
                channel
            ]
            ) {
                sum +=
                    value
            }

            sum /
                    input[
                        channel
                    ]
                        .size
                        .toFloat()
        }
    }

    private fun linearForward(
        input: FloatArray,
        weight: FloatArray,
        bias: FloatArray,
        outFeatures: Int,
        inFeatures: Int
    ): FloatArray {

        return FloatArray(
            outFeatures
        ) { outputIndex ->

            var sum =
                bias[
                    outputIndex
                ]

            val base =
                outputIndex *
                        inFeatures

            for (
            inputIndex in
            0 until inFeatures
            ) {

                sum +=
                    weight[
                        base +
                                inputIndex
                    ] *
                            input[
                                inputIndex
                            ]
            }

            sum
        }
    }

    private fun geluBackward(
        gradOutput: Array<FloatArray>,
        input: Array<FloatArray>
    ): Array<FloatArray> {

        return Array(
            input.size
        ) { channel ->

            FloatArray(
                input[channel]
                    .size
            ) { position ->

                gradOutput[
                    channel
                ][
                    position
                ] *
                        geluDerivative(
                            input[
                                channel
                            ][
                                position
                            ]
                        )
            }
        }
    }

    /**
     * PyTorch nn.GELU default uses the exact erf formulation.
     * The erf helper below uses a compact numerical approximation so this
     * compatibility implementation does not depend on a newer Java Math.erf.
     */
    private fun gelu(
        value: Float
    ): Float {

        val x =
            value
                .toDouble()

        return (
                0.5 *
                        x *
                        (
                                1.0 +
                                        erfApprox(
                                            x /
                                                    sqrt(
                                                        2.0
                                                    )
                                        )
                                )
                )
            .toFloat()
    }

    private fun geluDerivative(
        value: Float
    ): Float {

        val x =
            value
                .toDouble()

        val cdf =
            0.5 *
                    (
                            1.0 +
                                    erfApprox(
                                        x /
                                                sqrt(
                                                    2.0
                                                )
                                    )
                            )

        val pdf =
            exp(
                -0.5 *
                        x *
                        x
            ) /
                    sqrt(
                        2.0 *
                                PI
                    )

        return (
                cdf +
                        x *
                        pdf
                )
            .toFloat()
    }

    private fun erfApprox(
        value: Double
    ): Double {

        val sign =
            if (
                value <
                0.0
            ) {
                -1.0
            } else {
                1.0
            }

        val x =
            abs(
                value
            )

        val t =
            1.0 /
                    (
                            1.0 +
                                    0.3275911 *
                                    x
                            )

        val a1 =
            0.254829592

        val a2 =
            -0.284496736

        val a3 =
            1.421413741

        val a4 =
            -1.453152027

        val a5 =
            1.061405429

        val polynomial =
            (
                    (
                            (
                                    (
                                            a5 *
                                                    t +
                                                    a4
                                            ) *
                                            t +
                                            a3
                                    ) *
                                    t +
                                    a2
                            ) *
                            t +
                            a1
                    ) *
                    t

        val y =
            1.0 -
                    polynomial *
                    exp(
                        -x *
                                x
                    )

        return sign *
                y
    }

    private fun softmax(
        logits: FloatArray
    ): FloatArray {

        var maxValue =
            logits[0]

        for (
        index in
        1 until logits.size
        ) {

            if (
                logits[index] >
                maxValue
            ) {
                maxValue =
                    logits[index]
            }
        }

        val probabilities =
            FloatArray(
                logits.size
            )

        var sum =
            0.0

        for (
        index in
        logits.indices
        ) {

            val value =
                exp(
                    (
                            logits[index] -
                                    maxValue
                            )
                        .toDouble()
                )

            probabilities[
                index
            ] =
                value
                    .toFloat()

            sum +=
                value
        }

        require(
            sum.isFinite() &&
                    sum >
                    0.0
        ) {
            "Softmax normalization failed"
        }

        for (
        index in
        probabilities.indices
        ) {

            probabilities[
                index
            ] =
                (
                        probabilities[
                            index
                        ] /
                                sum
                                    .toFloat()
                        )
        }

        return probabilities
    }

    private fun crossEntropy(
        logits: FloatArray,
        label: Int
    ): Double {

        var maxLogit =
            logits[0]
                .toDouble()

        for (
        index in
        1 until logits.size
        ) {

            maxLogit =
                maxOf(
                    maxLogit,
                    logits[index]
                        .toDouble()
                )
        }

        var expSum =
            0.0

        for (
        value in
        logits
        ) {

            expSum +=
                exp(
                    value
                        .toDouble() -
                            maxLogit
                )
        }

        val loss =
            maxLogit +
                    ln(
                        expSum
                    ) -
                    logits[
                        label
                    ]
                        .toDouble()

        require(
            loss.isFinite()
        ) {
            "Non-finite ECG loss"
        }

        return loss
    }

    private fun argmax(
        values: FloatArray
    ): Int {

        var bestIndex =
            0

        var bestValue =
            values[0]

        for (
        index in
        1 until values.size
        ) {

            if (
                values[index] >
                bestValue
            ) {
                bestIndex =
                    index

                bestValue =
                    values[index]
            }
        }

        return bestIndex
    }

    private fun writeTrainingSummary(
        payload: EcgTrainingPayload,
        epochs: Int,
        batchSize: Int,
        learningRate: Float,
        initialMetrics: Metrics,
        finalMetrics: Metrics,
        updatedParameters: FlowerParameters
    ): File {

        val directory =
            File(
                appContext.filesDir,
                "fltraining"
            )
                .apply {
                    mkdirs()
                }

        val file =
            File(
                directory,
                "ecg_full_model_update_${System.currentTimeMillis()}.json"
            )

        val tensors =
            JSONArray()

        updatedParameters
            .tensors
            .forEach { tensor ->

                tensors.put(
                    JSONObject()
                        .put(
                            "name",
                            tensor.name
                        )
                        .put(
                            "shape",
                            JSONArray(
                                tensor.shape
                                    .toList()
                            )
                        )
                        .put(
                            "elements",
                            tensor.values.size
                        )
                )
            }

        val root =
            JSONObject()
                .put(
                    "formatVersion",
                    "1.0"
                )
                .put(
                    "modelType",
                    "ECG1DCNN"
                )
                .put(
                    "updateType",
                    "full_model_14_tensor"
                )
                .put(
                    "generatedAt",
                    Instant.now()
                        .toString()
                )
                .put(
                    "sampleCount",
                    payload.sampleCount
                )
                .put(
                    "epochs",
                    epochs
                )
                .put(
                    "batchSize",
                    batchSize
                )
                .put(
                    "learningRate",
                    learningRate
                        .toDouble()
                )
                .put(
                    "optimizer",
                    "mini_batch_sgd_android_compat_v1"
                )
                .put(
                    "initialLoss",
                    initialMetrics.loss
                        .toDouble()
                )
                .put(
                    "finalLoss",
                    finalMetrics.loss
                        .toDouble()
                )
                .put(
                    "initialAccuracy",
                    initialMetrics.accuracy
                        .toDouble()
                )
                .put(
                    "finalAccuracy",
                    finalMetrics.accuracy
                        .toDouble()
                )
                .put(
                    "tensorCount",
                    updatedParameters.tensors.size
                )
                .put(
                    "tensors",
                    tensors
                )

        file.writeText(
            root.toString(
                2
            ),
            Charsets.UTF_8
        )

        return file
    }

    private fun shuffle(
        order: IntArray,
        random: Random
    ) {

        for (
        index in
        order.lastIndex downTo 1
        ) {

            val other =
                random.nextInt(
                    index +
                            1
                )

            val tmp =
                order[index]

            order[index] =
                order[other]

            order[other] =
                tmp
        }
    }

    private fun format(
        value: Float
    ): String =
        "%.6f".format(
            value
        )
}
