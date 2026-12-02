package com.example.llamacppondevice.federated.device
import com.google.gson.JsonObject
import org.junit.Assert.*
import org.junit.Test
class GenericVerificationScopeTest {
 private val manifest=JsonObject().apply{for(k in listOf("serverId","recipientAccountId","taskId","releaseId","artifactSetId","artifactSetManifestSha256","manifestSha256","deliveryReleaseId"))addProperty(k,k)}
 private fun report()=manifest.deepCopy().apply {
  addProperty("producer","generic-ort-device-v1");addProperty("status","RUNTIME_VERIFICATION_PASSED");addProperty("deviceId","device");addProperty("runtimeVersion","1.19.2");addProperty("runtimeAbi","2.1.0")
  add("evidence",JsonObject().apply{add("checks",JsonObject().apply{for(k in listOf("parameterRoundtrip","forwardBackward","optimizerStep","nonzeroUpdate","optimizerParity"))addProperty(k,true)})})
 }
 @Test fun exactInstallationAndRuntimeAreRequired() {
  assertTrue(genericVerificationMatches(report(),manifest,"device","1.19.2","2.1.0"))
  for(k in manifest.keySet()){val changed=report().apply{addProperty(k,"other")};assertFalse(genericVerificationMatches(changed,manifest,"device","1.19.2","2.1.0"))}
  assertFalse(genericVerificationMatches(report(),manifest,"other","1.19.2","2.1.0"))
  assertFalse(genericVerificationMatches(report(),manifest,"device","other","2.1.0"))
 }
 @Test fun failedOrLegacyOrIncompleteEvidenceCannotBeSubmitted() {
  for(k in listOf("producer","status")){val changed=report().apply{addProperty(k,"other")};assertFalse(genericVerificationMatches(changed,manifest,"device","1.19.2","2.1.0"))}
  val failed=report();failed.getAsJsonObject("evidence").getAsJsonObject("checks").addProperty("optimizerParity",false)
  assertFalse(genericVerificationMatches(failed,manifest,"device","1.19.2","2.1.0"))
  failed.getAsJsonObject("evidence").getAsJsonObject("checks").remove("optimizerParity")
  assertFalse(genericVerificationMatches(failed,manifest,"device","1.19.2","2.1.0"))
 }
}
