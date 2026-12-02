package com.example.llamacppondevice.engine
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import com.example.llamacppondevice.federated.runtime.measuredRuntimeMetrics

class GenericRegressionAbiTest {
 private fun contract()=JSONObject("""{"schemaVersion":"1.2.0","model":{"format":"fedops.declarative-torch-graph:v1","output":{"shape":[2]}},"data":{"target":{"semantic":"continuous","dtype":"float32","shape":[2]}},"training":{"loss":"MSELoss","lossReduction":"mean","evaluationContract":{"schemaVersion":"1.0.0","sourcePath":"federated_task/local_training/training.py","sourceSha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","functionSha256":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb","policy":"tensor-error-tolerance-v1","denominator":"examples","primaryMetric":"accuracy","additionalMetrics":["mae","rmse"],"absoluteTolerance":0.5,"relativeTolerance":0.1}}}""")
 @Test fun sourceTolerancesAndAdditionalMetricsAreMeasured() {
  val c=contract();assertTrue(isGenericRegressionDeclaration(c));val e=validateGenericRegressionEvaluation(c)
  val m=RegressionEvaluationAccumulator(e);m.add(floatArrayOf(2f,12f),floatArrayOf(1f,10f))
  val v=m.result();assertEquals(5.0,v.getValue("mse"),1e-6);assertEquals(3.0,v.getValue("mae"),1e-6);assertEquals(0.0,v.getValue("accuracy"),1e-6)
  assertEquals(kotlin.math.sqrt(5.0),v.getValue("rmse"),1e-6)
  e.put("absoluteTolerance",2);val n=RegressionEvaluationAccumulator(e);n.add(floatArrayOf(2f,12f),floatArrayOf(1f,10f));assertEquals(2.0,n.result().getValue("accuracy"),0.0) // Source denominator is examples, not target elements.
 }
 @Test fun actualSourceOracleMatchesSbaEvaluator() {
  val f=java.io.File(requireNotNull(System.getProperty("h9.contractFixture") ?: System.getenv("FEDOPS_H9_ORACLE")){"A verified Source Oracle is required"})
  val oracle=JSONObject(f.readText());val e=oracle.getJSONObject("contract");val a=RegressionEvaluationAccumulator(e)
  val x=oracle.getJSONArray("prediction");val y=oracle.getJSONArray("target")
  for(i in 0 until x.length()) {
   val p=x.getJSONArray(i);val t=y.getJSONArray(i)
   a.add(FloatArray(p.length()){p.getDouble(it).toFloat()},FloatArray(t.length()){t.getDouble(it).toFloat()})
  }
  val expected=oracle.getJSONObject("expected");a.result().forEach{(k,v)->assertEquals(k,expected.getDouble(k),v,1e-5)}
 }
 @Test fun continuousTargetsNeedNoClassesAndRejectWrongShape() {
  val c=contract();c.put("schemaVersion","1.0.0")
  c.getJSONObject("model").put("input",JSONObject("{\"shape\":[3]}"))
  c.getJSONObject("data").put("input",JSONObject("{\"dtype\":\"float32\",\"shape\":[3]}"))
   .put("preprocessing",org.json.JSONArray())
  val d=JSONObject("""{"schemaVersion":"1.0.0","dtype":"float32","shape":[3],"samples":[{"values":[1,2,3],"target":[0.25,1.25]},{"values":[4,5,6],"target":[2.5,3.5]}],"trainIndices":[0],"evalIndices":[1]}""")
  val provider=JsonTensorDataProvider(d.toString(),c);assertArrayEquals(floatArrayOf(.25f,1.25f),provider.samples("train").single().continuousTarget,0f)
  d.getJSONArray("samples").getJSONObject(0).put("target",org.json.JSONArray(listOf(1)))
  assertThrows(IllegalArgumentException::class.java){JsonTensorDataProvider(d.toString(),c)}
 }
 @Test fun classificationAndPreFlRoutingBoundariesRemainSeparate() {
  val c=contract();c.put("schemaVersion","1.1.0");assertFalse(isGenericRegressionDeclaration(c))
  c.put("schemaVersion","1.2.0");c.put("scope","pre-fl-compatibility");assertFalse(isGenericRegressionDeclaration(c))
 }
 @Test fun wrongTargetAndUnprovenMetricsAreRejected() {
  val c=contract();c.getJSONObject("data").getJSONObject("target").put("classes",org.json.JSONArray())
  assertThrows(IllegalArgumentException::class.java){validateGenericRegressionEvaluation(c)}
  val d=contract();d.getJSONObject("training").getJSONObject("evaluationContract").put("absoluteTolerance",-1)
  assertThrows(IllegalArgumentException::class.java){validateGenericRegressionEvaluation(d)}
  assertThrows(IllegalArgumentException::class.java){RegressionEvaluationAccumulator(validateGenericRegressionEvaluation(contract())).add(floatArrayOf(1f),floatArrayOf(1f,2f))}
 }
 @Test fun actualFlowerProtobufRoundtripKeepsMeasuredMetrics() {
  val metrics=measuredRuntimeMetrics(.75f,"accuracy",mapOf("mae" to 2.0,"rmse" to 3.0))
  val scalars=metrics.mapValues{(_,v)->com.example.llamacppondevice.flwr.Scalar.newBuilder().setDouble(v).build()}
  val fit=com.example.llamacppondevice.flwr.ClientMessage.newBuilder().setFitRes(
   com.example.llamacppondevice.flwr.ClientMessage.FitRes.newBuilder().setNumExamples(7).putAllMetrics(scalars)).build()
  val eval=com.example.llamacppondevice.flwr.ClientMessage.newBuilder().setEvaluateRes(
   com.example.llamacppondevice.flwr.ClientMessage.EvaluateRes.newBuilder().setNumExamples(7).setLoss(1.25f).putAllMetrics(scalars)).build()
  val a=com.example.llamacppondevice.flwr.ClientMessage.parseFrom(fit.toByteArray()).fitRes
  val b=com.example.llamacppondevice.flwr.ClientMessage.parseFrom(eval.toByteArray()).evaluateRes
  assertEquals(7L,a.numExamples);assertEquals(7L,b.numExamples);assertEquals(1.25f,b.loss)
  metrics.forEach{(k,v)->assertEquals(v,a.metricsMap.getValue(k).double,0.0);assertEquals(v,b.metricsMap.getValue(k).double,0.0)}
 }
 @Test fun flowerMetricsPreserveClassificationAndRegressionAndDoNotInventUndefined() {
  assertEquals(mapOf("accuracy" to 0.5),measuredRuntimeMetrics(0.5f,"accuracy",emptyMap()))
  val v=measuredRuntimeMetrics(0.75f,"accuracy",mapOf("mae" to 2.0,"rmse" to 3.0));assertEquals(3,v.size)
  assertEquals(v, JSONObject(v).let{j->j.keySet().associateWith{j.getDouble(it)}})
  assertTrue(measuredRuntimeMetrics(null,null,emptyMap()).isEmpty())
  assertThrows(IllegalArgumentException::class.java){measuredRuntimeMetrics(null,"accuracy",emptyMap())}
  assertThrows(IllegalArgumentException::class.java){measuredRuntimeMetrics(0f,"accuracy",mapOf("loss" to 1.0))}
  assertThrows(IllegalArgumentException::class.java){measuredRuntimeMetrics(Float.NaN,"accuracy",emptyMap())}
 }
}
