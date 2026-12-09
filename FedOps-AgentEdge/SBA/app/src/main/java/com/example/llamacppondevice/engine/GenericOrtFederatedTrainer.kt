package com.example.llamacppondevice.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtTrainingSession
import com.example.llamacppondevice.toolai.FederatedToolRegistry
import com.example.llamacppondevice.toolai.FederatedToolSpec
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import com.example.llamacppondevice.federated.ecg.EcgTrainingPayload
import com.example.llamacppondevice.federated.flower.FlowerParameters
import com.example.llamacppondevice.federated.flower.FlowerTensor
import com.example.llamacppondevice.federated.runtime.FitConfig
import com.example.llamacppondevice.federated.runtime.FitExecutionResult
import com.example.llamacppondevice.federated.runtime.EvaluateExecutionResult
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.zip.ZipInputStream
import kotlin.math.abs
import kotlin.math.expm1
import kotlin.math.sqrt

data class GenericOrtFitResult(
    val modelBytes: ByteArray,
    val numExamples: Int,
    val loss: Double
)

data class GenericOrtEvaluationResult(
    val numExamples: Int,
    val loss: Double,
    val mae: Double,
    val mse: Double,
    val rmse: Double
)

class GenericOrtFederatedTrainer(
    private val registry: FederatedToolRegistry,
    private val spec: FederatedToolSpec,
    payloadJson: String
) : AutoCloseable {
    companion object {
        /** Same ORT trainer, ECG adapter: immutable source checkpoint is reloaded for EACH FIT_INS. */
        internal suspend fun fitEcg(
            root: File, payload: EcgTrainingPayload, incoming: FlowerParameters, config: FitConfig,
            requireAuthorization: suspend () -> Unit, onStatus: (String) -> Unit = {}
        ): FitExecutionResult {
            val contract = EcgOrtContract.load(root)
            contract.validate(incoming)
            validateEcgPayload(payload)
            require(config.localEpochs > 0 && config.batchSize > 0 && config.learningRate.isFinite() && config.learningRate > 0)
            requireAuthorization()
            val env = OrtEnvironment.getEnvironment()
            check(env.isTrainingEnabled) { "Native ORT Training is unavailable" }
            // New Session + original checkpoint resets Adam moments per source training contract.
            env.createTrainingSession(File(root, "model/checkpoint").path,
                File(root, "model/training_model.onnx").path, File(root, "model/eval_model.onnx").path,
                File(root, "model/optimizer_model.onnx").path).use { active ->
                incoming.tensors.forEach { tensor ->
                    OrtNamedParameters.write(active, tensor.name, tensor.shape.map(Int::toLong).toLongArray(), tensor.values)
                }
                val imported = readEcgParameters(active, contract)
                check(incoming.tensors.zip(imported.tensors).all { (a, b) -> a.values.contentEquals(b.values) }) { "ORT import roundtrip failed" }
                active.setLearningRate(config.learningRate)
                val labelsName = active.trainInputNames.single { it != contract.featureName }
                require(active.trainInputNames.size == 2 && contract.featureName in active.trainInputNames)
                var totalLoss = 0.0; var totalSeen = 0; var batchCount = 0
                repeat(config.localEpochs) { epoch ->
                    payload.rows.chunked(config.batchSize).forEach { rows ->
                        currentCoroutineContext().ensureActive()
                        requireAuthorization()
                        val inputs = FloatArray(rows.size * 256) { rows[it / 256].features[it % 256] }
                        val labels = LongArray(rows.size) { rows[it].label }
                        OnnxTensor.createTensor(env, FloatBuffer.wrap(inputs), longArrayOf(rows.size.toLong(), 1, 256)).use { x ->
                            OnnxTensor.createTensor(env, LongBuffer.wrap(labels), longArrayOf(rows.size.toLong())).use { y ->
                                active.trainStep(linkedMapOf(contract.featureName to x, labelsName to y)).use { result ->
                                    val loss = (result.get(0) as OnnxTensor).floatBuffer.get(0)
                                    check(loss.isFinite()) { "Native ORT produced nonfinite loss" }
                                    totalLoss += loss * rows.size; totalSeen += rows.size
                                }
                                active.optimizerStep()
                                active.lazyResetGrad()
                            }
                        }
                        batchCount++
                        onStatus("NATIVE_ORT_ECG epoch=${epoch + 1} batch=$batchCount examples=${rows.size} trainStep=ok optimizerStep=ok lazyResetGrad=ok")
                    }
                }
                val updated = readEcgParameters(active, contract)
                contract.validate(updated)
                val changed = incoming.tensors.zip(updated.tensors).count { (a, b) -> !a.values.contentEquals(b.values) }
                check(changed > 0) { "Native ORT returned unchanged parameters" }
                requireAuthorization() // A revoked/expired grant can never publish FIT_RES.
                val metrics = evaluateEcgSession(active, contract, payload, config.batchSize, requireAuthorization)
                onStatus("NATIVE_ORT_ECG tensors=14 changed=$changed examples=${payload.sampleCount} batches=$batchCount")
                return FitExecutionResult(updated, payload.sampleCount, (totalLoss / totalSeen).toFloat(), metrics.accuracy,
                    "Native ORT ECG: $changed/14 tensors updated; $batchCount optimizer steps")
            }
        }

        internal suspend fun evaluateEcg(root: File, payload: EcgTrainingPayload, incoming: FlowerParameters,
            requireAuthorization: suspend () -> Unit): EvaluateExecutionResult {
            val contract = EcgOrtContract.load(root); contract.validate(incoming); validateEcgPayload(payload)
            requireAuthorization()
            OrtEnvironment.getEnvironment().createTrainingSession(File(root, "model/checkpoint").path,
                File(root, "model/training_model.onnx").path, File(root, "model/eval_model.onnx").path,
                File(root, "model/optimizer_model.onnx").path).use { active ->
                incoming.tensors.forEach { OrtNamedParameters.write(active, it.name, it.shape.map(Int::toLong).toLongArray(), it.values) }
                val result = evaluateEcgSession(active, contract, payload, 32, requireAuthorization)
                requireAuthorization()
                return result
            }
        }
        private fun readEcgParameters(active: OrtTrainingSession, contract: EcgOrtContract) = FlowerParameters(contract.layout.map {
            FlowerTensor(it.name, it.shape.copyOf(), OrtNamedParameters.read(active, it.name, it.shape.map(Int::toLong).toLongArray()))
        })
        private fun validateEcgPayload(payload: EcgTrainingPayload) {
            require(payload.featureType == "float32" && payload.labelType == "int64" && payload.featureShape == listOf(1, 256))
            require(payload.classes == listOf("N", "S", "V", "F", "Q"))
            require(payload.rows.isNotEmpty() && payload.sampleCount == payload.rows.size)
            // HealthCollector's ECG rows are already normalized by its existing MLII beat adapter.
            // Preserve the task's single preprocessing pass; no regression scaler or label normalization.
            require(payload.rows.all { it.features.size == 256 && it.features.all(Float::isFinite) && it.label in 0L..4L })
        }
        private suspend fun evaluateEcgSession(active: OrtTrainingSession, contract: EcgOrtContract,
            payload: EcgTrainingPayload, batchSize: Int,
            checkSession: suspend () -> Unit): EvaluateExecutionResult {
            val env = OrtEnvironment.getEnvironment()
            val labelName = active.evalInputNames.single { it != contract.featureName }
            var loss = 0.0; var correct = 0
            payload.rows.chunked(batchSize).forEach { rows ->
                currentCoroutineContext().ensureActive()
                checkSession()
                val inputs = FloatArray(rows.size * 256) { rows[it / 256].features[it % 256] }
                OnnxTensor.createTensor(env, FloatBuffer.wrap(inputs), longArrayOf(rows.size.toLong(), 1, 256)).use { x ->
                    OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(rows.size) { rows[it].label }), longArrayOf(rows.size.toLong())).use { y ->
                        active.evalStep(linkedMapOf(contract.featureName to x, labelName to y)).use { result ->
                            val batchLoss = (result.get(0) as OnnxTensor).floatBuffer.get(0)
                            check(batchLoss.isFinite())
                            loss += batchLoss * rows.size
                            val logits = (result.get(contract.predictionName).orElseThrow { IllegalStateException("ECG logits missing") } as OnnxTensor).floatBuffer
                            rows.indices.forEach { i ->
                                val prediction = (0..4).maxBy { logits.get(i * 5 + it) }
                                if (prediction.toLong() == rows[i].label) correct++
                            }
                        }
                    }
                }
            }
            return EvaluateExecutionResult(payload.sampleCount, (loss / payload.sampleCount).toFloat(), correct.toFloat() / payload.sampleCount, "Native ORT ECG evaluation")
        }
    }
    private val environment = OrtEnvironment.getEnvironment()
    private val baseDirectory = registry.materializeBundle(spec)
    private val payload = GenericTrainingPayload.fromJson(payloadJson, spec)
    private val scaler = TrainingScaler.fromFile(File(baseDirectory, "scaler.json"), payload.featureCount)
    private var sessionDirectory = baseDirectory
    private var session: OrtTrainingSession? = null

    init {
        require(environment.isTrainingEnabled) {
            "The packaged ONNX Runtime does not include training APIs"
        }
    }

    fun applyGlobalArtifacts(zipBytes: ByteArray) {
        require(zipBytes.isNotEmpty()) { "Global training artifact bundle is empty" }
        closeSession()
        val target = File(baseDirectory.parentFile, "fl_sessions/${sanitize(spec.taskId)}")
        if (target.exists()) target.deleteRecursively()
        target.mkdirs()
        unzipSafely(zipBytes, target)
        sessionDirectory = target
        session = createSession(target)
        validateSessionInputs()
        requireSession().setLearningRate(spec.learningRate)
    }

    fun exportModel(): ByteArray {
        val activeSession = session ?: return File(baseDirectory, "model.onnx").readBytes()
        val output = File(sessionDirectory, "client_model_${System.nanoTime()}.onnx")
        activeSession.exportModelForInference(output.toPath(), arrayOf(spec.predictionOutputName))
        return output.readBytes().also { output.delete() }
    }

    fun fit(epochsOverride: Int? = null, onStatus: (String) -> Unit = {}): GenericOrtFitResult {
        val epochs = (epochsOverride ?: spec.epochs).coerceAtLeast(1)
        val activeSession = requireSession()
        var lastLoss = Double.NaN
        repeat(epochs) { epoch ->
            var epochLoss = 0.0
            payload.samples.forEach { sample ->
                val tensors = sampleTensors(sample)
                try {
                    activeSession.trainStep(tensors).use { result ->
                        lastLoss = firstFloat(result.get(0)).toDouble()
                        epochLoss += lastLoss
                    }
                    activeSession.optimizerStep()
                    activeSession.lazyResetGrad()
                } finally {
                    tensors.values.forEach(OnnxTensor::close)
                }
            }
            lastLoss = epochLoss / payload.samples.size
            onStatus("LOCAL_TRAIN_EPOCH epoch=${epoch + 1}/$epochs loss=$lastLoss")
        }
        return GenericOrtFitResult(
            modelBytes = exportModel(),
            numExamples = payload.samples.size,
            loss = lastLoss
        )
    }

    fun evaluate(): GenericOrtEvaluationResult {
        val activeSession = requireSession()
        var normalizedSquaredError = 0.0
        var absoluteError = 0.0
        var squaredError = 0.0
        payload.samples.forEach { sample ->
            val tensors = sampleTensors(sample)
            try {
                activeSession.evalStep(tensors).use { result ->
                    val predictionValue = result.get(spec.predictionOutputName).orElseThrow {
                        IllegalStateException(
                            "Evaluation prediction output is missing: ${spec.predictionOutputName}"
                        )
                    }
                    val predictedNormalized = firstFloat(predictionValue).toDouble()
                    val expectedNormalized = (sample.label - scaler.yMean) / scaler.yStd
                    normalizedSquaredError += (predictedNormalized - expectedNormalized).let { it * it }

                    val predicted = restoreLabelTransform(
                        predictedNormalized * scaler.yStd + scaler.yMean
                    )
                    val expected = restoreLabelTransform(sample.label)
                    val error = predicted - expected
                    absoluteError += abs(error)
                    squaredError += error * error
                }
            } finally {
                tensors.values.forEach(OnnxTensor::close)
            }
        }
        val count = payload.samples.size
        val mse = squaredError / count
        return GenericOrtEvaluationResult(
            numExamples = count,
            loss = normalizedSquaredError / count,
            mae = absoluteError / count,
            mse = mse,
            rmse = sqrt(mse)
        )
    }

    override fun close() = closeSession()

    private fun sampleTensors(sample: GenericTrainingSample): Map<String, OnnxTensor> {
        val normalizedFeatures = FloatArray(sample.features.size) { index ->
            val feature = index % payload.featureCount
            ((sample.features[index] - scaler.xMean[feature]) / scaler.xStd[feature]).toFloat()
        }
        val normalizedLabel = ((sample.label - scaler.yMean) / scaler.yStd).toFloat()
        val featureTensor = OnnxTensor.createTensor(
            environment,
            FloatBuffer.wrap(normalizedFeatures),
            longArrayOf(1, payload.sequenceLength.toLong(), payload.featureCount.toLong())
        )
        val labelTensor = OnnxTensor.createTensor(
            environment,
            FloatBuffer.wrap(floatArrayOf(normalizedLabel)),
            spec.labelShape
        )
        return linkedMapOf(
            spec.featureInputName to featureTensor,
            spec.labelInputName to labelTensor
        )
    }

    private fun createSession(directory: File): OrtTrainingSession =
        environment.createTrainingSession(
            File(directory, spec.checkpointPath).absolutePath,
            File(directory, spec.trainingModelFile).absolutePath,
            spec.evaluationModelFile?.let { File(directory, it).absolutePath },
            File(directory, spec.optimizerModelFile).absolutePath
        )

    private fun validateSessionInputs() {
        val activeSession = requireSession()
        require(spec.featureInputName in activeSession.trainInputNames) {
            "Training feature input is missing: ${spec.featureInputName}"
        }
        require(spec.labelInputName in activeSession.trainInputNames) {
            "Training label input is missing: ${spec.labelInputName}"
        }
    }

    private fun closeSession() {
        session?.let { current -> runCatching { current.close() } }
        session = null
    }

    private fun requireSession(): OrtTrainingSession =
        requireNotNull(session) { "The FL server has not supplied ONNX training artifacts" }

    private fun firstFloat(value: Any): Float = when (value) {
        is OnnxTensor -> value.floatBuffer.get(0)
        is Number -> value.toFloat()
        else -> throw IllegalStateException("Training loss output is not a float tensor")
    }

    private fun restoreLabelTransform(value: Double): Double = when (spec.labelTransform) {
        null -> value
        "log1p" -> expm1(value)
        else -> throw IllegalStateException("Unsupported label transform: ${spec.labelTransform}")
    }

    private fun unzipSafely(bytes: ByteArray, directory: File) {
        val root = directory.canonicalFile
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val output = File(directory, entry.name).canonicalFile
                require(output.path.startsWith(root.path + File.separator)) {
                    "Unsafe federated artifact path: ${entry.name}"
                }
                if (entry.isDirectory) {
                    output.mkdirs()
                } else {
                    output.parentFile?.mkdirs()
                    output.outputStream().use(zip::copyTo)
                }
                zip.closeEntry()
            }
        }
    }

    private fun sanitize(value: String): String = value.replace(Regex("[^A-Za-z0-9_-]"), "_")
}

