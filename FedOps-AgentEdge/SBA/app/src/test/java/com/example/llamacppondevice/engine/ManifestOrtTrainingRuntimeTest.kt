package com.example.llamacppondevice.engine

import com.example.llamacppondevice.federated.flower.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ManifestOrtTrainingRuntimeTest {
    @Test fun oneRuntimeReadsDifferentManifestsAndRejectsParameterIdentityChanges() {
        // Independent vector and image descriptors share the same runtime and provider.
        // Native graph execution remains a device acceptance gate.
        for((count,inputShape) in listOf(2 to listOf(3),6 to listOf(1,2,2))) {
            val root=kotlin.io.path.createTempDirectory().toFile()
            try {
                File(root,"contracts").mkdirs()
                val declaration=JSONObject("""{"schemaVersion":"1.0.0","model":{"format":"fedops.declarative-torch-graph:v1","input":{"shape":[3]}},"runtime":{"ortVersion":"1.19.2"},"training":{"optimizer":"AdamW","loss":"CrossEntropyLoss","batchSize":2,"learningRate":0.001,"optimizerParameters":{"maxGradientNorm":5}}}""")
                declaration.getJSONObject("model").getJSONObject("input").put("shape",JSONArray(inputShape))
                declaration.put("data",JSONObject().put("input",JSONObject().put("shape",JSONArray(inputShape)).put("dtype","float32"))
                    .put("target",JSONObject().put("classes",JSONArray(if(count==2) listOf("a","b") else listOf("zero","one","two"))))
                    .put("preprocessing",JSONArray().put(JSONObject().put("op","identity"))))
                File(root,"contracts/conversion.json").writeText(declaration.toString())
                File(root,"contracts/optimizer_contract.json").writeText("""{"optimizer":"AdamW","maxGradientNorm":5}""")
                val rows=JSONArray();val expected=JSONArray();val full=JSONArray()
                val layout=List(count){FlowerTensorLayout("variable_$it",intArrayOf(it+1))}
                layout.forEachIndexed { index,p ->
                    rows.put(JSONObject().put("index",index).put("sourceName",p.name).put("ortCheckpointName",p.name).put("dtype","float32").put("shape",JSONArray(p.shape.toList())))
                    expected.put(JSONObject().put("name",p.name).put("dtype","float32").put("shape",JSONArray(p.shape.toList())))
                    full.put(JSONObject().put("name",p.name).put("kind","parameter").put("trainable",true).put("aggregate",true))
                }
                File(root,"contracts/training_parameter_mapping.json").writeText(JSONObject().put("modelInput","x").put("targetInput","labels").put("optimizerStatePolicy","reset-per-fit-ins").put("parameters",rows).toString())
                File(root,"contracts/generic_parameter_contract.json").writeText(JSONObject().put("bufferPolicy","reject-for-training").put("buffers",JSONArray()).put("parameters",full).toString())
                val manifest=JSONObject().put("deviceBundle",JSONObject().put("schemaVersion","1.2.0").put("runtime",JSONObject().put("id","onnxruntime-training-cpu").put("version","1.19.2+fedops.1")).put("modelContract",JSONObject().put("parameterSignatureFingerprint",genericParameterFingerprint(layout)).put("parameters",expected)))
                File(root,"installed-manifest.json").writeText(manifest.toString())
                val width=inputShape.fold(1){a,b->a*b}
                val sample=JSONObject().put("values",JSONArray(List(width){it.toFloat()})).put("target",0)
                val dataset=JSONObject().put("schemaVersion","1.0.0").put("dtype","float32").put("shape",JSONArray(inputShape))
                    .put("samples",JSONArray().put(sample).put(sample)).put("trainIndices",JSONArray(listOf(0))).put("evalIndices",JSONArray(listOf(1)))
                val provider=JsonTensorDataProvider(dataset.toString(),declaration)
                assertEquals(width,provider.samples("train").single().values.size)
                val runtime=ManifestOrtTrainingRuntime(root,provider){error("Grant must not be bypassed")}
                val parameters=FlowerParameters(layout.map{FlowerTensor(it.name,it.shape.copyOf(),FloatArray(it.shape[0]))})
                runtime.validate(parameters)
                runtime.parameterLayout[0].shape[0]=999
                runtime.validate(parameters) // External code cannot mutate the internal contract.
                // Mapping and graph inputs must be rejected before any native session can open.
                val mappingFile=File(root,"contracts/training_parameter_mapping.json")
                val originalMapping=mappingFile.readText()
                for(kind in listOf("fractional-index","dtype","input-alias")) {
                    val bad=JSONObject(originalMapping)
                    when(kind) {
                        "fractional-index"->bad.getJSONArray("parameters").getJSONObject(0).put("index",0.5)
                        "dtype"->bad.getJSONArray("parameters").getJSONObject(0).put("dtype","float64")
                        "input-alias"->bad.put("targetInput",bad.getString("modelInput"))
                    }
                    mappingFile.writeText(bad.toString())
                    assertThrows(kind,IllegalArgumentException::class.java){ManifestOrtTrainingRuntime(root,provider){}}
                }
                mappingFile.writeText(originalMapping)
                val classification=JSONObject(declaration.toString()).put("schemaVersion","1.1.0")
                File(root,"contracts/conversion.json").writeText(classification.toString())
                ManifestOrtTrainingRuntime(root,provider){}.validate(parameters)
                val derived=JSONObject(declaration.toString()).put("schemaVersion","1.2.0").put("scope","pre-fl-compatibility")
                derived.getJSONObject("model").put("format","fedops.main-python-derived:v1")
                File(root,"contracts/conversion.json").writeText(derived.toString())
                val derivedRuntime=ManifestOrtTrainingRuntime(root,provider){}
                assertThrows(IllegalArgumentException::class.java){kotlinx.coroutines.runBlocking{derivedRuntime.authorizeExecution()}}
                assertThrows(IllegalArgumentException::class.java){kotlinx.coroutines.runBlocking{derivedRuntime.authorizeMainExecution()}}
                declaration.put("scope","pre-fl-compatibility")
                File(root,"contracts/conversion.json").writeText(declaration.toString())
                val preflightOnly=ManifestOrtTrainingRuntime(root,provider){}
                assertThrows(IllegalArgumentException::class.java){kotlinx.coroutines.runBlocking{preflightOnly.authorizeExecution()}}
                try{runtime.validate(FlowerParameters(parameters.tensors.dropLast(1)));fail("Truncated update accepted")}catch(expectedError:IllegalArgumentException){}
            } finally {root.deleteRecursively()}
        }
    }
}
