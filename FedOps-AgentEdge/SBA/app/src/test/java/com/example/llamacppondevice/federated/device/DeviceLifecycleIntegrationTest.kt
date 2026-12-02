package com.example.llamacppondevice.federated.device
import com.example.llamacppondevice.federated.device.status.*
import com.google.gson.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.security.MessageDigest

/** App production validators/installer over server fixtures; no device or approval is created. */
class DeviceLifecycleIntegrationTest {
 private fun hash(o:JsonObject)=MessageDigest.getInstance("SHA-256").digest(SourceDeliveryManifest.canonical(o).toByteArray()).joinToString(""){"%02x".format(it)}
 private fun fixture(device:String):JsonObject {
  val m=JsonParser.parseString(javaClass.getResource("/device-download-request.json")!!.readText()).asJsonObject
  val old=m.get("deliveryReleaseId").asString;m.addProperty("deviceId",device)
  val binding=JsonObject();for(k in listOf("artifactSetId","artifactSetManifestSha256","releaseId","snapshotDigest","sourceIdentityDigest","runtimeProfile","serverId","taskId","sourceAccountKey","revision","requestId","requestAttempt","recipientAccountId","deviceId","grantExpiresAt","runtimeCompatibility"))binding.add(k,m.get(k))
  m.addProperty("bindingSha256",hash(binding));m.addProperty("deliveryReleaseId","device-"+hash(binding))
  m.getAsJsonArray("downloads").forEach { val f=it.asJsonObject;f.addProperty("url",f.get("url").asString.replace(old,m.get("deliveryReleaseId").asString)) }
  m.remove("manifestSha256");m.addProperty("manifestSha256",hash(m));return m
 }
 @Test fun presenceDiscoveryInstallAndIndependentExecutionRemainDistinct()=runBlocking {
  val installation="b824bd50-8ff2-45cf-b4b1-36e705e912f1";val task="a".repeat(24);val account="f".repeat(24)
  val device=DeviceInstallationIdentity.deviceId("local",task,account,installation)
  val presence=JsonObject().apply {addProperty("serverId","local");addProperty("taskId",task);addProperty("accountId",account);addProperty("deviceId",device);addProperty("registrationStatus","registered");addProperty("deviceCertification","not-certified");addProperty("executionAuthorized",false)}
  validatePresenceIdentity(presence,task,account,installation,device)
  val manifest=fixture(device);val scope=SourceDeliveryScope("local",account,task,device)
  SourceDeliveryManifest.validate(manifest,scope)
  val root=Files.createTempDirectory("lifecycle-contract").toFile()
  var authorized=true;var checks=0;var downloads=0
  try {
   val installed=SourceDeliveryInstaller.install(root,manifest,scope,{}, {check(authorized);checks++},{_,target->downloads++;target.writeText("source-bound artifact test")})
   SourceDeliveryInstaller.verify(installed,manifest)
   assertFalse(manifest.get("executionAuthorized").asBoolean)
   val binding=manifest.deepCopy().apply {addProperty("participantId",account);addProperty("deviceId",device);add("deliveryBindingSha256",manifest.get("bindingSha256"))}
   val reported=JsonObject().apply {add("binding",binding);addProperty("status","reported");addProperty("executionAuthorized",false);addProperty("scopeValid",true)}
   assertEquals(1,matchingExecutionRows(listOf(reported),manifest,device).size)
   assertTrue(executionGrantReason(listOf(reported)).contains("pending"))
   reported.addProperty("status","certified");assertFalse(reported.get("executionAuthorized").asBoolean)
   assertTrue(executionGrantReason(listOf(reported)).contains("authorization is pending"))
   assertTrue(matchingExecutionRows(listOf(reported),manifest,"wrong-device").isEmpty())
   val count=downloads
   SourceDeliveryInstaller.install(root,manifest,scope,{}, {check(authorized)},{_,_->error("duplicate download")})
   assertEquals(count,downloads)
   authorized=false
   var rejected=false
   try{SourceDeliveryInstaller.install(root,manifest,scope,{}, {check(authorized)},{_,_->error("revoked")})}catch(expected:IllegalStateException){rejected=true}
   assertTrue(rejected);assertTrue(checks>0)
   assertFalse(root.walkTopDown().any{it.name=="active"})
  }finally{root.deleteRecursively()}
 }
}
