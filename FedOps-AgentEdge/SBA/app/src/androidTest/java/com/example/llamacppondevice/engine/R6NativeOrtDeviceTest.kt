package com.example.llamacppondevice.engine

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtTrainingSession
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.example.llamacppondevice.federated.data.LocalDataProviderClient
import com.example.llamacppondevice.federated.device.SourceDeliveryInstaller
import com.example.llamacppondevice.federated.ecg.EcgTrainingExtractor
import com.example.llamacppondevice.federated.flower.FlowerParameters
import com.example.llamacppondevice.federated.flower.FlowerTensor
import com.example.llamacppondevice.federated.runtime.FitConfig
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.FixMethodOrder
import org.junit.runners.MethodSorters
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Explicit developer device verification only: no Campaign, registration, grant or active pointer. */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class R6NativeOrtDeviceTest {
    @Test fun crossRuntimeOptimizerParity() = runBlocking<Unit> {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        val fixture = JSONObject(instrument.context.assets.open("r6-ort-parity.json").bufferedReader().use { it.readText() })
        val root = File(context.filesDir, "fedops/published-device-releases").walkTopDown()
            .filter { it.name == "installed-manifest.json" }.single {
                JSONObject(it.readText()).getString("artifactSetManifestSha256") == fixture.getString("artifactSetManifestSha256")
            }.parentFile!!
        val contract = EcgOrtContract.load(root)
        val env = OrtEnvironment.getEnvironment()
        val initial = env.createTrainingSession(File(root, "model/checkpoint").path,
            File(root, "model/training_model.onnx").path, File(root, "model/eval_model.onnx").path,
            File(root, "model/optimizer_model.onnx").path).use { active ->
            FlowerParameters(contract.layout.map { spec -> FlowerTensor(spec.name, spec.shape,
                OrtNamedParameters.read(active, spec.name, spec.shape.map(Int::toLong).toLongArray())) })
        }
        val inputs = fixture.getJSONArray("inputs")
        val labels = fixture.getJSONArray("labels")
        val rows = List(inputs.length()) { index ->
            val values = inputs.getJSONArray(index).getJSONArray(0)
            com.example.llamacppondevice.federated.ecg.EcgTrainingRow(List(values.length()) { values.getDouble(it).toFloat() }, labels.getLong(index))
        }
        val payload = com.example.llamacppondevice.federated.ecg.EcgTrainingPayload("ecg", "unit-numeric-probe", "ecg_beat", "1.0",
            "float32", listOf(1, 256), "int64", listOf("N", "S", "V", "F", "Q"), rows.size, rows)
        // Forward parity uses eval mode; training Dropout masks are deliberately not assumed portable.
        val evaluated = GenericOrtFederatedTrainer.evaluateEcg(root, payload, initial, {})
        assertEquals(fixture.getDouble("expectedEvalLoss"), evaluated.loss.toDouble(), 1e-4)
        val referenceRows = fixture.getJSONArray("parameters")
        val referenceUpdated = FlowerParameters(contract.layout.mapIndexed { index, spec ->
            val row = referenceRows.getJSONObject(index)
            require(row.getString("name") == spec.name)
            val values = row.getJSONArray("values")
            FlowerTensor(spec.name, spec.shape, FloatArray(values.length()) { values.getDouble(it).toFloat() })
        })
        val referenceSnapshot = instrument.context.assets.open("r6-reference-optimizer-checkpoint").use { it.readBytes() }
        // Check the independent formula/reader against the fixture actually checked against PyTorch.
        CheckpointOptimizerParity(referenceSnapshot).verifyFirstAdamWStep(initial, referenceUpdated)
        val diagnosticRoot = File(context.filesDir, "fedops/execution-verification").apply { mkdirs() }
        val snapshot = File(diagnosticRoot, "native-unit-optimizer-checkpoint")
        var actualLoss = Double.NaN
        val updated = env.createTrainingSession(File(root, "model/checkpoint").path,
            File(root, "model/training_model.onnx").path, File(root, "model/eval_model.onnx").path,
            File(root, "model/optimizer_model.onnx").path).use { active ->
            initial.tensors.forEach { OrtNamedParameters.write(active, it.name, it.shape.map(Int::toLong).toLongArray(), it.values) }
            active.saveCheckpoint(File(diagnosticRoot, "native-fresh-optimizer-checkpoint").toPath(), true)
            CheckpointOptimizerParity(File(diagnosticRoot, "native-fresh-optimizer-checkpoint").readBytes()).requireFresh()
            active.setLearningRate(0.001f)
            val input = FloatArray(rows.size * 256) { rows[it / 256].features[it % 256] }
            val labelName = active.trainInputNames.single { it != contract.featureName }
            ai.onnxruntime.OnnxTensor.createTensor(env, java.nio.FloatBuffer.wrap(input), longArrayOf(rows.size.toLong(), 1, 256)).use { x ->
                ai.onnxruntime.OnnxTensor.createTensor(env, java.nio.LongBuffer.wrap(LongArray(rows.size) { rows[it].label }), longArrayOf(rows.size.toLong())).use { y ->
                    active.trainStep(linkedMapOf(contract.featureName to x, labelName to y)).use { result ->
                        actualLoss = (result.get(0) as ai.onnxruntime.OnnxTensor).floatBuffer.get(0).toDouble()
                        check(actualLoss.isFinite())
                    }
                    active.optimizerStep(); active.lazyResetGrad()
                }
            }
            active.saveCheckpoint(snapshot.toPath(), true)
            FlowerParameters(contract.layout.map { spec -> FlowerTensor(spec.name, spec.shape,
                OrtNamedParameters.read(active, spec.name, spec.shape.map(Int::toLong).toLongArray())) })
        }
        val maxError = CheckpointOptimizerParity(snapshot.readBytes()).verifyFirstAdamWStep(initial, updated)
        val runId = checkNotNull(InstrumentationRegistry.getArguments().getString("verificationRunId"))
        val proof = JSONObject().put("verificationRunId", runId).put("artifactSetManifestSha256", fixture.getString("artifactSetManifestSha256"))
            .put("scope", "deterministic-unit-probe-not-ecg-training-data").put("maxAbsError", maxError)
            .put("optimizerReferenceMaxAbsError", fixture.getDouble("optimizerReferenceMaxAbsError"))
            .put("nativeTrainLoss", actualLoss).put("evalLoss", evaluated.loss.toDouble())
            .put("method", "same-device-moments; formula cross-checked against actual ORT/PyTorch reference")
        File(context.filesDir, "fedops/execution-verification").mkdirs()
        File(context.filesDir, "fedops/execution-verification/native-optimizer-parity.json").writeText(proof.toString(2))
        android.util.Log.i("R6NativeOrtDeviceTest", "NATIVE_OPTIMIZER_PARITY maxAbsError=$maxError (unit probe only)")
    }
    private fun digest(p: FlowerParameters): String {
        val d = MessageDigest.getInstance("SHA-256")
        p.tensors.forEach { tensor ->
            d.update(tensor.name.toByteArray(Charsets.UTF_8))
            val b = ByteBuffer.allocate(tensor.values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            tensor.values.forEach { b.putFloat(it) };d.update(b.array())
        }
        return d.digest().joinToString("") { "%02x".format(it) }
    }
    @Test fun installedR6NamedRoundtripAndRealEcgTraining() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val files = File(context.filesDir, "fedops/published-device-releases").walkTopDown()
            .filter { it.name == "installed-manifest.json" }.toList()
        val manifestFile = files.single {
            JSONObject(it.readText()).getString("releaseId") == "release-5a5c7e06-95db-4bfb-8528-d0ebac943d74"
        }
        val root = manifestFile.parentFile!!
        val manifest = JSONObject(manifestFile.readText())
        assertFalse(manifest.getBoolean("executionAuthorized"))
        SourceDeliveryInstaller.verify(root, JsonParser.parseString(manifestFile.readText()).asJsonObject)
        val contract = EcgOrtContract.load(root)
        val env = OrtEnvironment.getEnvironment()
        assertTrue(env.isTrainingEnabled)
        val initial = env.createTrainingSession(File(root, "model/checkpoint").path,
            File(root, "model/training_model.onnx").path, File(root, "model/eval_model.onnx").path,
            File(root, "model/optimizer_model.onnx").path).use { active ->
            val parameters = FlowerParameters(contract.layout.map { spec ->
                FlowerTensor(spec.name, spec.shape, OrtNamedParameters.read(active, spec.name, spec.shape.map(Int::toLong).toLongArray()))
            })
            parameters.tensors.forEach { tensor ->
                val shape = tensor.shape.map(Int::toLong).toLongArray()
                OrtNamedParameters.write(active, tensor.name, shape, tensor.values)
                assertArrayEquals(tensor.values, OrtNamedParameters.read(active, tensor.name, shape), 0f)
            }
            assertThrows(IllegalStateException::class.java) { OrtNamedParameters.read(active, "missing", longArrayOf(1)) }
            assertThrows(IllegalStateException::class.java) { OrtNamedParameters.read(active, parameters.tensors[0].name, longArrayOf(1)) }
            val first = parameters.tensors[0]
            assertThrows(IllegalStateException::class.java) { OrtNamedParameters.write(active, first.name,
                first.shape.map(Int::toLong).toLongArray(), first.values.copyOf().also { it[0] = Float.NaN }) }
            parameters
        }
        val instrument = InstrumentationRegistry.getInstrumentation()
        instrument.runOnMainSync {
            context.startActivity(android.content.Intent(context, com.example.llamacppondevice.MainActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        instrument.waitForIdleSync()
        val component = android.content.ComponentName("com.example.healthcollector", "com.example.healthcollector.fedops.LocalDatasetProviderService")
        val service = context.packageManager.getServiceInfo(component, 0)
        android.util.Log.i("R6NativeOrtDeviceTest", "PROVIDER caller=${context.packageName} uid=${android.os.Process.myUid()} enabled=${service.enabled} exported=${service.exported}")
        val datasetUri = withTimeout(30000) { LocalDataProviderClient(context).prepareDataset(
            """{"dataType":"ecg_beat","schemaVersion":"1.0","maxSamples":32}""") }
        val payload = withTimeout(30000) { EcgTrainingExtractor(context).extract(Uri.parse(datasetUri)) }
        val log = StringBuilder("device-verification-only; source=HealthCollector local ECG; no Campaign\n")
        val callback: (String) -> Unit = { log.append(it).append('\n'); android.util.Log.i("R6NativeOrtDeviceTest", it) }
        OrtTrainingSession.setSeed(1701)
        val first = GenericOrtFederatedTrainer.fitEcg(root, payload, initial, FitConfig(1, 32, 0.001f), {}, callback)
        assertEquals(payload.sampleCount, first.numExamples)
        assertNotEquals(digest(initial), digest(first.parameters))
        OrtTrainingSession.setSeed(1701)
        val repeated = GenericOrtFederatedTrainer.fitEcg(root, payload, initial, FitConfig(1, 32, 0.001f), {}, callback)
        // Fresh checkpoint policy is asserted from the saved pre-step optimizer state above.
        // Different training Dropout masks must not be hidden by requiring identical updates.
        assertNotEquals(digest(initial), digest(repeated.parameters))
        assertEquals(payload.sampleCount, repeated.numExamples)
        val second = GenericOrtFederatedTrainer.fitEcg(root, payload, first.parameters, FitConfig(1, 32, 0.001f), {}, callback)
        assertNotEquals(digest(first.parameters), digest(second.parameters))
        val evidenceDirectory = File(context.filesDir, "fedops/execution-verification/${System.currentTimeMillis()}").apply { mkdirs() }
        File(evidenceDirectory, "native-training.log").writeText(log.toString())
        val parity = JSONObject(File(context.filesDir, "fedops/execution-verification/native-optimizer-parity.json").readText())
        check(parity.getString("verificationRunId") == InstrumentationRegistry.getArguments().getString("verificationRunId"))
        check(parity.getString("artifactSetManifestSha256") == manifest.getString("artifactSetManifestSha256"))
        // Unit-probe numeric parity and the separate real local ECG steps both actually passed.
        val evidence = JSONObject().put("schemaVersion", "1.0.0").put("runtimeProfile", manifest.getJSONObject("runtimeProfile"))
            .put("checks", JSONObject().put("parameterRoundtrip", true).put("forwardBackward", true)
                .put("optimizerStep", true).put("nonzeroUpdate", true).put("optimizerParity", true))
            .put("tensorCount", 14).put("numExamples", first.numExamples).put("loss", first.loss.toDouble())
            .put("inputParametersSha256", digest(initial)).put("updatedParametersSha256", digest(first.parameters))
            .put("mappingSha256", MessageDigest.getInstance("SHA-256").digest(File(root, "contracts/training_parameter_mapping.json").readBytes()).joinToString("") { "%02x".format(it) })
            .put("logSha256", MessageDigest.getInstance("SHA-256").digest(log.toString().toByteArray()).joinToString("") { "%02x".format(it) })
        File(evidenceDirectory, "verification.json").writeText(JSONObject().put("manifestSha256", manifest.getString("manifestSha256"))
            .put("evidence", evidence).put("nextRoundInputSha256", digest(first.parameters)).put("secondUpdateSha256", digest(second.parameters)).toString(2))
        File(evidenceDirectory, "native-optimizer-parity.json").writeText(parity.toString(2))
        android.util.Log.i("R6NativeOrtDeviceTest", "VERIFICATION_SAVED ${evidenceDirectory.path}; execution NOT granted")
    }
}
