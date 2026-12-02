package com.example.llamacppondevice.federated.device
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
class LocalModelAccessContractTest {
 private fun task()=JsonParser.parseString("""{"taskId":"task","currentPublishedReleaseId":"release-new","permissions":{"subjectUserId":"account","serverId":"authority","canDownloadModels":true,"isOwner":false,"isParticipant":true}}""").asJsonObject
 private fun manifest()=JsonParser.parseString("""{"releaseId":"release-old","revision":1,"modelVersionId":"model-old","deviceBundle":{"provenance":{"source":{"releaseId":"release-old","revision":1,"sourceReleaseBundleSha256":"bundle","sourceReleaseManifestSha256":"manifest","checkpointSha256":"checkpoint","parameterSignatureFingerprint":"parameters"}}}}""").asJsonObject
 private fun release()=JsonParser.parseString("""{"releaseId":"release-old","revision":1,"status":"deprecated","publishedAt":"2026-11-01T00:00:00Z","bundleSha256":"bundle","manifestSha256":"manifest","model":{"modelVersionId":"model-old","sha256":"checkpoint","parameterSignatureFingerprint":"parameters"}}""").asJsonObject
 @Test fun approvedAccountMayUseExactHistoricalPublishedModel() { assertEquals("authority",localModelAuthority(task(),"task","account"));verifyLocalReleaseBinding(manifest(),release()) }

 @Test fun wrongSourceReleaseOrRevisionIsRejected() {
  for (field in listOf("releaseId","revision")) {
   val m=manifest()
   val source=m.getAsJsonObject("deviceBundle")
       .getAsJsonObject("provenance")
       .getAsJsonObject("source")
   if(field=="releaseId") source.addProperty(field,"foreign-release")
   else source.addProperty(field,99)
   try {
    verifyLocalReleaseBinding(m,release())
    fail("Mismatched source identity accepted")
   } catch(_:IllegalStateException) {}
  }
 }
 @Test fun accountTaskAndRevocationRemainMandatory() {
  for((taskId,account)in listOf("other" to "account","task" to "other"))try{localModelAuthority(task(),taskId,account);fail()}catch(_:IllegalStateException){}
  val t=task();t.getAsJsonObject("permissions").addProperty("isParticipant",false)
  try{localModelAuthority(t,"task","account");fail()}catch(_:IllegalStateException){}
 }
 @Test fun currentPublishedCannotReplaceSelectedHistoricalRelease() {
  val r=release();r.addProperty("releaseId","release-new")
  try{verifyLocalReleaseBinding(manifest(),r);fail()}catch(_:IllegalStateException){}
 }
 @Test fun changedCheckpointBundleModelOrParameterIdentityIsRejected() {
  for(field in listOf("bundleSha256","manifestSha256")) {val r=release();r.addProperty(field,"changed");try{verifyLocalReleaseBinding(manifest(),r);fail()}catch(_:IllegalStateException){}}
  for(field in listOf("modelVersionId","sha256","parameterSignatureFingerprint")) {val r=release();r.getAsJsonObject("model").addProperty(field,"changed");try{verifyLocalReleaseBinding(manifest(),r);fail()}catch(_:IllegalStateException){}}
 }
 @Test fun candidateWithdrawnAndUnpublishedModelsAreRejected() {
  for(status in listOf("ready","candidate","withdrawn")){val r=release();r.addProperty("status",status);try{verifyLocalReleaseBinding(manifest(),r);fail()}catch(_:IllegalStateException){}}
  val r=release();r.remove("publishedAt");try{verifyLocalReleaseBinding(manifest(),r);fail()}catch(_:IllegalStateException){}
 }
 @Test fun expiredDownloadGrantDoesNotEraseLocalRightsButRevocationDoes() {
  val m=JsonParser.parseString("""{"requestId":"request","deviceId":"device","recipientAccountId":"account","serverId":"server","taskId":"task","releaseId":"release","artifactSetId":"set","artifactSetManifestSha256":"sha"}""").asJsonObject
  val r=JsonParser.parseString("""{"requestId":"request","deviceId":"device","accountId":"account","status":"EXPIRED","binding":{"serverId":"server","taskId":"task","releaseId":"release","artifactSetId":"set","artifactSetManifestSha256":"sha"}}""").asJsonObject
  verifyLocalAccessRecord(r,m,"device")
  r.add("reasonCodes",JsonParser.parseString("[\"DELIVERY_REVOKED\"]"))
  try{verifyLocalAccessRecord(r,m,"device");fail()}catch(_:IllegalStateException){}
  r.remove("reasonCodes")
  r.addProperty("status","REVOKED");try{verifyLocalAccessRecord(r,m,"device");fail()}catch(_:IllegalStateException){}
  r.addProperty("status","INSTALLED");r.getAsJsonObject("binding").addProperty("artifactSetId","other")
  try{verifyLocalAccessRecord(r,m,"device");fail()}catch(_:IllegalStateException){}
 }

}
