package com.example.llamacppondevice.federated.device
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
class DeviceDeliveryProjectionTest {
 private fun row()=JsonParser.parseString("""{"taskId":"t","accountId":"a","deviceId":"d","binding":{"serverId":"s","releaseId":"r","artifactSetId":"set","artifactSetManifestSha256":"sha"},"deliveryStatus":{"schemaVersion":"1.0.0","serverId":"s","taskId":"t","accountId":"a","deviceId":"d","releaseId":"r","artifactSetId":"set","artifactSetDigest":"sha","publication":{"status":"PUBLISHED"},"modelAccess":{"active":true,"grantStatus":"INSTALLED"},"execution":{"status":"NOT_AUTHORIZED"},"runtime":{"certification":"NOT_CERTIFIED"},"preFl":{"artifactReady":false,"executionReady":false}}}""").asJsonObject
 @Test fun exactBindingAndDigestAreRequired(){val r=row();validateDeliveryProjection(r);for(k in listOf("accountId","deviceId","taskId","releaseId","artifactSetId","artifactSetDigest","serverId")){val changed=r.deepCopy();changed.getAsJsonObject("deliveryStatus").addProperty(k,"other");try{validateDeliveryProjection(changed);fail(k)}catch(expected:IllegalArgumentException){}}}
 @Test fun selfReportCannotBecomeExecutionReady(){val r=row();r.getAsJsonObject("deliveryStatus").getAsJsonObject("preFl").addProperty("executionReady",true);try{validateDeliveryProjection(r);fail("self report accepted")}catch(expected:IllegalArgumentException){}}
 @Test fun verifiedLocalFilesDoNotRenewExpiredGrant(){val p=row().getAsJsonObject("deliveryStatus");assertEquals("Verify Model",deliveryPrimaryAction(p,"EXECUTION_BLOCKED",true,false));assertEquals("Request Execution Authorization",deliveryPrimaryAction(p,"EXECUTION_BLOCKED",true,true));p.getAsJsonObject("modelAccess").addProperty("active",false);p.getAsJsonObject("modelAccess").addProperty("grantStatus","EXPIRED");assertEquals("EXPIRED",deliveryPhase(p,"EXECUTION_BLOCKED",true));}
 @Test fun sameDigestCacheRequiresCurrentReleaseAndArtifact(){val listing=JsonParser.parseString("""{"releaseId":"r","artifactSetId":"set","artifactSetDigest":"sha"}""").asJsonObject;val installed=JsonParser.parseString("""{"releaseId":"r","artifactSetId":"set","artifactSetManifestSha256":"sha"}""").asJsonObject;assertTrue(currentArtifactMatchesInstallation(listing,installed));installed.addProperty("artifactSetManifestSha256","old");assertFalse(currentArtifactMatchesInstallation(listing,installed))}
 @Test fun identicalBytesCannotCrossServerTaskDeviceOrRevision() {
  val listing=JsonParser.parseString("""{"releaseId":"r","artifactSetId":"set","artifactSetDigest":"sha"}""").asJsonObject
  val installed=JsonParser.parseString("""{"releaseId":"r","artifactSetId":"set","artifactSetManifestSha256":"sha"}""").asJsonObject
  for(key in listOf("serverId","taskId","deviceId","releaseRevision")) {
   listing.addProperty(key,"current");assertFalse(currentArtifactMatchesInstallation(listing,installed))
   installed.addProperty(key,"current");assertTrue(currentArtifactMatchesInstallation(listing,installed))
   installed.addProperty(key,"stale");assertFalse(currentArtifactMatchesInstallation(listing,installed))
   installed.addProperty(key,"current")
  }
 }
 @Test fun missingCredentialCannotOfferDownloadAndCommittedFilesCanRetryMissingReceipt(){val r=row();val p=r.getAsJsonObject("deliveryStatus");assertEquals("PENDING_PRECONDITION",deliveryPhase(p,"DOWNLOAD_AUTHORIZED",false));p.add("download",JsonParser.parseString("{\"status\":\"AVAILABLE\"}"));assertEquals("DOWNLOAD_AUTHORIZED",deliveryPhase(p,"DOWNLOAD_AUTHORIZED",false));r.add("modelAccess",JsonParser.parseString("{\"installedVerification\":{\"status\":\"NOT_VERIFIED\"},\"reasonCodes\":[]}"));assertTrue(installationReportRequired(r));r.getAsJsonObject("modelAccess").getAsJsonObject("installedVerification").addProperty("status","INSTALLED_VERIFIED");assertFalse(installationReportRequired(r));}
 @Test fun publishedDownloadIsIndependentOfExecutionAcrossTasks() {
  for (task in listOf("task-a", "task-b")) {
   val r=row()
   val p=r.getAsJsonObject("deliveryStatus")
   r.addProperty("taskId",task)
   p.addProperty("taskId",task)
   p.getAsJsonObject("modelAccess").addProperty("grantStatus","AUTHORIZED")
   p.add("download",JsonParser.parseString("""{"status":"AVAILABLE","credentialExpiresAt":"2099-01-01T00:00:00Z"}"""))
   validateDeliveryProjection(r)
   assertEquals("Download Model",deliveryPrimaryAction(p,"EXECUTION_BLOCKED",false,false))
   assertEquals("Verify Model",deliveryPrimaryAction(p,"EXECUTION_BLOCKED",true,false))
   p.getAsJsonObject("download").addProperty("credentialExpiresAt","2000-01-01T00:00:00Z")
   assertEquals("EXPIRED",deliveryPhase(p,"DOWNLOAD_AUTHORIZED",false))
   p.getAsJsonObject("modelAccess").addProperty("grantStatus","REVOKED")
   assertEquals("Access denied — Refresh",deliveryPrimaryAction(p,"DOWNLOAD_AUTHORIZED",false,false))
  }
 }
 @Test fun fitRequiresLocalInstallationAndVerifiedServerEvidence() {
  val r=row()
  val p=r.getAsJsonObject("deliveryStatus")
  p.getAsJsonObject("execution").addProperty("status","AUTHORIZED")
  p.getAsJsonObject("runtime").addProperty("certification","SERVER_VALIDATED_DEVICE_EVIDENCE")
  p.getAsJsonObject("preFl").addProperty("artifactReady",true)
  p.getAsJsonObject("preFl").addProperty("executionReady",true)
  validateDeliveryProjection(r)
  assertEquals("PENDING_PRECONDITION",deliveryPhase(p,"EXECUTION_READY",false))
  assertEquals("EXECUTION_READY",deliveryPhase(p,"EXECUTION_READY",true))
 }
 @Test fun unavailableIsReportedWithStageAndHttpStatus() {
  val error=com.example.llamacppondevice.federated.web.FedOpsApiException(503,"DOWNLOAD_UPSTREAM_UNAVAILABLE")
  assertEquals("Model Access status: HTTP 503 · DOWNLOAD_UPSTREAM_UNAVAILABLE",deliveryFailure("Model Access status",error))
 }
}
