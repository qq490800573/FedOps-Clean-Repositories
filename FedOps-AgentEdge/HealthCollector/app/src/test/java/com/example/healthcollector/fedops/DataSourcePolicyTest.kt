package com.example.healthcollector.fedops
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import com.fedops.data.*
class DataSourcePolicyTest {
 @Test fun arbitraryImportedDatasetIdsAreSafeAndNotTaskSpecific() {
  for(id in listOf("new-dataset-42","sample_abc","wesad-stress","calorie-predictor")) assertTrue(ImportedDatasetStore.isValidImportedDatasetId(id))
  for(id in listOf("","../escape","a/b","a.b","ecg","ECG","a".repeat(97))) assertFalse(ImportedDatasetStore.isValidImportedDatasetId(id))
 }
 @Test fun identicalImportIsIdempotentAndReplacementRequiresConfirmation() {
  ImportedDatasetStore.assertReplacementAllowed(null,"new",false)
  ImportedDatasetStore.assertReplacementAllowed("same","same",false)
  try{ImportedDatasetStore.assertReplacementAllowed("old","new",false);fail("Silent replacement accepted")}catch(e:IllegalStateException){assertTrue(e.message!!.contains("CONFIRMATION_REQUIRED"))}
  ImportedDatasetStore.assertReplacementAllowed("old","new",true)
 }
 @Test fun discoveryExposesMetadataWithoutRawSamples() {
  val original=org.json.JSONObject().put("datasetId","dataset").put("sampleCount",8).put("status","IMPORTED_READY").put("preview",org.json.JSONArray().put("private sample"))
  val metadata=ImportedDatasetStore.discoveryDescriptor(original)
  assertFalse(metadata.has("preview"));assertEquals(8,metadata.getInt("sampleCount"));assertTrue(original.has("preview"))
 }
 @Test fun signatureAndExplicitCallerAreBothRequired() {
  assertTrue(DataCallerPolicy.allows("com.example.llamacppondevice","com.example.healthcollector",true))
  assertTrue(DataCallerPolicy.allows("com.example.supervisor5","com.example.healthcollector",true))
  assertFalse(DataCallerPolicy.allows("com.example.llamacppondevice","com.example.healthcollector",false))
  assertFalse(DataCallerPolicy.allows("other.app","com.example.healthcollector",true))
 }
 @Test fun realImportedHealthSchemaIsDescribedWithoutInventingSemantics() {
  val root=File(requireNotNull(System.getenv("FEDOPS_TEST_DATA_ROOT")){"FEDOPS_TEST_DATA_ROOT is required for actual-data tests"})
  val w=FileTensorSource(File(root,"wesad_stress_sample.csv"),"healthcollector.imported","wesad")
  assertEquals(8,w.describeDataset("wesad").getInt("sampleCount"))
  val rows=FileTensorSource.csv(File(root,"exercise.csv").readText())
  assertEquals(15000,rows.size-1);assertTrue(rows.first().contains("Calories"));assertTrue(rows.first().contains("Gender"))
 }
}