private data class GenericTrainingSample(val features: DoubleArray, val label: Double)

private data class GenericTrainingPayload(
    val sequenceLength: Int,
    val featureCount: Int,
    val samples: List<GenericTrainingSample>
) {
    companion object {
        fun fromJson(rawJson: String, spec: FederatedToolSpec): GenericTrainingPayload {
            val root = JSONObject(rawJson)
            require(root.getString("toolId") == spec.toolId) { "Training payload Tool ID mismatch" }
            require(root.getString("taskId") == spec.taskId) { "Training payload task ID mismatch" }
            val sequenceLength = root.getInt("sequenceLength")
            val featureCount = root.getInt("featureCount")
            val array = root.getJSONArray("samples")
            val samples = List(array.length()) { index ->
                val sample = array.getJSONObject(index)
                val values = sample.getJSONArray("features")
                require(values.length() == sequenceLength * featureCount) {
                    "Training sample feature shape mismatch at index $index"
                }
                GenericTrainingSample(
                    features = DoubleArray(values.length()) { valueIndex -> values.getDouble(valueIndex) },
                    label = sample.getDouble("label")
                )
            }
            require(samples.isNotEmpty()) { "Training payload has no samples" }
            return GenericTrainingPayload(sequenceLength, featureCount, samples)
        }
    }
}

private data class TrainingScaler(
    val xMean: DoubleArray,
    val xStd: DoubleArray,
    val yMean: Double,
    val yStd: Double
) {
    companion object {
        fun fromFile(file: File, featureCount: Int): TrainingScaler {
            val root = JSONObject(file.readText())
            val mean = root.getJSONArray("xMean")
            val std = root.getJSONArray("xStd")
            require(mean.length() == featureCount && std.length() == featureCount) {
                "Training scaler feature count mismatch"
            }
            return TrainingScaler(
                xMean = DoubleArray(featureCount) { mean.getDouble(it) },
                xStd = DoubleArray(featureCount) { std.getDouble(it) }.also { values ->
                    require(values.all { it.isFinite() && it > 0.0 }) { "Invalid scaler xStd" }
                },
                yMean = root.getDouble("yMean"),
                yStd = root.getDouble("yStd").also { require(it.isFinite() && it > 0.0) }
            )
        }
    }
}
