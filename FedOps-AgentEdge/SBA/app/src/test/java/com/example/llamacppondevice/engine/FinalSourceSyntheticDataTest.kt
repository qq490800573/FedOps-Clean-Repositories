package com.example.llamacppondevice.engine
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
class FinalSourceSyntheticDataTest {
 @Test fun actualSourceContractAcceptsExplicitNonPrivateFixtureAndCompleteBatch() {
  val contractPath=System.getenv("FEDOPS_FINAL_CONTRACT_FIXTURE")
  val dataPath=System.getenv("FEDOPS_FINAL_DATA_FIXTURE")
  assumeTrue("Optional real Source fixture must be supplied explicitly",contractPath!=null && dataPath!=null)
  val contract=JSONObject(File(contractPath!!).readText());val raw=File(dataPath!!).readText()
  assertEquals("SYNTHETIC_RANDOM_NOT_PATIENT_DATA",JSONObject(raw).getString("fixtureKind"))
  val provider=JsonTensorDataProvider(raw,contract)
  val batch=contract.getJSONObject("training").getInt("batchSize")
  val rows=provider.trainingEpoch();assertTrue(rows.size>=batch)
  val shape=checkedTensorShape(contract.getJSONObject("model").getJSONObject("input").getJSONArray("shape"))
  val width=checkedElementCount(shape)
  assertTrue(rows.take(batch).all{it.values.size==width && it.values.all(Float::isFinite)})
  val classes=contract.getJSONObject("data").getJSONObject("target").getJSONArray("classes").length()
  assertTrue(rows.all{it.target in 0 until classes.toLong()})
  assertTrue(provider.samples("eval").isNotEmpty());assertTrue(provider.samples("test").isNotEmpty())
 }
}
