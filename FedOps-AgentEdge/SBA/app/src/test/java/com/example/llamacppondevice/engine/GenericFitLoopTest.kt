package com.example.llamacppondevice.engine
import com.example.llamacppondevice.federated.runtime.FitConfig
import kotlinx.coroutines.*
import org.json.*
import org.junit.Assert.*
import org.junit.Test

class GenericFitLoopTest {
 private fun provider(shape:List<Int>):GenericTensorDataProvider {
  val width=shape.fold(1){a,b->a*b}
  val contract=JSONObject().put("model",JSONObject().put("input",JSONObject().put("shape",JSONArray(shape))))
   .put("data",JSONObject().put("input",JSONObject().put("shape",JSONArray(shape)).put("dtype","float32"))
    .put("target",JSONObject().put("classes",JSONArray(listOf("a","b")))).put("preprocessing",JSONArray()))
  val samples=JSONArray();repeat(4){samples.put(JSONObject().put("values",JSONArray(List(width){it.toFloat()})).put("target",it%2))}
  return JsonTensorDataProvider(JSONObject().put("schemaVersion","1.0.0").put("dtype","float32").put("shape",JSONArray(shape)).put("samples",samples)
   .put("trainIndices",JSONArray(listOf(0,1,2))).put("evalIndices",JSONArray(listOf(3))).toString(),contract)
 }
 @Test fun independentVectorAndImageContractsKeepUniqueSampleCountsAcrossEpochs()=runBlocking {
  for(shape in listOf(listOf(3),listOf(1,2,2))) {
   for(mean in listOf(false,true)) {
    val sizes=mutableListOf<Int>();var grants=0
    val result=runGenericFitBatches(provider(shape),FitConfig(2,2),mean,{grants++}) {batch->sizes.add(batch.size);if(batch.size==2)2f else 4f}
    assertEquals(listOf(2,1,2,1),sizes);assertEquals(3,result.numExamples);assertEquals(6,result.examplesProcessed)
    assertEquals(4,result.batches);assertEquals(5,grants);assertEquals(if(mean)3f else 8f/3,result.loss,0.00001f)
   }
  }
 }
 @Test fun cancellationAndRevocationCannotProduceAResult()=runBlocking {
  for(mode in listOf("cancel","revoke","nonfinite")) {
   var active=true;var calls=0;var rejected=false
   try {runGenericFitBatches(provider(listOf(3)),FitConfig(2,2),false,{check(active)}) {
    calls++;when(mode){"cancel"->throw CancellationException("fixture cancelled");"revoke"->active=false};if(mode=="nonfinite")Float.NaN else 1f
   }}catch(expected:Exception){rejected=true}
   assertTrue(mode,rejected);assertEquals(1,calls)
  }
 }
 @Test fun providerCannotChangeSampleCountOrEmitEmptyTraining()=runBlocking {
  val p=object:GenericTensorDataProvider{override fun samples(split:String)=listOf(GenericTensorSample(floatArrayOf(1f),0));override fun trainingEpoch()=emptyList<GenericTensorSample>()}
  var calls=0;var rejected=false
  try{runGenericFitBatches(p,FitConfig(),false,{}){calls++;1f}}catch(expected:IllegalArgumentException){rejected=true}
  assertTrue(rejected);assertEquals(0,calls)
 }
 @Test fun dimensionsAndSplitIndicesAreNotSilentlyTruncated() {
  for(raw in listOf("[1.5,2]","[0]","[2147483647,2147483647,2]"))
   assertThrows(IllegalArgumentException::class.java){checkedTensorShape(JSONArray(raw))}
  assertEquals(1,checkedElementCount(intArrayOf()))
 }
}
