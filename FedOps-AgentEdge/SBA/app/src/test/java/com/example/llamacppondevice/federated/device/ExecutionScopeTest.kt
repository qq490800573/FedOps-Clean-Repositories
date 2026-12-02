package com.example.llamacppondevice.federated.device
import com.google.gson.JsonParser
import com.example.llamacppondevice.federated.device.status.DeviceInstallationIdentity
import org.junit.Assert.*
import org.junit.Test
class ExecutionScopeTest {
 @Test fun persistedInstallationAcrossObjectRecreationAndLogin() {
  val dir=java.nio.file.Files.createTempDirectory("identity").toFile()
  val a=DeviceInstallationIdentity(dir).getOrCreate()
  assertEquals(a,DeviceInstallationIdentity(dir).getOrCreate())
  assertEquals(DeviceInstallationIdentity.deviceId("server","task","account",a),DeviceInstallationIdentity.deviceId("server","task","account",a))
  assertNotEquals(DeviceInstallationIdentity.deviceId("server","task","account",a),DeviceInstallationIdentity.deviceId("other","task","account",a))
 }
 @Test fun exactScopeAndExpiredGrantAreDistinctFromLostIdentity() {
  val m=JsonParser.parseString("""{"serverId":"s","taskId":"t","releaseId":"r6","deliveryReleaseId":"d","artifactSetId":"a","artifactSetManifestSha256":"am","manifestSha256":"m","runtimeProfile":{"id":"ort"},"recipientAccountId":"u","bindingSha256":"db"}""").asJsonObject
  val binding=m.deepCopy().apply{addProperty("deviceId","device");addProperty("participantId","u");addProperty("deliveryBindingSha256","db")}
  val row=JsonParser.parseString("""{"status":"authorized","scopeValid":true,"executionAuthorized":false,"revision":2,"expiresAt":"2026-10-25T15:00:04Z"}""").asJsonObject.apply{add("binding",binding)}
  val matched=matchingExecutionRows(listOf(row),m,"device")
  assertEquals(1,matched.size);assertTrue(executionGrantReason(matched).contains("expired"))
  for(key in listOf("serverId","taskId","releaseId","manifestSha256","artifactSetManifestSha256","runtimeProfile")) {
   val changed=m.deepCopy().apply{addProperty(key,"changed")};assertTrue(matchingExecutionRows(listOf(row),changed,"device").isEmpty())
  }
  assertTrue(matchingExecutionRows(listOf(row),m,"another-device").isEmpty())
  row.addProperty("status","reported");assertTrue(executionGrantReason(listOf(row)).contains("pending"))
  row.addProperty("status","revoked");assertTrue(executionGrantReason(listOf(row)).contains("revoked"))
 }
}
