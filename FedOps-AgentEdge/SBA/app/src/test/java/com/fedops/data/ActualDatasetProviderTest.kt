package com.fedops.data
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import com.example.llamacppondevice.engine.JsonTensorDataProvider
/** Actual supplied offline files, never device verification or model training. */
class ActualDatasetProviderTest {
 private val root=File(requireNotNull(System.getenv("FEDOPS_TEST_DATA_ROOT")){"FEDOPS_TEST_DATA_ROOT is required for actual-data tests"})
 private fun contract(shape:String,dtype:String,target:String="""{"dtype":"int64","classes":[0,1,2,3,4,5,6,7,8,9]}""",mapping:String="{}")=JSONObject("""{"schemaVersion":"1.1.0","model":{"input":{"shape":$shape}},"data":{"input":{"shape":$shape,"dtype":"$dtype"},"target":$target,"sourceMapping":$mapping,"preprocessing":[],"split":{"policy":"torch-random-split-v1","seed":42,"validationFraction":0.2,"testFraction":0.2,"generatorSharing":"split-and-training","evalPartition":"validation","minimumPartitionSize":1},"batching":{"order":"torch-dataloader-v1","seed":42,"dropLast":false}}}""")
 @Test fun actualMnistTrainingSamplesMatchContractAndFeedExistingProvider() {
  val source=FileTensorSource(File(root,"mnist-training-512.zip"),"sba.mnist-idx","train")
  val mapping="""{"idxInputEntry":"train-images-idx3-ubyte","idxTargetEntry":"train-labels-idx1-ubyte"}"""
  val c=contract("[28,28]","uint8",mapping=mapping)
  val raw=source.openTensorBatch("train",c);val tensor=JSONObject(raw)
  assertEquals(512,tensor.getJSONArray("samples").length());assertEquals(5,tensor.getJSONArray("samples").getJSONObject(0).getInt("target"))
  source.validateContract("train",c);val data=JsonTensorDataProvider(raw,c);assertEquals(308,data.samples("train").size)
  assertThrows(IllegalArgumentException::class.java) {
   source.openTensorBatch("train",contract("[784]","uint8",mapping=mapping))
  }
  val wrongMapping=JSONObject(mapping).put("idxInputEntry","wrong-entry")
  assertThrows(IllegalArgumentException::class.java) {
   source.openTensorBatch("train",contract("[28,28]","uint8",mapping=wrongMapping.toString()))
  }
 }
 @Test fun actualHealthSchemasRequireExplicitMappingsAndKeepTheirTargets() {
  val wesad=FileTensorSource(File(root,"wesad_stress_sample.csv"),"healthcollector.imported","wesad-stress")
  val calorie=FileTensorSource(File(root,"exercise.csv"),"healthcollector.imported","calorie-predictor")
  assertEquals(8,wesad.describeDataset("wesad-stress").getInt("sampleCount"));assertEquals(148,wesad.describeDataset("wesad-stress").getJSONArray("inputNames").length())
  assertEquals(15000,calorie.describeDataset("calorie-predictor").getInt("sampleCount"))
  try{wesad.openTensorBatch("wesad-stress",contract("[1]","float32"));fail()}catch(e:Exception){}
  val rows=FileTensorSource.csv(File(root,"wesad_stress_sample.csv").readText());val columns=JSONArray(rows.first().filter{it!="stress_label"})
  val mapping=JSONObject().put("featureColumns",columns).put("targetColumn","stress_label")
  val w=contract("[147]","float32",mapping=mapping.toString());val batch=JSONObject(wesad.openTensorBatch("wesad-stress",w));assertEquals(setOf(1), (0 until batch.getJSONArray("samples").length()).map{batch.getJSONArray("samples").getJSONObject(it).getInt("target")}.toSet());wesad.validateContract("wesad-stress",w)
  val cm="""{"featureColumns":["Gender","Age","Height","Weight","Duration","Heart_Rate","Body_Temp"],"targetColumn":"Calories","categoricalMaps":{"Gender":{"male":0,"female":1}}}"""
  val c=contract("[7]","float32","""{"dtype":"float32","semantic":"continuous","shape":[1]}""",cm);assertEquals("COMPATIBLE",calorie.validateContract("calorie-predictor",c).getString("contractStatus"))
  val calorieBatch=JSONObject(calorie.openTensorBatch("calorie-predictor",c))
  val calorieSamples=calorieBatch.getJSONArray("samples")
  assertEquals(15000,calorieSamples.length())
  assertEquals(1,calorieSamples.getJSONObject(0).getJSONArray("target").length())
  assertTrue(calorieSamples.getJSONObject(0).getJSONArray("target").getDouble(0).isFinite())

 }
 @Test fun malformedMissingAndWrongTaskDataAreRejected() {
  try{FileTensorSource(File(root,"missing"),"s","d").describeDataset("d");fail()}catch(e:IllegalArgumentException){}
  assertEquals(listOf("a,b","c"),FileTensorSource.csv("\"a,b\",c\n1,2\n").first())
  val csv=FileTensorSource(File(root,"exercise.csv"),"health","c")
  try{csv.openTensorBatch("other-task",contract("[7]","float32"));fail()}catch(e:IllegalArgumentException){}
 }
}
