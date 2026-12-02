package com.example.llamacppondevice.federated.device
import com.example.llamacppondevice.federated.data.LocalSourceRegistry
import com.fedops.data.FileTensorSource
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
class LocalSourceRegistryTest {
 private val contract=JSONObject("""{"model":{"input":{"shape":[2]}},"data":{"input":{"dtype":"float32","shape":[2]},"target":{"classes":[0,1]},"preprocessing":[]}}""")
 @Test fun persistedLocalDatasetIsRevalidatedAndCorruptionIsRejected() {
  val root=kotlin.io.path.createTempDirectory().toFile()
  try {
   val file=File(root,"data.json");file.writeText("""{"schemaVersion":"1.0.0","dtype":"float32","shape":[2],"samples":[{"values":[1,2],"target":0},{"values":[3,4],"target":1}],"trainIndices":[0],"evalIndices":[1]}""")
   File(root,"dataset-a.json").writeText(JSONObject().put("datasetId","a").put("label","Dataset").put("payloadFile",file.name).put("payloadSha256",FileTensorSource.fileSha(file)).toString())
   assertTrue(LocalSourceRegistry.discoverLocal(root,contract).single().compatible)
   file.appendText(" ");assertEquals("IMPORT_INTEGRITY_FAILED",LocalSourceRegistry.discoverLocal(root,contract).single().reason)
   try{LocalSourceRegistry.payload(root,"../another-task/data.json");fail()}catch(e:IllegalArgumentException){}
  }finally{root.deleteRecursively()}
 }
 @Test fun providerDiscoveryUsesDeclaredDatasetNotTaskName() {
  val c=JSONObject(contract.toString());c.getJSONObject("data").put("sourceMapping",JSONObject().put("datasetId","declared-data"))
  val caps=JSONObject("""{"datasets":[{"datasetId":"declared-data","status":"IMPORTED_READY","sampleCount":8},{"datasetId":"other-data","status":"IMPORTED_READY","sampleCount":10}]}""")
  val rows=LocalSourceRegistry.discoverHealth(caps,c);assertTrue(rows[0].compatible);assertFalse(rows[1].compatible)
  assertNotEquals(LocalSourceRegistry.partition("manifest-a"),LocalSourceRegistry.partition("manifest-b"))
 }
 @Test fun healthMetadataRemainsVisibleWithoutAnAuthorizedDownload() {
  val caps=JSONObject("""{"datasets":[{"datasetId":"wesad-stress","status":"IMPORTED_READY","sampleCount":8},{"datasetId":"calorie-predictor","status":"IMPORTED_READY","sampleCount":15000}]}""")
  val rows=LocalSourceRegistry.healthWithoutContract(caps);assertEquals(listOf(8,15000),rows.map{it.sampleCount});assertTrue(rows.all{!it.compatible})
  assertTrue(rows.all{it.datasetState==com.example.llamacppondevice.federated.data.LocalDataState.IMPORTED})
 }
 @Test fun genericScreenDoesNotRestoreTaskSpecificButtons() {
  val source=File("src/main/java/com/example/llamacppondevice/ui/screens/federated/LocalDataScreen.kt").readText()
  for(label in listOf("Import MNIST ZIP / Tensor / CSV","Use HealthCollector Contract Dataset","Use Saved Task Dataset"))assertFalse(source.contains(label))
  assertTrue(source.contains("Import Local Dataset"))
  assertTrue(source.contains("Discover / Refresh Health Data"))
  assertTrue(source.contains("onClick=onImportDataset"))
  assertTrue(source.contains("onClick=onRefreshHealth"))
  assertTrue(source.contains("Use local snapshot"))
  assertTrue(source.contains("Read Health Data"))
  assertTrue(source.contains("onSelectDataset(source.id)"))
  assertFalse(source.contains("compatible.size>1"))
 }
}
