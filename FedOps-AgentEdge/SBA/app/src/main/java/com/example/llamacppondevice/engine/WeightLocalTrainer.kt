package com.example.llamacppondevice.engine

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tanh
import kotlin.random.Random

data class WeightLocalTrainingResult(
    val success: Boolean,
    val message: String,
    val sampleCount: Int,
    val sequenceCount: Int,
    val featureCount: Int,
    val epochs: Int,
    val finalLoss: Double,
    val modelFilePath: String?,
    val weights: DoubleArray,
    val bias: Double,
    val xMean: DoubleArray,
    val xStd: DoubleArray,
    val yMean: Double,
    val yStd: Double,
    val finalTrainLoss: Double? = null,
    val finalTestLoss: Double? = null,
    val trainSequenceCount: Int = 0,
    val testSequenceCount: Int = 0
)

data class LstmEvalResult(
    val loss: Double,
    val numExamples: Int,
    val mae: Double,
    val mse: Double,
    val rmse: Double
)

class WeightLocalTrainer(
    private val context: Context,
    private val sequenceLength: Int = 5
) {
    companion object {
        private const val TAG = "WeightLocalTrainer"

        private const val INPUT_SIZE = 3
        private const val HIDDEN_SIZE = 32
        private const val FC1_OUT = 32
        private const val FC2_OUT = 16
        private const val OUTPUT_SIZE = 1
        private const val GATE_SIZE = HIDDEN_SIZE * 4

        private const val DEFAULT_LSTM_EPOCHS = 3
        private const val DEFAULT_LSTM_LR = 0.001f
        private const val DEFAULT_DROPOUT = 0.1f

        private const val ADAM_BETA1 = 0.9f
        private const val ADAM_BETA2 = 0.999f
        private const val ADAM_EPS = 1e-8f
    }

    private val runner = WeightTrainingRunner(sequenceLength = sequenceLength)

    // 기존 선형 회귀용 상태 유지
    private var lastWeights: DoubleArray? = null
    private var lastBias: Double? = null

    // LSTM 파라미터 상태
    private var lastLstmParameters: WeightLstmParameters? = null
    private var lastLstmScaler: LstmScaler? = null

    init {
        lastLstmScaler = loadRegistryLstmScaler()
        loadPersistedLstmParameters()?.let {
            lastLstmParameters = it
            Log.i(TAG, "INITIAL_GLOBAL_PARAMS_SOURCE=file tensorCount=${it.tensors.size}")
        } ?: Log.i(TAG, "INITIAL_GLOBAL_PARAMS_SOURCE=none")
    }

    fun getWeights(): DoubleArray = lastWeights ?: DoubleArray(0)

    fun getBias(): Double = lastBias ?: 0.0

    fun getLstmParameters(): WeightLstmParameters? {
        lastLstmParameters?.let { params ->
            params.tensors.forEachIndexed { index, tensor ->
                Log.i(
                    TAG,
                    "TRAINER_GLOBAL_PARAMS_IN_MEMORY[$index] name=${tensor.name} shape=${tensor.shape.contentToString()} valueCount=${tensor.values.size}"
                )
            }
        } ?: Log.i(TAG, "TRAINER_GLOBAL_PARAMS_IN_MEMORY none")
        return lastLstmParameters
    }

    fun getOrInitializeLstmParameters(): WeightLstmParameters {
        val current = lastLstmParameters
        if (current != null && current.tensors.any { tensor ->
                tensor.values.any { value -> value != 0f }
            }
        ) {
            return current
        }

        val initialized = FlatParams.randomInit(Random(42)).toWeightLstmParameters()
        lastLstmParameters = initialized
        saveLstmParameterSnapshot(initialized, lastLstmScaler)
        Log.i(TAG, "LSTM parameters initialized with deterministic random weights")
        return initialized
    }

    fun hasPersistedLstmParameters(): Boolean = lastLstmParameters != null

    fun canPredictWithLstm(): Boolean = lastLstmParameters != null && lastLstmScaler != null

    fun predictNextWeightFromRawData(
        dates: FloatArray,
        weights: FloatArray,
        bmis: FloatArray
    ): Float {
        val params = lastLstmParameters
            ?: throw IllegalStateException("LSTM parameters are not available")
        val scaler = lastLstmScaler
            ?: throw IllegalStateException("LSTM scaler is not available")
        if (dates.size != sequenceLength || weights.size != sequenceLength || bmis.size != sequenceLength) {
            throw IllegalArgumentException(
                "Array size mismatch: need $sequenceLength, got dates=${dates.size}, weights=${weights.size}, bmis=${bmis.size}"
            )
        }

        val normalizedSequence = Array(sequenceLength) { idx ->
            floatArrayOf(
                normalizeFeature(dates[idx], scaler.xMean[0], scaler.xStd[0]),
                normalizeFeature(weights[idx], scaler.xMean[1], scaler.xStd[1]),
                normalizeFeature(bmis[idx], scaler.xMean[2], scaler.xStd[2])
            )
        }
        val result = forwardOnlySample(
            params = FlatParams.fromWeightParameters(params),
            sequence = normalizedSequence,
            training = false,
            dropout = 0.0f,
            random = Random(0)
        )
        return result.prediction * scaler.yStd + scaler.yMean
    }

    fun setLstmParameters(params: WeightLstmParameters) {
        lastLstmParameters = WeightLstmParameterLayout.fromTensorList(params.tensors)
        lastLstmParameters?.tensors?.forEachIndexed { index, tensor ->
            Log.i(
                TAG,
                "TRAINER_GLOBAL_PARAMS_APPLIED[$index] name=${tensor.name} shape=${tensor.shape.contentToString()} valueCount=${tensor.values.size}"
            )
        }
        saveLstmParameterSnapshot(lastLstmParameters!!, lastLstmScaler)
    }

    fun loadLstmParametersFromFile(file: File): Boolean {
        if (!file.exists()) {
            Log.w(TAG, "GLOBAL_PARAMS_LOAD_FILE_MISSING path=${file.absolutePath}")
            return false
        }

        return runCatching {
            val root = JSONObject(file.readText())
            val tensorsJson = root.getJSONArray("tensors")
            val tensors = mutableListOf<TensorSpec>()

            for (i in 0 until tensorsJson.length()) {
                val tensorObj = tensorsJson.getJSONObject(i)
                val name = tensorObj.getString("name")
                val shapeJson = tensorObj.getJSONArray("shape")
                val valuesJson = tensorObj.getJSONArray("values")

                val shape = IntArray(shapeJson.length()) { idx -> shapeJson.getInt(idx) }
                val values = FloatArray(valuesJson.length()) { idx -> valuesJson.getDouble(idx).toFloat() }

                tensors += TensorSpec(
                    name = name,
                    shape = shape,
                    values = values
                )
            }

            lastLstmScaler = loadRegistryLstmScaler()
            lastLstmParameters = WeightLstmParameterLayout.fromTensorList(tensors)
            saveLstmParameterSnapshot(lastLstmParameters!!, lastLstmScaler)
            Log.i(
                TAG,
                "GLOBAL_PARAMS_LOADED_FROM_SELECTED_FILE path=${file.absolutePath} tensorCount=${lastLstmParameters?.tensors?.size ?: 0} scaler=${lastLstmScaler != null}"
            )
            lastLstmScaler != null
        }.getOrElse { t ->
            Log.e(TAG, "GLOBAL_PARAMS_SELECTED_FILE_LOAD_FAILED path=${file.absolutePath}", t)
            false
        }
    }

    // ---------------------------
    // 기존 선형 회귀 로컬 학습 유지
    // ---------------------------
    fun train(
        payloadJson: String,
        initialWeights: DoubleArray? = null,
        initialBias: Double? = null,
        onStatus: (String) -> Unit
    ): WeightLocalTrainingResult {
        val rows = runner.parseRows(payloadJson)
        if (rows.isEmpty()) {
            return WeightLocalTrainingResult(
                success = false,
                message = "No rows found in payload",
                sampleCount = 0,
                sequenceCount = 0,
                featureCount = sequenceLength * 3,
                epochs = 0,
                finalLoss = Double.NaN,
                modelFilePath = null,
                weights = DoubleArray(sequenceLength * 3),
                bias = 0.0,
                xMean = DoubleArray(sequenceLength * 3),
                xStd = DoubleArray(sequenceLength * 3) { 1.0 },
                yMean = 0.0,
                yStd = 1.0
            )
        }

        val sequences = runner.buildSequences(rows, sequenceLength)
        if (sequences.isEmpty()) {
            return WeightLocalTrainingResult(
                success = false,
                message = "Not enough samples for sequence_length=$sequenceLength",
                sampleCount = rows.size,
                sequenceCount = 0,
                featureCount = sequenceLength * 3,
                epochs = 0,
                finalLoss = Double.NaN,
                modelFilePath = null,
                weights = DoubleArray(sequenceLength * 3),
                bias = 0.0,
                xMean = DoubleArray(sequenceLength * 3),
                xStd = DoubleArray(sequenceLength * 3) { 1.0 },
                yMean = 0.0,
                yStd = 1.0
            )
        }

        val xs = sequences.map { seq ->
            FloatArray(sequenceLength * 3).also { out ->
                var idx = 0
                for (i in 0 until sequenceLength) {
                    out[idx++] = seq.dates[i]
                    out[idx++] = seq.weights[i]
                    out[idx++] = seq.bmis[i]
                }
            }
        }

        val ys = sequences.map { it.targetWeight }.toFloatArray()

        val featureCount = sequenceLength * 3
        val sampleCount = xs.size

        onStatus("TRAINING_PREPARED samples=${rows.size} sequences=$sampleCount features=$featureCount")

        val xMean = DoubleArray(featureCount)
        val xStd = DoubleArray(featureCount)
        val yMean: Double
        val yStd: Double

        for (j in 0 until featureCount) {
            var sum = 0.0
            for (i in 0 until sampleCount) {
                sum += xs[i][j].toDouble()
            }
            xMean[j] = sum / sampleCount.toDouble()
        }

        for (j in 0 until featureCount) {
            var varSum = 0.0
            for (i in 0 until sampleCount) {
                val diff = xs[i][j].toDouble() - xMean[j]
                varSum += diff * diff
            }
            val std = sqrt(varSum / sampleCount.toDouble())
            xStd[j] = if (std < 1e-8) 1.0 else std
        }

        val yMeanTemp = ys.map { it.toDouble() }.average()
        var yVarSum = 0.0
        for (i in ys.indices) {
            val diff = ys[i].toDouble() - yMeanTemp
            yVarSum += diff * diff
        }
        val yStdTemp = sqrt(yVarSum / ys.size.toDouble())
        yMean = yMeanTemp
        yStd = if (yStdTemp < 1e-8) 1.0 else yStdTemp

        val xNorm = Array(sampleCount) { DoubleArray(featureCount) }
        val yNorm = DoubleArray(sampleCount)

        for (i in 0 until sampleCount) {
            for (j in 0 until featureCount) {
                xNorm[i][j] = (xs[i][j].toDouble() - xMean[j]) / xStd[j]
            }
            yNorm[i] = (ys[i].toDouble() - yMean) / yStd
        }

        val weights = DoubleArray(featureCount) { idx ->
            if (initialWeights != null && idx < initialWeights.size) initialWeights[idx] else 0.0
        }
        var bias = initialBias ?: 0.0

        if (initialWeights != null || initialBias != null) {
            onStatus("TRAINING_INITIALIZED_FROM_GLOBAL weights=${initialWeights?.size ?: 0} bias=${initialBias ?: 0.0}")
        } else {
            onStatus("TRAINING_INITIALIZED_FROM_ZERO")
        }

        val epochs = 200
        val learningRate = 0.03
        val l2 = 1e-4

        var finalLoss = Double.NaN

        for (epoch in 1..epochs) {
            val gradW = DoubleArray(featureCount) { 0.0 }
            var gradB = 0.0
            var lossSum = 0.0

            for (i in 0 until sampleCount) {
                var pred = bias
                for (j in 0 until featureCount) {
                    pred += weights[j] * xNorm[i][j]
                }

                val err = pred - yNorm[i]
                lossSum += err * err

                for (j in 0 until featureCount) {
                    gradW[j] += 2.0 * err * xNorm[i][j]
                }
                gradB += 2.0 * err
            }

            val n = sampleCount.toDouble()
            for (j in 0 until featureCount) {
                gradW[j] = (gradW[j] / n) + (l2 * weights[j])
            }
            gradB /= n

            for (j in 0 until featureCount) {
                weights[j] -= learningRate * gradW[j]
            }
            bias -= learningRate * gradB

            finalLoss = lossSum / n

            if (epoch == 1 || epoch % 20 == 0 || epoch == epochs) {
                onStatus("TRAINING_EPOCH $epoch/$epochs loss=${"%.6f".format(finalLoss)}")
            }
        }

        lastWeights = weights.copyOf()
        lastBias = bias

        val modelFile = saveLinearModel(
            sequenceLength = sequenceLength,
            featureCount = featureCount,
            xMean = xMean,
            xStd = xStd,
            yMean = yMean,
            yStd = yStd,
            weights = weights,
            bias = bias,
            finalLoss = finalLoss
        )

        return WeightLocalTrainingResult(
            success = true,
            message = "Weight local training complete",
            sampleCount = rows.size,
            sequenceCount = sampleCount,
            featureCount = featureCount,
            epochs = epochs,
            finalLoss = finalLoss,
            modelFilePath = modelFile.absolutePath,
            weights = weights.copyOf(),
            bias = bias,
            xMean = xMean.copyOf(),
            xStd = xStd.copyOf(),
            yMean = yMean,
            yStd = yStd
        )
    }

    // ---------------------------
    // 실제 LSTM 학습
    // ---------------------------

    fun trainLstm(
        payloadJson: String,
        onStatus: (String) -> Unit,
        epochsOverride: Int? = null
    ): WeightLocalTrainingResult {
        val prepared = prepareLstmData(payloadJson)
            ?: return WeightLocalTrainingResult(
                success = false,
                message = "Failed to prepare LSTM training data",
                sampleCount = 0,
                sequenceCount = 0,
                featureCount = INPUT_SIZE,
                epochs = 0,
                finalLoss = Double.NaN,
                modelFilePath = null,
                weights = DoubleArray(0),
                bias = 0.0,
                xMean = DoubleArray(0),
                xStd = DoubleArray(0),
                yMean = 0.0,
                yStd = 1.0
            )

        onStatus(
            "LSTM_TRAINING_PREPARED samples=${prepared.sampleCount} " +
                    "sequences=${prepared.sequenceCount} train_seq=${prepared.trainSequenceCount} " +
                    "test_seq=${prepared.testSequenceCount} seq_len=$sequenceLength feature_dim=$INPUT_SIZE"
        )

        val params = FlatParams.fromWeightParameters(getOrInitializeLstmParameters())

        val optimizer = AdamState(params)

        var finalTrainLoss = 0.0f
        var finalTestLoss = 0.0f
        val epochs = (epochsOverride ?: DEFAULT_LSTM_EPOCHS).coerceIn(1, 50)

        for (epoch in 1..epochs) {
            val grads = FlatGrads.zero()
            var trainLossSum = 0.0f

            for (sampleIdx in prepared.trainInputs.indices) {
                val sample = prepared.trainInputs[sampleIdx]
                val target = prepared.trainTargets[sampleIdx]

                val result = forwardAndBackwardSample(
                    params = params,
                    sequence = sample,
                    target = target,
                    training = true,
                    dropout = DEFAULT_DROPOUT,
                    random = Random(epoch * 1000 + sampleIdx)
                )

                trainLossSum += result.loss
                grads.addInPlace(result.grads)
            }

            grads.scaleInPlace(1.0f / prepared.trainInputs.size.toFloat())
            optimizer.step(params, grads, DEFAULT_LSTM_LR)

            finalTrainLoss = trainLossSum / prepared.trainInputs.size.toFloat()

            var testLossSum = 0.0f
            for (i in prepared.testInputs.indices) {
                val result = forwardOnlySample(
                    params = params,
                    sequence = prepared.testInputs[i],
                    training = false,
                    dropout = 0.0f,
                    random = Random(0)
                )
                val diff = result.prediction - prepared.testTargets[i]
                testLossSum += diff * diff
            }
            finalTestLoss = testLossSum / prepared.testInputs.size.toFloat()

            onStatus(
                "LSTM_TRAINING_EPOCH $epoch/$epochs " +
                        "train_loss=${"%.6f".format(finalTrainLoss)} " +
                        "test_loss=${"%.6f".format(finalTestLoss)}"
            )
        }

        val updatedParameters = params.toWeightLstmParameters()
        lastLstmParameters = updatedParameters
        lastLstmScaler = LstmScaler(
            xMean = prepared.xMean.copyOf(),
            xStd = prepared.xStd.copyOf(),
            yMean = prepared.yMean,
            yStd = prepared.yStd
        )
        val modelFile = saveLstmParameterSnapshot(updatedParameters, lastLstmScaler)

        return WeightLocalTrainingResult(
            success = true,
            message = "LSTM training complete",
            sampleCount = prepared.sampleCount,
            sequenceCount = prepared.sequenceCount,
            featureCount = INPUT_SIZE,
            epochs = epochs,
            finalLoss = finalTrainLoss.toDouble(),
            modelFilePath = modelFile.absolutePath,
            weights = DoubleArray(0),
            bias = 0.0,
            xMean = prepared.xMean.map { it.toDouble() }.toDoubleArray(),
            xStd = prepared.xStd.map { it.toDouble() }.toDoubleArray(),
            yMean = prepared.yMean.toDouble(),
            yStd = prepared.yStd.toDouble(),
            finalTrainLoss = finalTrainLoss.toDouble(),
            finalTestLoss = finalTestLoss.toDouble(),
            trainSequenceCount = prepared.trainSequenceCount,
            testSequenceCount = prepared.testSequenceCount
        )
    }

    fun evaluateLstm(payloadJson: String): LstmEvalResult {
        val prepared = prepareLstmData(payloadJson)
            ?: return LstmEvalResult(
                loss = Double.NaN,
                numExamples = 0,
                mae = Double.NaN,
                mse = Double.NaN,
                rmse = Double.NaN
            )

        val params = if (lastLstmParameters != null) {
            FlatParams.fromWeightParameters(lastLstmParameters!!)
        } else {
            FlatParams.randomInit(Random(42))
        }

        var totalLoss = 0.0f
        val preds = FloatArray(prepared.testInputs.size)
        val targets = prepared.testTargets

        for (i in prepared.testInputs.indices) {
            val result = forwardOnlySample(
                params = params,
                sequence = prepared.testInputs[i],
                training = false,
                dropout = 0.0f,
                random = Random(0)
            )
            val pred = result.prediction
            preds[i] = pred

            val diff = pred - targets[i]
            totalLoss += diff * diff
        }

        val loss = totalLoss / prepared.testInputs.size.toFloat()

        var mae = 0.0
        var mse = 0.0
        for (i in preds.indices) {
            val diff = (preds[i] - targets[i]).toDouble()
            mae += abs(diff)
            mse += diff * diff
        }
        mae /= preds.size.toDouble()
        mse /= preds.size.toDouble()

        return LstmEvalResult(
            loss = loss.toDouble(),
            numExamples = prepared.testInputs.size,
            mae = mae,
            mse = mse,
            rmse = sqrt(mse)
        )
    }

    // ---------------------------
    // 데이터 준비
    // ---------------------------

    private data class PreparedLstmData(
        val trainInputs: Array<Array<FloatArray>>,
        val trainTargets: FloatArray,
        val testInputs: Array<Array<FloatArray>>,
        val testTargets: FloatArray,
        val sampleCount: Int,
        val sequenceCount: Int,
        val trainSequenceCount: Int,
        val testSequenceCount: Int,
        val xMean: FloatArray,
        val xStd: FloatArray,
        val yMean: Float,
        val yStd: Float
    )

    private data class LstmScaler(
        val xMean: FloatArray,
        val xStd: FloatArray,
        val yMean: Float,
        val yStd: Float
    )

    private fun prepareLstmData(payloadJson: String): PreparedLstmData? {
        val rows = runner.parseRows(payloadJson)
        if (rows.isEmpty()) return null

        val sequences = runner.buildSequences(rows, sequenceLength)
        if (sequences.isEmpty()) return null

        val allInputs = Array(sequences.size) { sampleIdx ->
            Array(sequenceLength) { t ->
                floatArrayOf(
                    sequences[sampleIdx].dates[t],
                    sequences[sampleIdx].weights[t],
                    sequences[sampleIdx].bmis[t]
                )
            }
        }

        val allTargets = FloatArray(sequences.size) { i -> sequences[i].targetWeight }

        val totalSeq = sequences.size
        if (totalSeq < 2) return null

        // 시계열이므로 shuffle 없이 뒤쪽을 test로 사용
        var testCount = (totalSeq * 0.2f).toInt()
        if (testCount < 1) testCount = 1
        if (testCount >= totalSeq) testCount = 1

        val trainCount = totalSeq - testCount
        if (trainCount < 1) return null

        val trainInputsRaw = Array(trainCount) { i -> allInputs[i] }
        val trainTargetsRaw = FloatArray(trainCount) { i -> allTargets[i] }

        val testInputsRaw = Array(testCount) { i -> allInputs[trainCount + i] }
        val testTargetsRaw = FloatArray(testCount) { i -> allTargets[trainCount + i] }

        val registryScaler = loadRegistryLstmScaler()
        val xMean = registryScaler.xMean
        val xStd = registryScaler.xStd
        val yMean = registryScaler.yMean
        val yStd = registryScaler.yStd

        fun normalizeInputs(src: Array<Array<FloatArray>>): Array<Array<FloatArray>> {
            return Array(src.size) { i ->
                Array(sequenceLength) { t ->
                    FloatArray(INPUT_SIZE) { f ->
                        (src[i][t][f] - xMean[f]) / xStd[f]
                    }
                }
            }
        }

        fun normalizeTargets(src: FloatArray): FloatArray {
            return FloatArray(src.size) { i ->
                (src[i] - yMean) / yStd
            }
        }

        val trainInputs = normalizeInputs(trainInputsRaw)
        val trainTargets = normalizeTargets(trainTargetsRaw)

        val testInputs = normalizeInputs(testInputsRaw)
        val testTargets = normalizeTargets(testTargetsRaw)

        return PreparedLstmData(
            trainInputs = trainInputs,
            trainTargets = trainTargets,
            testInputs = testInputs,
            testTargets = testTargets,
            sampleCount = rows.size,
            sequenceCount = totalSeq,
            trainSequenceCount = trainCount,
            testSequenceCount = testCount,
            xMean = xMean,
            xStd = xStd,
            yMean = yMean,
            yStd = yStd
        )
    }

    // ---------------------------
    // 내부 모델 표현
    // ---------------------------

    private data class FlatParams(
        val wIh: FloatArray, // 128 * 3
        val wHh: FloatArray, // 128 * 32
        val bIh: FloatArray, // 128
        val bHh: FloatArray, // 128
        val w1: FloatArray,  // 32 * 32
        val b1: FloatArray,  // 32
        val w2: FloatArray,  // 16 * 32
        val b2: FloatArray,  // 16
        val w3: FloatArray,  // 1 * 16
        val b3: FloatArray   // 1
    ) {
        fun copyDeep(): FlatParams = FlatParams(
            wIh.copyOf(),
            wHh.copyOf(),
            bIh.copyOf(),
            bHh.copyOf(),
            w1.copyOf(),
            b1.copyOf(),
            w2.copyOf(),
            b2.copyOf(),
            w3.copyOf(),
            b3.copyOf()
        )

        fun toWeightLstmParameters(): WeightLstmParameters {
            return WeightLstmParameters(
                tensors = listOf(
                    TensorSpec("lstm.weight_ih_l0", intArrayOf(128, 3), wIh.copyOf()),
                    TensorSpec("lstm.weight_hh_l0", intArrayOf(128, 32), wHh.copyOf()),
                    TensorSpec("lstm.bias_ih_l0", intArrayOf(128), bIh.copyOf()),
                    TensorSpec("lstm.bias_hh_l0", intArrayOf(128), bHh.copyOf()),
                    TensorSpec("fc1.weight", intArrayOf(32, 32), w1.copyOf()),
                    TensorSpec("fc1.bias", intArrayOf(32), b1.copyOf()),
                    TensorSpec("fc2.weight", intArrayOf(16, 32), w2.copyOf()),
                    TensorSpec("fc2.bias", intArrayOf(16), b2.copyOf()),
                    TensorSpec("fc3.weight", intArrayOf(1, 16), w3.copyOf()),
                    TensorSpec("fc3.bias", intArrayOf(1), b3.copyOf()),
                )
            )
        }

        companion object {
            fun fromWeightParameters(parameters: WeightLstmParameters): FlatParams {
                val t = parameters.tensors
                return FlatParams(
                    wIh = t[0].values.copyOf(),
                    wHh = t[1].values.copyOf(),
                    bIh = t[2].values.copyOf(),
                    bHh = t[3].values.copyOf(),
                    w1 = t[4].values.copyOf(),
                    b1 = t[5].values.copyOf(),
                    w2 = t[6].values.copyOf(),
                    b2 = t[7].values.copyOf(),
                    w3 = t[8].values.copyOf(),
                    b3 = t[9].values.copyOf()
                )
            }

            fun randomInit(random: Random): FlatParams {
                fun kaiming(sizeIn: Int, sizeOut: Int): FloatArray {
                    val bound = sqrt(6.0f / sizeIn.toFloat())
                    return FloatArray(sizeOut * sizeIn) {
                        random.nextFloat() * 2f * bound - bound
                    }
                }

                fun uniform(size: Int, fanIn: Int): FloatArray {
                    val bound = 1.0f / sqrt(fanIn.toFloat())
                    return FloatArray(size) {
                        random.nextFloat() * 2f * bound - bound
                    }
                }

                return FlatParams(
                    wIh = uniform(GATE_SIZE * INPUT_SIZE, HIDDEN_SIZE),
                    wHh = uniform(GATE_SIZE * HIDDEN_SIZE, HIDDEN_SIZE),
                    bIh = FloatArray(GATE_SIZE),
                    bHh = FloatArray(GATE_SIZE),
                    w1 = kaiming(HIDDEN_SIZE, FC1_OUT),
                    b1 = FloatArray(FC1_OUT),
                    w2 = kaiming(FC1_OUT, FC2_OUT),
                    b2 = FloatArray(FC2_OUT),
                    w3 = kaiming(FC2_OUT, OUTPUT_SIZE),
                    b3 = FloatArray(OUTPUT_SIZE),
                )
            }
        }
    }

    private data class FlatGrads(
        val wIh: FloatArray,
        val wHh: FloatArray,
        val bIh: FloatArray,
        val bHh: FloatArray,
        val w1: FloatArray,
        val b1: FloatArray,
        val w2: FloatArray,
        val b2: FloatArray,
        val w3: FloatArray,
        val b3: FloatArray
    ) {
        fun addInPlace(other: FlatGrads) {
            for (i in wIh.indices) wIh[i] += other.wIh[i]
            for (i in wHh.indices) wHh[i] += other.wHh[i]
            for (i in bIh.indices) bIh[i] += other.bIh[i]
            for (i in bHh.indices) bHh[i] += other.bHh[i]
            for (i in w1.indices) w1[i] += other.w1[i]
            for (i in b1.indices) b1[i] += other.b1[i]
            for (i in w2.indices) w2[i] += other.w2[i]
            for (i in b2.indices) b2[i] += other.b2[i]
            for (i in w3.indices) w3[i] += other.w3[i]
            for (i in b3.indices) b3[i] += other.b3[i]
        }

        fun scaleInPlace(scale: Float) {
            for (i in wIh.indices) wIh[i] *= scale
            for (i in wHh.indices) wHh[i] *= scale
            for (i in bIh.indices) bIh[i] *= scale
            for (i in bHh.indices) bHh[i] *= scale
            for (i in w1.indices) w1[i] *= scale
            for (i in b1.indices) b1[i] *= scale
            for (i in w2.indices) w2[i] *= scale
            for (i in b2.indices) b2[i] *= scale
            for (i in w3.indices) w3[i] *= scale
            for (i in b3.indices) b3[i] *= scale
        }

        companion object {
            fun zero() = FlatGrads(
                FloatArray(GATE_SIZE * INPUT_SIZE),
                FloatArray(GATE_SIZE * HIDDEN_SIZE),
                FloatArray(GATE_SIZE),
                FloatArray(GATE_SIZE),
                FloatArray(FC1_OUT * HIDDEN_SIZE),
                FloatArray(FC1_OUT),
                FloatArray(FC2_OUT * FC1_OUT),
                FloatArray(FC2_OUT),
                FloatArray(OUTPUT_SIZE * FC2_OUT),
                FloatArray(OUTPUT_SIZE)
            )
        }
    }

    private class AdamState(params: FlatParams) {
        private val m = params.copyDeep()
        private val v = params.copyDeep()
        private var stepCount = 0

        init {
            zeroParams(m)
            zeroParams(v)
        }

        fun step(params: FlatParams, grads: FlatGrads, lr: Float) {
            stepCount += 1
            updateTensor(params.wIh, grads.wIh, m.wIh, v.wIh, lr, stepCount)
            updateTensor(params.wHh, grads.wHh, m.wHh, v.wHh, lr, stepCount)
            updateTensor(params.bIh, grads.bIh, m.bIh, v.bIh, lr, stepCount)
            updateTensor(params.bHh, grads.bHh, m.bHh, v.bHh, lr, stepCount)
            updateTensor(params.w1, grads.w1, m.w1, v.w1, lr, stepCount)
            updateTensor(params.b1, grads.b1, m.b1, v.b1, lr, stepCount)
            updateTensor(params.w2, grads.w2, m.w2, v.w2, lr, stepCount)
            updateTensor(params.b2, grads.b2, m.b2, v.b2, lr, stepCount)
            updateTensor(params.w3, grads.w3, m.w3, v.w3, lr, stepCount)
            updateTensor(params.b3, grads.b3, m.b3, v.b3, lr, stepCount)
        }

        private fun updateTensor(
            params: FloatArray,
            grads: FloatArray,
            m: FloatArray,
            v: FloatArray,
            lr: Float,
            t: Int
        ) {
            val beta1Pow = ADAM_BETA1.toDouble().pow(t.toDouble()).toFloat()
            val beta2Pow = ADAM_BETA2.toDouble().pow(t.toDouble()).toFloat()

            for (i in params.indices) {
                m[i] = ADAM_BETA1 * m[i] + (1f - ADAM_BETA1) * grads[i]
                v[i] = ADAM_BETA2 * v[i] + (1f - ADAM_BETA2) * grads[i] * grads[i]

                val mHat = m[i] / (1f - beta1Pow)
                val vHat = v[i] / (1f - beta2Pow)

                params[i] -= lr * mHat / (sqrt(vHat) + ADAM_EPS)
            }
        }

        private fun zeroParams(p: FlatParams) {
            p.wIh.fill(0f)
            p.wHh.fill(0f)
            p.bIh.fill(0f)
            p.bHh.fill(0f)
            p.w1.fill(0f)
            p.b1.fill(0f)
            p.w2.fill(0f)
            p.b2.fill(0f)
            p.w3.fill(0f)
            p.b3.fill(0f)
        }
    }

    private data class StepCache(
        val x: FloatArray,
        val hPrev: FloatArray,
        val cPrev: FloatArray,
        val i: FloatArray,
        val f: FloatArray,
        val g: FloatArray,
        val o: FloatArray,
        val c: FloatArray,
        val h: FloatArray
    )

    private data class HeadCache(
        val lastH: FloatArray,
        val z1: FloatArray,
        val a1: FloatArray,
        val mask1: FloatArray,
        val a1d: FloatArray,
        val z2: FloatArray,
        val a2: FloatArray,
        val mask2: FloatArray,
        val a2d: FloatArray,
        val pred: Float
    )

    private data class SampleGradResult(
        val loss: Float,
        val grads: FlatGrads
    )

    private data class ForwardOnlyResult(
        val prediction: Float
    )

    private fun forwardAndBackwardSample(
        params: FlatParams,
        sequence: Array<FloatArray>,
        target: Float,
        training: Boolean,
        dropout: Float,
        random: Random
    ): SampleGradResult {
        val stepCaches = mutableListOf<StepCache>()

        var hPrev = FloatArray(HIDDEN_SIZE)
        var cPrev = FloatArray(HIDDEN_SIZE)

        for (t in sequence.indices) {
            val x = sequence[t]
            val iGate = FloatArray(HIDDEN_SIZE)
            val fGate = FloatArray(HIDDEN_SIZE)
            val gGate = FloatArray(HIDDEN_SIZE)
            val oGate = FloatArray(HIDDEN_SIZE)
            val c = FloatArray(HIDDEN_SIZE)
            val h = FloatArray(HIDDEN_SIZE)

            for (u in 0 until HIDDEN_SIZE) {
                val gi = gatePreAct(params, 0 * HIDDEN_SIZE + u, x, hPrev)
                val gf = gatePreAct(params, 1 * HIDDEN_SIZE + u, x, hPrev)
                val gg = gatePreAct(params, 2 * HIDDEN_SIZE + u, x, hPrev)
                val go = gatePreAct(params, 3 * HIDDEN_SIZE + u, x, hPrev)

                iGate[u] = sigmoid(gi)
                fGate[u] = sigmoid(gf)
                gGate[u] = tanh(gg)
                oGate[u] = sigmoid(go)

                c[u] = fGate[u] * cPrev[u] + iGate[u] * gGate[u]
                h[u] = oGate[u] * tanh(c[u])
            }

            stepCaches += StepCache(
                x = x.copyOf(),
                hPrev = hPrev.copyOf(),
                cPrev = cPrev.copyOf(),
                i = iGate,
                f = fGate,
                g = gGate,
                o = oGate,
                c = c,
                h = h
            )

            hPrev = h
            cPrev = c
        }

        val head = forwardHead(
            params = params,
            lastH = hPrev,
            training = training,
            dropout = dropout,
            random = random
        )

        val diff = head.pred - target
        val loss = diff * diff
        val dPred = 2f * diff

        val grads = FlatGrads.zero()

        // fc3 backward
        val da2d = FloatArray(FC2_OUT)
        for (i in 0 until FC2_OUT) {
            grads.w3[i] += dPred * head.a2d[i]
            da2d[i] += params.w3[i] * dPred
        }
        grads.b3[0] += dPred

        // dropout2 backward
        val da2 = FloatArray(FC2_OUT)
        for (i in 0 until FC2_OUT) {
            da2[i] = da2d[i] * head.mask2[i]
        }

        // relu on z2
        val dz2 = FloatArray(FC2_OUT)
        for (i in 0 until FC2_OUT) {
            dz2[i] = if (head.z2[i] > 0f) da2[i] else 0f
        }

        // fc2 backward
        val da1d = FloatArray(FC1_OUT)
        for (row in 0 until FC2_OUT) {
            grads.b2[row] += dz2[row]
            for (col in 0 until FC1_OUT) {
                grads.w2[row * FC1_OUT + col] += dz2[row] * head.a1d[col]
                da1d[col] += params.w2[row * FC1_OUT + col] * dz2[row]
            }
        }

        // dropout1 backward
        val da1 = FloatArray(FC1_OUT)
        for (i in 0 until FC1_OUT) {
            da1[i] = da1d[i] * head.mask1[i]
        }

        // relu on z1
        val dz1 = FloatArray(FC1_OUT)
        for (i in 0 until FC1_OUT) {
            dz1[i] = if (head.z1[i] > 0f) da1[i] else 0f
        }

        // fc1 backward to last hidden
        val dhFromHead = FloatArray(HIDDEN_SIZE)
        for (row in 0 until FC1_OUT) {
            grads.b1[row] += dz1[row]
            for (col in 0 until HIDDEN_SIZE) {
                grads.w1[row * HIDDEN_SIZE + col] += dz1[row] * head.lastH[col]
                dhFromHead[col] += params.w1[row * HIDDEN_SIZE + col] * dz1[row]
            }
        }

        // LSTM backward through time
        var dhNext = dhFromHead
        var dcNext = FloatArray(HIDDEN_SIZE)

        for (t in stepCaches.indices.reversed()) {
            val cache = stepCaches[t]
            val dhPrev = FloatArray(HIDDEN_SIZE)
            val dcPrev = FloatArray(HIDDEN_SIZE)

            for (u in 0 until HIDDEN_SIZE) {
                val tanhC = tanh(cache.c[u])
                val dO = dhNext[u] * tanhC
                val dC = dhNext[u] * cache.o[u] * (1f - tanhC * tanhC) + dcNext[u]
                val dF = dC * cache.cPrev[u]
                val dI = dC * cache.g[u]
                val dG = dC * cache.i[u]
                dcPrev[u] = dC * cache.f[u]

                val dAi = dI * cache.i[u] * (1f - cache.i[u])
                val dAf = dF * cache.f[u] * (1f - cache.f[u])
                val dAg = dG * (1f - cache.g[u] * cache.g[u])
                val dAo = dO * cache.o[u] * (1f - cache.o[u])

                accumulateGateGrad(params, grads, 0 * HIDDEN_SIZE + u, dAi, cache.x, cache.hPrev, dhPrev)
                accumulateGateGrad(params, grads, 1 * HIDDEN_SIZE + u, dAf, cache.x, cache.hPrev, dhPrev)
                accumulateGateGrad(params, grads, 2 * HIDDEN_SIZE + u, dAg, cache.x, cache.hPrev, dhPrev)
                accumulateGateGrad(params, grads, 3 * HIDDEN_SIZE + u, dAo, cache.x, cache.hPrev, dhPrev)

                dcNext[u] = dcPrev[u]
            }

            dhNext = dhPrev
        }

        return SampleGradResult(loss = loss, grads = grads)
    }

    private fun forwardOnlySample(
        params: FlatParams,
        sequence: Array<FloatArray>,
        training: Boolean,
        dropout: Float,
        random: Random
    ): ForwardOnlyResult {
        var hPrev = FloatArray(HIDDEN_SIZE)
        var cPrev = FloatArray(HIDDEN_SIZE)

        for (t in sequence.indices) {
            val x = sequence[t]
            val c = FloatArray(HIDDEN_SIZE)
            val h = FloatArray(HIDDEN_SIZE)

            for (u in 0 until HIDDEN_SIZE) {
                val iGate = sigmoid(gatePreAct(params, 0 * HIDDEN_SIZE + u, x, hPrev))
                val fGate = sigmoid(gatePreAct(params, 1 * HIDDEN_SIZE + u, x, hPrev))
                val gGate = tanh(gatePreAct(params, 2 * HIDDEN_SIZE + u, x, hPrev))
                val oGate = sigmoid(gatePreAct(params, 3 * HIDDEN_SIZE + u, x, hPrev))

                c[u] = fGate * cPrev[u] + iGate * gGate
                h[u] = oGate * tanh(c[u])
            }

            hPrev = h
            cPrev = c
        }

        val head = forwardHead(
            params = params,
            lastH = hPrev,
            training = training,
            dropout = dropout,
            random = random
        )

        return ForwardOnlyResult(prediction = head.pred)
    }

    private fun forwardHead(
        params: FlatParams,
        lastH: FloatArray,
        training: Boolean,
        dropout: Float,
        random: Random
    ): HeadCache {
        val z1 = FloatArray(FC1_OUT)
        for (row in 0 until FC1_OUT) {
            var sum = params.b1[row]
            for (col in 0 until HIDDEN_SIZE) {
                sum += params.w1[row * HIDDEN_SIZE + col] * lastH[col]
            }
            z1[row] = sum
        }

        val a1 = FloatArray(FC1_OUT) { i -> if (z1[i] > 0f) z1[i] else 0f }
        val mask1 = dropoutMask(FC1_OUT, training, dropout, random)
        val a1d = FloatArray(FC1_OUT) { i -> a1[i] * mask1[i] }

        val z2 = FloatArray(FC2_OUT)
        for (row in 0 until FC2_OUT) {
            var sum = params.b2[row]
            for (col in 0 until FC1_OUT) {
                sum += params.w2[row * FC1_OUT + col] * a1d[col]
            }
            z2[row] = sum
        }

        val a2 = FloatArray(FC2_OUT) { i -> if (z2[i] > 0f) z2[i] else 0f }
        val mask2 = dropoutMask(FC2_OUT, training, dropout, random)
        val a2d = FloatArray(FC2_OUT) { i -> a2[i] * mask2[i] }

        var pred = params.b3[0]
        for (col in 0 until FC2_OUT) {
            pred += params.w3[col] * a2d[col]
        }

        return HeadCache(
            lastH = lastH.copyOf(),
            z1 = z1,
            a1 = a1,
            mask1 = mask1,
            a1d = a1d,
            z2 = z2,
            a2 = a2,
            mask2 = mask2,
            a2d = a2d,
            pred = pred
        )
    }

    private fun dropoutMask(size: Int, training: Boolean, dropout: Float, random: Random): FloatArray {
        if (!training || dropout <= 0f) {
            return FloatArray(size) { 1f }
        }
        val keepProb = 1f - dropout
        return FloatArray(size) {
            if (random.nextFloat() < dropout) 0f else 1f / keepProb
        }
    }

    private fun gatePreAct(
        params: FlatParams,
        gateRow: Int,
        x: FloatArray,
        hPrev: FloatArray
    ): Float {
        var sum = params.bIh[gateRow] + params.bHh[gateRow]

        for (i in 0 until INPUT_SIZE) {
            sum += params.wIh[gateRow * INPUT_SIZE + i] * x[i]
        }
        for (i in 0 until HIDDEN_SIZE) {
            sum += params.wHh[gateRow * HIDDEN_SIZE + i] * hPrev[i]
        }
        return sum
    }

    private fun accumulateGateGrad(
        params: FlatParams,
        grads: FlatGrads,
        gateRow: Int,
        gateDelta: Float,
        x: FloatArray,
        hPrev: FloatArray,
        dhPrev: FloatArray
    ) {
        grads.bIh[gateRow] += gateDelta
        grads.bHh[gateRow] += gateDelta

        for (i in 0 until INPUT_SIZE) {
            grads.wIh[gateRow * INPUT_SIZE + i] += gateDelta * x[i]
        }
        for (i in 0 until HIDDEN_SIZE) {
            grads.wHh[gateRow * HIDDEN_SIZE + i] += gateDelta * hPrev[i]
            dhPrev[i] += params.wHh[gateRow * HIDDEN_SIZE + i] * gateDelta
        }
    }

    private fun sigmoid(x: Float): Float = (1f / (1f + exp(-x)))



    // ---------------------------
    // 저장 / 재로드
    // ---------------------------

    private fun saveLinearModel(
        sequenceLength: Int,
        featureCount: Int,
        xMean: DoubleArray,
        xStd: DoubleArray,
        yMean: Double,
        yStd: Double,
        weights: DoubleArray,
        bias: Double,
        finalLoss: Double
    ): File {
        val dir = File(context.filesDir, "tool_ai/mock_registry/weight_prediction")
        if (!dir.exists()) dir.mkdirs()

        val outFile = File(dir, "weight_local_linear_model.json")

        val root = JSONObject()
            .put("modelType", "weight_local_linear_regression")
            .put("sequenceLength", sequenceLength)
            .put("featureCount", featureCount)
            .put("featureOrder", JSONArray(buildFeatureOrder(sequenceLength)))
            .put("xMean", JSONArray(xMean.toList()))
            .put("xStd", JSONArray(xStd.toList()))
            .put("yMean", yMean)
            .put("yStd", yStd)
            .put("weights", JSONArray(weights.toList()))
            .put("bias", bias)
            .put("finalLoss", finalLoss)

        outFile.writeText(root.toString(2))
        Log.i(TAG, "LINEAR_MODEL_SAVED path=${outFile.absolutePath}")
        return outFile
    }

    private fun saveLstmParameterSnapshot(
        parameters: WeightLstmParameters,
        scaler: LstmScaler? = lastLstmScaler
    ): File {
        val dir = File(context.filesDir, "tool_ai/mock_registry/weight_prediction")
        if (!dir.exists()) dir.mkdirs()

        val outFile = File(dir, "local_parameters.json")

        val tensorArray = JSONArray()
        parameters.tensors.forEach { tensor ->
            val valuesJson = JSONArray()
            tensor.values.forEach { valuesJson.put(it.toDouble()) }

            tensorArray.put(
                JSONObject()
                    .put("name", tensor.name)
                    .put("shape", JSONArray(tensor.shape.toList()))
                    .put("values", valuesJson)
            )
        }

        val root = JSONObject()
            .put("modelType", "weight_lstm_parameters")
            .put("sequenceLength", sequenceLength)
            .put("featureCount", INPUT_SIZE)
            .put("tensorCount", parameters.tensors.size)
            .put("tensors", tensorArray)

        scaler?.let {
            root
                .put("xMean", JSONArray(it.xMean.map { value -> value.toDouble() }))
                .put("xStd", JSONArray(it.xStd.map { value -> value.toDouble() }))
                .put("yMean", it.yMean.toDouble())
                .put("yStd", it.yStd.toDouble())
        }

        outFile.writeText(root.toString(2))
        Log.i(TAG, "GLOBAL_PARAMS_SAVED path=${outFile.absolutePath} tensorCount=${parameters.tensors.size}")
        return outFile
    }

    private fun loadPersistedLstmParameters(): WeightLstmParameters? {
        val file = File(
            context.filesDir,
            "tool_ai/mock_registry/weight_prediction/local_parameters.json"
        )
        if (!file.exists()) return null

        return runCatching {
            val root = JSONObject(file.readText())
            val tensorsJson = root.getJSONArray("tensors")
            val tensors = mutableListOf<TensorSpec>()

            for (i in 0 until tensorsJson.length()) {
                val tensorObj = tensorsJson.getJSONObject(i)
                val name = tensorObj.getString("name")
                val shapeJson = tensorObj.getJSONArray("shape")
                val valuesJson = tensorObj.getJSONArray("values")

                val shape = IntArray(shapeJson.length()) { idx -> shapeJson.getInt(idx) }
                val values = FloatArray(valuesJson.length()) { idx -> valuesJson.getDouble(idx).toFloat() }

                tensors += TensorSpec(
                    name = name,
                    shape = shape,
                    values = values
                )
            }

            lastLstmScaler = loadRegistryLstmScaler()
            val params = WeightLstmParameters(tensors)
            Log.i(
                TAG,
                "GLOBAL_PARAMS_LOADED path=${file.absolutePath} tensorCount=${params.tensors.size} scaler=${lastLstmScaler != null}"
            )
            params
        }.getOrElse { t ->
            Log.e(TAG, "GLOBAL_PARAMS_LOAD_FAILED", t)
            null
        }
    }

    private fun loadRegistryLstmScaler(): LstmScaler {
        val installedFile = File(
            context.filesDir,
            "tool_ai/mock_registry/weight_prediction/scaler.json"
        )
        val rawJson = if (installedFile.isFile) {
            installedFile.readText()
        } else {
            context.assets.open("mock_registry/weight_prediction/scaler.json")
                .bufferedReader()
                .use { it.readText() }
        }
        val root = JSONObject(rawJson)
        val xMean = parseFloatArray(root.getJSONArray("xMean"))
        val xStd = parseFloatArray(root.getJSONArray("xStd"))
        require(xMean.size == INPUT_SIZE && xStd.size == INPUT_SIZE) {
            "Weight registry scaler feature count must be $INPUT_SIZE"
        }
        val yMean = root.getDouble("yMean").toFloat()
        val yStd = root.getDouble("yStd").toFloat()
        require(xMean.all { it.isFinite() } && xStd.all { it.isFinite() && it > 1e-8f }) {
            "Weight registry scaler xMean/xStd are invalid"
        }
        require(yMean.isFinite() && yStd.isFinite() && yStd > 1e-8f) {
            "Weight registry scaler yMean/yStd are invalid"
        }
        return LstmScaler(xMean, xStd, yMean, yStd)
    }

    private fun parseFloatArray(values: JSONArray): FloatArray =
        FloatArray(values.length()) { idx -> values.getDouble(idx).toFloat() }

    private fun normalizeFeature(value: Float, mean: Float, std: Float): Float {
        val safeStd = if (abs(std) < 1e-8f) 1.0f else std
        return (value - mean) / safeStd
    }

    private fun buildFeatureOrder(sequenceLength: Int): List<String> {
        val result = mutableListOf<String>()
        for (i in 0 until sequenceLength) {
            result += "t${i}_DateNumeric"
            result += "t${i}_WeightKg"
            result += "t${i}_BMI"
        }
        return result
    }
}
