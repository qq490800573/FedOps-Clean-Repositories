package com.example.llamacppondevice.federated.inference
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
class InferenceArtifactContractTest {
 private fun manifest(version:String,provider:String,files:String)=JsonParser.parseString("""{"schemaVersion":"$version","runtimeProviderId":"$provider","downloads":[$files]}""").asJsonObject
 @Test fun legacyInferenceRoleIsPreserved() { assertEquals("model.onnx",inferenceArtifactPath(manifest("1.0.0","android-onnx-explicit-parameter-inference","""{"role":"inference","path":"model.onnx"}"""))) }
 @Test fun sourceBoundInferenceRoleIsSupported() { assertEquals("model/graph.onnx",inferenceArtifactPath(manifest("2.0.0","onnxruntime-training-cpu","""{"role":"inference-model","path":"model/graph.onnx"}"""))) }
 @Test fun trainingGraphIsNotAnInferenceFallback() { try { inferenceArtifactPath(manifest("2.0.0","onnxruntime-training-cpu","""{"role":"training-runtime","path":"model/train.onnx"}"""));fail() }catch(_:IllegalArgumentException){} }
 @Test fun ambiguousInferenceGraphsAreRejected() { try { inferenceArtifactPath(manifest("2.0.0","onnxruntime-training-cpu","""{"role":"inference-model","path":"a.onnx"},{"role":"inference-model","path":"b.onnx"}"""));fail() }catch(_:IllegalArgumentException){} }
 @Test fun wrongProviderAndUnsafePathAreRejected() {
  for((provider,path)in listOf("unsupported" to "model.onnx","onnxruntime-training-cpu" to "../model.onnx")) {
   try {inferenceArtifactPath(manifest("2.0.0",provider,"""{"role":"inference-model","path":"$path"}"""));fail()}catch(_:IllegalArgumentException){}
  }
 }
}
