package com.example.llamacppondevice.federated.device
import com.google.gson.JsonParser
import com.google.gson.JsonObject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.io.File
class DeviceDownloadRequestManifestTest {
 private fun manifest()=JsonParser.parseString(javaClass.getResource("/device-download-request.json")!!.readText()).asJsonObject
 private fun scope(m:JsonObject)=SourceDeliveryScope(m.get("serverId").asString,m.get("recipientAccountId").asString,m.get("taskId").asString,m.get("deviceId").asString)
 private fun reject(block:()->Unit){try{block();fail("Expected rejection")}catch(e:AssertionError){throw e}catch(_:Exception){}}
 @Test fun realBackendFixtureAcceptsExactDeviceAndRuntime(){val m=manifest();SourceDeliveryManifest.validate(m,scope(m));SourceDeliveryManifest.validateRuntime(m,"2.1.0","1.19.2");SourceDeliveryManifest.validateRuntime(m,"2.2.0","1.19.2");assertFalse(m.get("executionAuthorized").asBoolean)}
 @Test fun wrongDeviceAccountExpiredAndOldRuntimeAreRejected(){val m=manifest();for(s in listOf(SourceDeliveryScope(scope(m).serverId,scope(m).recipientAccountId,scope(m).taskId,"device-"+"0".repeat(64)),scope(m).copy(recipientAccountId="0".repeat(24)),SourceDeliveryScope(scope(m).serverId,scope(m).recipientAccountId,scope(m).taskId)))reject{SourceDeliveryManifest.validate(m,s)};reject{SourceDeliveryManifest.validateRuntime(m,"2.0.0","1.19.2")};reject{SourceDeliveryManifest.validateRuntime(m,"2.1.0","1.18.0")};m.addProperty("grantExpiresAt","2000-01-01T00:00:00Z");reject{SourceDeliveryManifest.validate(m,scope(m))}}
 @Test fun expiredGrantDoesNotInvalidateInstalledIdentityOrAuthorizeDownload() {
  val m=manifest();m.addProperty("grantExpiresAt","2000-01-01T00:00:00Z")
  fun sha(v:com.google.gson.JsonElement)=java.security.MessageDigest.getInstance("SHA-256").digest(SourceDeliveryManifest.canonical(v).toByteArray()).joinToString(""){"%02x".format(it)}
  val binding=JsonObject();for(k in listOf("artifactSetId","artifactSetManifestSha256","releaseId","snapshotDigest","sourceIdentityDigest","runtimeProfile","serverId","taskId","sourceAccountKey","revision","requestId","requestAttempt","recipientAccountId","deviceId","grantExpiresAt","runtimeCompatibility"))binding.add(k,m.get(k))
  m.addProperty("bindingSha256",sha(binding));m.addProperty("deliveryReleaseId","device-"+sha(binding))
  for(item in m.getAsJsonArray("downloads")){val f=item.asJsonObject;f.addProperty("url","/fedops/api/task-releases/tasks/${m.get("taskId").asString}/device-delivery/v2/releases/${m.get("deliveryReleaseId").asString}/files/${f.get("fileId").asString}")}
  m.remove("manifestSha256");m.addProperty("manifestSha256",sha(m))
  SourceDeliveryManifest.validateInstalled(m,scope(m));reject{SourceDeliveryManifest.validate(m,scope(m))}
  assertFalse(m.get("executionAuthorized").asBoolean)
  assertTrue(installedDataScopeMatches(m,scope(m),m.get("releaseId").asString,m.get("artifactSetId").asString))
  assertFalse(installedDataScopeMatches(m,scope(m).copy(recipientAccountId="other"),m.get("releaseId").asString,null))
  m.getAsJsonObject("deviceBundle").addProperty("modelSha256","0".repeat(64));reject{SourceDeliveryManifest.validateInstalled(m,scope(m))}
 }
 @Test fun requestedBundleInstallReusesOnlyVerifiedLocalBytes()=runBlocking {
  val m=manifest();val root=Files.createTempDirectory("device-request-install").toFile();var downloads=0
  try{ suspend fun install()=SourceDeliveryInstaller.install(root,m,scope(m),{},{},{_,f->downloads++;f.writeText("source-bound artifact test")})
   val installed=install();assertTrue(File(installed,"installed-manifest.json").isFile);val count=downloads;assertEquals(installed,install());assertEquals(count,downloads)
   val file=File(installed,m.getAsJsonArray("downloads")[0].asJsonObject.get("path").asString);file.writeText("tampered");reject{SourceDeliveryInstaller.installed(root,m,scope(m))}
  }finally{root.deleteRecursively()}
 }
}
