package com.example.llamacppondevice.engine

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.security.MessageDigest

/** Read-only Source files, private checkpoint session, no FL join or server request.
 * A PASS proves only the tested device's native ORT single-step capability.
 * It DOES NOT grant execution authorization or certify a Published FL Artifact.
 */
class MnistMainDerivedNativeFitProbeTest {
    @Test fun exactInstalledMnistOneStep() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val expectedRelease = args.getString("p33ReleaseId").orEmpty()
        val expectedArtifact = args.getString("p33ArtifactSetId").orEmpty()
        val expectedFingerprint = args.getString("p33ParameterFingerprint").orEmpty()
        require(expectedRelease.isNotBlank() && expectedArtifact.isNotBlank() &&
            Regex("[0-9a-f]{64}").matches(expectedFingerprint)) {
            "RELEASE_ARTIFACT_AND_SOURCE_FINGERPRINT_REQUIRED"
        }
        val context = instrumentation.targetContext
        val manifests = File(context.filesDir, "fedops/published-device-releases")
            .walkTopDown().filter { it.isFile && it.name == "installed-manifest.json" }
            .filter {
                val m = runCatching { JSONObject(it.readText()) }.getOrNull()
                m?.optString("releaseId") == expectedRelease &&
                    m.optString("artifactSetId") == expectedArtifact
            }.take(2).toList()
        require(manifests.size == 1) { "EXACT_INSTALLED_RELEASE_ARTIFACT_NOT_FOUND" }
        val manifestFile = manifests.single()
        val root = manifestFile.parentFile!!
        val installed = JSONObject(manifestFile.readText())
        val declaration = JSONObject(File(root, "contracts/conversion.json").readText())
        require(declaration.getJSONObject("model").getString("format") == "fedops.main-python-derived:v1") {
            "NOT_MAIN_DERIVED_ARTIFACT"
        }
        require(declaration.getJSONObject("training").getString("loss") == "CrossEntropyLoss") {
            "NOT_CLASSIFICATION_MNIST"
        }
        // The production Fit gate is deliberately NOT modified by this diagnostic.
        require(declaration.getString("scope") == "pre-fl-compatibility") {
            "EXPECTED_PRE_FL_DIAGNOSTIC_ONLY"
        }
        val mapping = JSONObject(File(root, "contracts/training_parameter_mapping.json").readText())
        val modelContract = installed.getJSONObject("deviceBundle").getJSONObject("modelContract")
        require(modelContract.getString("parameterSignatureFingerprint") == expectedFingerprint) {
            "INSTALLED_SOURCE_PARAMETER_FINGERPRINT_MISMATCH"
        }
        val serverProof = JSONObject(File(root, "contracts/server_verification.json").readText())
        require(serverProof.getString("scope") == "server-training" &&
            serverProof.getString("parameterSignatureFingerprint") == expectedFingerprint &&
            !serverProof.getBoolean("deviceTrainingVerified")) {
            "SERVER_PROOF_SCOPE_OR_SOURCE_MISMATCH"
        }
        val sourceSpecs = modelContract.getJSONArray("parameters")
        val rows = mapping.getJSONArray("parameters")
        require(rows.length() == sourceSpecs.length() && rows.length() == 8) {
            "MNIST_PARAMETER_COUNT_MISMATCH"
        }
        val shape = declaration.getJSONObject("model").getJSONObject("input").getJSONArray("shape")
        val inputShape = LongArray(shape.length()) { i -> shape.getLong(i) }
        require(inputShape.contentEquals(longArrayOf(1L, 28L, 28L))) {
            "MNIST_INPUT_LAYOUT_CHANGED: review before probing"
        }
        data class TensorRef(val name: String, val dims: LongArray)
        val spec = List(rows.length()) { i ->
            val entry = rows.getJSONObject(i)
            val source = sourceSpecs.getJSONObject(i)
            val name = source.getString("name")
            require(entry.getInt("index") == i && entry.getString("sourceName") == name &&
                entry.getString("ortCheckpointName") == name && entry.getString("dtype") == "float32") {
                "TRAINING_MAPPING_SOURCE_MISMATCH"
            }
            val dimensions = source.getJSONArray("shape")
            require(dimensions.toString() == entry.getJSONArray("shape").toString()) {
                "TRAINING_MAPPING_SHAPE_MISMATCH"
            }
            TensorRef(name, LongArray(dimensions.length()) { j -> dimensions.getLong(j) })
        }
        val env = OrtEnvironment.getEnvironment()
        assertTrue("ORT_TRAINING_API_UNAVAILABLE", env.isTrainingEnabled)
        fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
            .digest(bytes).joinToString("") { "%02x".format(it) }
        fun parameters(session: ai.onnxruntime.OrtTrainingSession): List<FloatArray> =
            spec.map { OrtNamedParameters.read(session, it.name, it.dims) }
        fun digestParameters(params: List<FloatArray>): String {
            val d = MessageDigest.getInstance("SHA-256")
            spec.zip(params).forEach { (s, p) ->
                d.update(s.name.toByteArray(Charsets.UTF_8))
                val buffer = java.nio.ByteBuffer.allocate(p.size * 4)
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN)
                p.forEach { value -> buffer.putFloat(value) }
                d.update(buffer.array())
            }
            return d.digest().joinToString("") { "%02x".format(it) }
        }
        val training = declaration.getJSONObject("training")
        val learningRate = training.getDouble("learningRate").toFloat()
        require(learningRate.isFinite() && learningRate > 0f)
        val checkpoint = File(root, "model/checkpoint")
        require(checkpoint.isFile && checkpoint.length() > 0) { "TRAINING_CHECKPOINT_MISSING" }
        val inputName = mapping.getString("modelInput")
        val targetName = mapping.getString("targetInput")
        val featureCount = 28 * 28
        val batchSize = 2
        val samples = FloatArray(batchSize * featureCount) { idx ->
            ((idx % 113) - 56).toFloat() / 200f
        }
        val labels = longArrayOf(0L, 1L)
        lateinit var inputHash: String
        lateinit var outputHash: String
        var loss = Float.NaN
        env.createTrainingSession(
            checkpoint.path,
            File(root, "model/training_model.onnx").path,
            File(root, "model/eval_model.onnx").path,
            File(root, "model/optimizer_model.onnx").path
        ).use { session ->
            require(session.trainInputNames == setOf(inputName, targetName)) {
                "ORT_TRAIN_INPUT_MAPPING_MISMATCH"
            }
            val initial = parameters(session)
            require(initial.all { values -> values.all(Float::isFinite) })
            inputHash = digestParameters(initial)
            // Native one-step probe deliberately uses a private session.
            session.setLearningRate(learningRate)
            OnnxTensor.createTensor(
                env, FloatBuffer.wrap(samples), longArrayOf(batchSize.toLong(), 1, 28, 28)
            ).use { features ->
                OnnxTensor.createTensor(env, LongBuffer.wrap(labels), longArrayOf(batchSize.toLong())).use { target ->
                    session.trainStep(linkedMapOf(inputName to features, targetName to target)).use { result ->
                        val scalar = result.get(0) as OnnxTensor
                        require(scalar.info.type == OnnxJavaType.FLOAT)
                        loss = scalar.floatBuffer.get(0)
                        require(loss.isFinite() && loss >= 0f) { "NATIVE_LOSS_INVALID" }
                    }
                    session.optimizerStep()
                    session.lazyResetGrad()
                }
            }
            val updated = parameters(session)
            require(updated.all { values -> values.all(Float::isFinite) })
            outputHash = digestParameters(updated)
            require(inputHash != outputHash) { "NATIVE_TRAIN_STEP_NO_PARAMETER_UPDATE" }
        }
        val rootEvidence = File(context.filesDir, "fedops/execution-verification")
        require(rootEvidence.isDirectory || rootEvidence.mkdirs())
        val report = JSONObject()
            .put("schemaVersion", "1.0.0")
            .put("scope", "device-native-ort-single-step-diagnostic")
            .put("publicationAllowed", false)
            .put("deviceFlCertified", false)
            .put("campaignAccessGranted", false)
            .put("releaseId", expectedRelease)
            .put("artifactSetId", expectedArtifact)
            .put("parameterSignatureFingerprint", expectedFingerprint)
            .put("serverVerificationDigest", serverProof.getString("verificationDigest"))
            .put("artifactSetManifestSha256", installed.optString("artifactSetManifestSha256"))
            .put("mappingSha256", sha(File(root, "contracts/training_parameter_mapping.json").readBytes()))
            .put("parameterCount", spec.size)
            .put("sampleCount", batchSize)
            .put("nativeTrainingLoss", loss.toDouble())
            .put("initialParametersSha256", inputHash)
            .put("updatedParametersSha256", outputHash)
            .put("parameterUpdateNonzero", true)
        File(rootEvidence, "p33-r8m-mnist-native-probe.json").writeText(report.toString(2))
        android.util.Log.i("P33R8M", "NATIVE_ORT_MNIST_ONE_STEP=PASS release/artifact exact match")
    }
}
