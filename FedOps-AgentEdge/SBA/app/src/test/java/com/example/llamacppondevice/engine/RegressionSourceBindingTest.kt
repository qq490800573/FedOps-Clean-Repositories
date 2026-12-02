package com.example.llamacppondevice.engine

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

internal fun regressionDeclaration(inputShape: List<Int>, targetShape: List<Int>): JSONObject {
    val input=JSONObject().put("name","features").put("dtype","float32").put("shape",JSONArray(inputShape))
    val output=JSONObject().put("name","prediction").put("dtype","float32").put("shape",JSONArray(targetShape))
    val evaluation=JSONObject("""{"schemaVersion":"1.0.0","sourcePath":"federated_task/local_training/training.py","sourceSha256":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb","functionSha256":"cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc","policy":"tensor-error-tolerance-v1","denominator":"examples","primaryMetric":"accuracy","additionalMetrics":["mae","rmse"],"absoluteTolerance":0.25,"relativeTolerance":0.05}""")
    return JSONObject().put("schemaVersion","1.2.0")
        .put("model",JSONObject().put("format","fedops.declarative-torch-graph:v1")
            .put("input",input).put("output",output))
        .put("data",JSONObject().put("input",JSONObject(input.toString()))
            .put("target",JSONObject(output.toString()).put("semantic","continuous"))
            .put("inputStage","source-preprocessed-tensor").put("preprocessing",JSONArray())
            .put("sourcePreprocessing",JSONObject().put("path","federated_task/local_training/data_preparation.py").put("sha256","a".repeat(64)))
            .put("sourceFeatures",JSONArray().put(JSONObject().put("name","sensor_vector").put("shape",JSONArray(inputShape))))
            .put("batching",JSONObject("""{"order":"torch-dataloader-v1","dropLast":false,"seed":42}"""))
            .put("split",JSONObject("""{"policy":"torch-random-split-v1","generatorSharing":"split-and-training","evalPartition":"validation","minimumPartitionSize":1,"validationFraction":0.2,"testFraction":0.2,"seed":42}""")))
        .put("training",JSONObject("""{"loss":"MSELoss","lossReduction":"mean","optimizer":"Adam","learningRate":0.001,"epochs":1,"batchSize":2,"optimizerParameters":{"weightDecay":0,"epsilon":0.00000001,"betas":[0.9,0.999],"maxGradientNorm":null}}""").put("evaluationContract",evaluation))
        .put("runtime",JSONObject().put("ortVersion","1.19.2"))
}

internal fun regressionPayload(c: JSONObject): JSONObject {
    val shape=c.getJSONObject("data").getJSONObject("input").getJSONArray("shape")
    val width=checkedElementCount(checkedTensorShape(shape))
    val target=c.getJSONObject("data").getJSONObject("target").getJSONArray("shape")
    val targetWidth=checkedElementCount(checkedTensorShape(target))
    val rows=JSONArray()
    repeat(10) { i ->
        rows.put(JSONObject().put("values",JSONArray(List(width) { j -> (i+j)/10.0 }))
            .put("target",JSONArray(List(targetWidth) { j -> (i-j)/20.0 })))
    }
    return JSONObject().put("schemaVersion","1.0.0").put("dtype","float32").put("shape",shape)
        .put("samples",rows).put("dataBinding",genericRegressionDataBinding(c))
}

class RegressionSourceBindingTest {
    @Test fun distinctTensorModelsUseTheSameStageAndSamplingContract() {
        for((input,target) in listOf(listOf(3) to listOf(1),listOf(2,2) to listOf(2))) {
            val c=regressionDeclaration(input,target)
            val data=JsonTensorDataProvider(regressionPayload(c).toString(),c)
            data.requireContract(c)
            assertEquals(6,data.samples("train").size)
            assertEquals(2,data.samples("eval").size)
            assertEquals(2,data.samples("test").size)
            assertEquals(input.reduce(Int::times),data.samples("train").first().values.size)
            assertEquals(target.reduce(Int::times),data.samples("train").first().continuousTarget!!.size)
            c.getJSONObject("data").getJSONObject("sourcePreprocessing").put("sha256","d".repeat(64))
            assertThrows(IllegalArgumentException::class.java) { data.requireContract(c) }
        }
    }

    @Test fun missingWrongStageOrderAndPreprocessingIdentityReject() {
        val c=regressionDeclaration(listOf(3),listOf(1))
        for(key in listOf("schemaVersion","stage","sourcePreprocessingPath","sourcePreprocessingSha256","featureOrder","inputShape","inputDtype","targetShape","targetDtype")) {
            val raw=regressionPayload(c)
            raw.getJSONObject("dataBinding").put(key,"changed")
            assertThrows(key,IllegalArgumentException::class.java) { JsonTensorDataProvider(raw.toString(),c) }
        }
        val missing=regressionPayload(c).apply { remove("dataBinding") }
        assertThrows(IllegalArgumentException::class.java) { JsonTensorDataProvider(missing.toString(),c) }
        val wrongShape=regressionPayload(c)
        wrongShape.getJSONArray("samples").getJSONObject(0).put("target",JSONArray(listOf(1,2)))
        assertThrows(IllegalArgumentException::class.java) { JsonTensorDataProvider(wrongShape.toString(),c) }
        val rawSource=JSONObject(c.toString())
        rawSource.getJSONObject("data").put("inputStage","raw")
        assertThrows(IllegalArgumentException::class.java) { genericRegressionDataBinding(rawSource) }
        val duplicate=JSONObject(c.toString())
        duplicate.getJSONObject("data").getJSONArray("sourceFeatures").put(
            duplicate.getJSONObject("data").getJSONArray("sourceFeatures").getJSONObject(0))
        assertThrows(IllegalArgumentException::class.java) { genericRegressionDataBinding(duplicate) }
    }

