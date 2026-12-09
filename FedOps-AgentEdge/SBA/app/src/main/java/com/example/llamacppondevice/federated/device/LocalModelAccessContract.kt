package com.example.llamacppondevice.federated.device

import com.google.gson.JsonObject

/** Local model use keeps live Account/Task entitlement separate from Campaign execution. */
internal fun localModelAuthority(task:JsonObject,taskId:String,accountId:String):String {
    check(task.get("taskId")?.asString==taskId){"LOCAL_TASK_SCOPE_MISMATCH"}
    val p=task.getAsJsonObject("permissions") ?: error("LOCAL_TASK_PERMISSION_REQUIRED")
    fun yes(name:String)=p.get(name)?.let{it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && it.asBoolean}==true
    check(p.get("subjectUserId")?.asString==accountId && yes("canDownloadModels") && (yes("isOwner") || yes("isParticipant"))){"LOCAL_TASK_PERMISSION_REQUIRED"}
    return p.get("serverId")?.takeUnless{it.isJsonNull}?.asString?.takeIf{it.isNotBlank()}
        ?: error("LOCAL_SERVER_AUTHORITY_UNAVAILABLE")
}

/** An immutable historical Published Release is valid; Current Published is not substituted. */
internal fun verifyLocalReleaseBinding(manifest:JsonObject,release:JsonObject) {
    val timestamp=release.get("publishedAt")?.takeUnless{it.isJsonNull}?.asString
    check(release.get("status")?.asString in setOf("published","deprecated") && timestamp!=null &&
        runCatching{java.time.Instant.parse(timestamp)}.isSuccess){"LOCAL_RELEASE_NOT_PUBLISHED"}
    val source=manifest.getAsJsonObject("deviceBundle").getAsJsonObject("provenance").getAsJsonObject("source")
    val model=release.getAsJsonObject("model") ?: error("LOCAL_RELEASE_SOURCE_MISMATCH")
    val extended=manifest.has("sourceReleaseId") || manifest.has("sourceRevision")
    if(extended){
        check(manifest.has("sourceReleaseId") && manifest.has("sourceRevision")){"LOCAL_RELEASE_SOURCE_MISMATCH"}
        val refs=release.getAsJsonArray("androidArtifactRefs") ?: error("LOCAL_RELEASE_SOURCE_MISMATCH")
        check(refs.count { v -> val r=v.asJsonObject
            r.get("artifactSetId")==manifest.get("artifactSetId") && r.get("manifestSha256")==manifest.get("artifactSetManifestSha256") &&
            r.get("sourceReleaseId")==manifest.get("sourceReleaseId") && r.get("sourceRevision")==manifest.get("sourceRevision") &&
            r.get("sourceIdentityDigest")==manifest.get("sourceIdentityDigest") && source.get("releaseId")==r.get("sourceReleaseId") && source.get("revision")==r.get("sourceRevision")
        }==1){"LOCAL_RELEASE_SOURCE_MISMATCH"}
    }else check(source.get("releaseId")==manifest.get("releaseId") && source.get("revision")==manifest.get("revision")){"LOCAL_RELEASE_SOURCE_MISMATCH"}

    check(release.get("releaseId")==manifest.get("releaseId") && release.get("revision")==manifest.get("revision") &&
        release.get("bundleSha256")==source.get("sourceReleaseBundleSha256") && release.get("manifestSha256")==source.get("sourceReleaseManifestSha256") &&
        model.get("modelVersionId")==manifest.get("modelVersionId") && model.get("sha256")==source.get("checkpointSha256") &&
        model.get("parameterSignatureFingerprint")==source.get("parameterSignatureFingerprint")){"LOCAL_RELEASE_SOURCE_MISMATCH"}
}

/** Expiry stops new downloads; explicit revocation still stops authenticated local use. */
internal fun verifyLocalAccessRecord(record:JsonObject,manifest:JsonObject,deviceId:String) {
    val reasons=listOfNotNull(record.getAsJsonArray("reasonCodes"),record.getAsJsonObject("modelAccess")?.getAsJsonArray("reasonCodes"))
        .flatMap{it.map{reason->reason.asString}}
    check(reasons.none{it in setOf("DELIVERY_REVOKED","MODEL_ACCESS_REVOKED","MODEL_ACCESS_REJECTED")}){"LOCAL_MODEL_ACCESS_REVOKED_OR_UNAVAILABLE"}
    check(record.get("status")?.asString in setOf("AUTHORIZED","INSTALLED","EXPIRED")){"LOCAL_MODEL_ACCESS_REVOKED_OR_UNAVAILABLE"}
    check(record.get("requestId")==manifest.get("requestId") && record.get("deviceId")?.asString==deviceId &&
        record.get("accountId")==manifest.get("recipientAccountId")){"LOCAL_MODEL_ACCESS_SCOPE_MISMATCH"}
    val binding=record.getAsJsonObject("binding") ?: error("LOCAL_MODEL_ACCESS_SCOPE_MISMATCH")
    check(listOf("serverId","taskId","releaseId","artifactSetId","artifactSetManifestSha256","sourceReleaseId","sourceRevision").all{binding.get(it)==manifest.get(it)}){"LOCAL_MODEL_ACCESS_SCOPE_MISMATCH"}
}
