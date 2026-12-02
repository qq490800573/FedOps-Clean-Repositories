package com.example.llamacppondevice.federated.device
import com.google.gson.JsonObject

/** Presentation of the server projection; never creates approval or execution state. */
fun validateDeliveryProjection(row:JsonObject) {
 val p=row.getAsJsonObject("deliveryStatus")?:return
 require(p.get("schemaVersion").asString=="1.0.0") { "Unsupported delivery status contract" }
 val b=row.getAsJsonObject("binding")
 for(k in listOf("taskId","accountId","deviceId"))require(p.get(k)==row.get(k)) { "Delivery status identity mismatch: $k" }
 for(k in listOf("releaseId","artifactSetId"))require(p.get(k)==b.get(k)) { "Delivery status binding mismatch: $k" }
 require(p.get("artifactSetDigest")==b.get("artifactSetManifestSha256")&&p.get("serverId")==b.get("serverId")) { "Delivery status digest/server mismatch" }
 val pre=p.getAsJsonObject("preFl")
 if(pre.get("executionReady").asBoolean)require(pre.get("artifactReady").asBoolean&&p.getAsJsonObject("execution").get("status").asString=="AUTHORIZED"&&p.getAsJsonObject("runtime").get("certification").asString in setOf("OWNER_CERTIFIED", "SERVER_VALIDATED_DEVICE_EVIDENCE")) { "Untrusted execution readiness" }
}
fun currentArtifactMatchesInstallation(listing:JsonObject,installed:JsonObject):Boolean {
 val id=listing.get("artifactSetId")?.takeUnless{it.isJsonNull}?:return false
 val digest=listing.get("artifactSetDigest")?.takeUnless{it.isJsonNull}?:return false
 // Compare any identity supplied by the listing; a digest alone is not an authority.
 for (key in listOf("serverId", "taskId", "deviceId", "releaseRevision")) {
  if (listing.has(key) && (listing.get(key).isJsonNull || listing.get(key) != installed.get(key))) return false
 }
 return listing.get("releaseId")==installed.get("releaseId")&&id==installed.get("artifactSetId")&&digest==installed.get("artifactSetManifestSha256")
}
fun deliveryPhase(projection:JsonObject?,fallback:String,installed:Boolean):String {
 if(projection==null)return fallback
 if(projection.getAsJsonObject("publication").get("status").asString!="PUBLISHED")return "PENDING_PRECONDITION"
 val access=projection.getAsJsonObject("modelAccess")
 val download=projection.getAsJsonObject("download")
 val expiry=download?.get("credentialExpiresAt")?.takeUnless { it.isJsonNull }?.asString
 if(access.get("grantStatus").asString in setOf("REVOKED","REJECTED"))return access.get("grantStatus").asString
 if(expiry!=null && runCatching { !java.time.Instant.parse(expiry).isAfter(java.time.Instant.now()) }.getOrDefault(true))return "EXPIRED"
 if(!access.get("active").asBoolean)return when(access.get("grantStatus").asString){"PENDING","APPROVING"->"REQUESTED";"REJECTED"->"REJECTED";"REVOKED"->"REVOKED";else->"EXPIRED"}
 if(!installed&&projection.getAsJsonObject("download")?.get("status")?.asString!="AVAILABLE")return "PENDING_PRECONDITION"
 return if(installed)if(projection.getAsJsonObject("preFl").get("executionReady").asBoolean)"EXECUTION_READY" else "EXECUTION_BLOCKED" else "DOWNLOAD_AUTHORIZED"
}
fun deliveryPrimaryAction(projection:JsonObject?,phase:String,installed:Boolean,hasEvidence:Boolean):String {
 if(projection==null)return modelAccessAction(phase,hasEvidence)
 return when(deliveryPhase(projection,phase,installed)) {
  "PENDING_PRECONDITION"->"Not Available — Refresh"
  "REQUESTED"->"Pending Approval — Refresh"
  "REVOKED","REJECTED"->"Access denied — Refresh"
  "DOWNLOAD_AUTHORIZED"->"Download Model"
  "EXECUTION_BLOCKED"->if(hasEvidence)"Request Execution Authorization" else "Verify Model"
  "EXECUTION_READY"->"Ready for FL — Refresh"
  else->modelAccessAction(phase,hasEvidence)
 }
}

fun installationReportRequired(request:JsonObject):Boolean = request.getAsJsonObject("modelAccess")?.getAsJsonObject("installedVerification")?.get("status")?.asString!="INSTALLED_VERIFIED" || request.getAsJsonObject("modelAccess")?.getAsJsonArray("reasonCodes")?.any{it.asString=="INSTALLED_DEVICE_PRESENCE_REQUIRED"}==true


internal fun deliveryFailure(stage: String, error: Exception): String {
 val status = (error as? com.example.llamacppondevice.federated.web.FedOpsApiException)?.statusCode
 val detail = error.message?.takeUnless { it == "Failed requirement." || it.isBlank() }
 return "$stage: " + listOfNotNull(status?.let { "HTTP $it" }, detail ?: "Delivery contract validation failed").joinToString(" · ")
}