    @Test fun unverifiedAndroidAbiCannotBeEnabledByValidDeclaration() {
        assertEquals("2.2.0",com.example.llamacppondevice.BuildConfig.FEDOPS_ANDROID_RUNTIME_ABI)
        val root=Files.createTempDirectory("h11-abi-gate").toFile()
        try {
            val c=regressionDeclaration(listOf(3),listOf(1))
            File(root,"contracts").mkdirs()
            File(root,"contracts/conversion.json").writeText(c.toString())
            File(root,"contracts/training_parameter_mapping.json").writeText("""{"modelInput":"features","targetInput":"target"}""")
            File(root,"installed-manifest.json").writeText("""{"deviceBundle":{"schemaVersion":"1.2.0","runtime":{"id":"onnxruntime-training-cpu","version":"1.19.2+fedops.1"},"modelContract":{"parameters":[]}}}""")
            val provider=JsonTensorDataProvider(regressionPayload(c).toString(),c)
            val failure=assertThrows(IllegalArgumentException::class.java) { ManifestOrtTrainingRuntime(root,provider) {} }
            assertEquals("ANDROID_REGRESSION_ABI_REQUIRED",failure.message)
        } finally {root.deleteRecursively()}
    }

    @Test fun completeBundleMetadataAndOptimizerMustMatchPublishedSource() {
        for((inputShape,targetShape) in listOf(listOf(3) to listOf(1),listOf(2,2) to listOf(2))) {
            val root=Files.createTempDirectory("h11-regression-contract").toFile()
            try {
                val c=regressionDeclaration(inputShape,targetShape)
                val source=JSONObject("""{"taskId":"task-fixture","releaseId":"release-fixture","revision":1,"modelVersionId":"model-fixture","checkpointSha256":"1111111111111111111111111111111111111111111111111111111111111111","sourceIdentityDigest":"2222222222222222222222222222222222222222222222222222222222222222","sourceInventoryDigest":"3333333333333333333333333333333333333333333333333333333333333333","parameterSignatureFingerprint":"4444444444444444444444444444444444444444444444444444444444444444"}""")
                val bundle=JSONObject().put("provenance",JSONObject().put("source",source)).put("files",JSONArray())
                val mapping=JSONObject("""{"modelInput":"features","modelOutput":"prediction","targetInput":"target","order":"source-parameter-signature","optimizerStatePolicy":"reset-per-fit-ins"}""")
                val optimizer=JSONObject("""{"optimizer":"Adam","loss":"MSELoss","reduction":"mean","lowering":"Adam-zero-decay-exact","adamMode":"pytorch","parameterScope":"all-trainable","optimizerStatePolicy":"reset-per-fit-ins","learningRate":0.001,"weightDecay":0,"epsilon":0.00000001,"betas":[0.9,0.999],"maxGradientNorm":null}""")
                val input=JSONObject(c.toString()).put("source",JSONObject(source.toString()))
                fun write(path: String, value: JSONObject) {
                    val file=File(root,path);file.parentFile!!.mkdirs();file.writeText(value.toString())
                    val files=bundle.getJSONArray("files")
                    val digest=MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
                    val found=(0 until files.length()).map { files.getJSONObject(it) }.find { it.getString("path")==path }
                    val entry=found ?: JSONObject().put("path",path).also { files.put(it) }
                    entry.put("size",file.length()).put("sha256",digest)
                }
                write("contracts/conversion.json",c)
                write("contracts/conversion_input.json",input)
                write("contracts/training_parameter_mapping.json",mapping)
                write("contracts/optimizer_contract.json",optimizer)
                validateGenericRegressionArtifacts(root,c,bundle,mapping)
                for(key in listOf("taskId","releaseId","revision","modelVersionId","checkpointSha256","sourceIdentityDigest","sourceInventoryDigest","parameterSignatureFingerprint")) {
                    val bad=JSONObject(input.toString())
                    bad.getJSONObject("source").put(key,"wrong")
                    write("contracts/conversion_input.json",bad)
                    assertThrows(key,IllegalArgumentException::class.java) { validateGenericRegressionArtifacts(root,c,bundle,mapping) }
                }
                write("contracts/conversion_input.json",input)
                for((key,value) in listOf("epsilon" to 0.01,"learningRate" to 0.1,"weightDecay" to 0.1,"reduction" to "sum")) {
                    val bad=JSONObject(optimizer.toString()).put(key,value)
                    write("contracts/optimizer_contract.json",bad)
                    assertThrows(key,IllegalArgumentException::class.java) { validateGenericRegressionArtifacts(root,c,bundle,mapping) }
                }
                write("contracts/optimizer_contract.json",optimizer)
                File(root,"contracts/conversion.json").appendText(" ")
                assertThrows(IllegalArgumentException::class.java) { validateGenericRegressionArtifacts(root,c,bundle,mapping) }
            } finally { root.deleteRecursively() }
        }
    }
}
