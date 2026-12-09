package com.example.llamacppondevice.federated.device
import com.example.llamacppondevice.federated.web.*
import com.google.gson.JsonObject
import com.google.gson.JsonParser

data class PublishedModelOption(val releaseId:String,val revision:Int,val modelVersionId:String,val current:Boolean,
 val artifacts:List<ModelArtifactOption>,val availability:String)
data class ModelArtifactOption(val artifactSetId:String,val inferenceFilesPresent:Boolean,val trainingFilesPresent:Boolean)
/** Discovery only. Selecting a row never grants download, changes Campaign or mutates installation. */
class PublishedModelCatalog(private val api:FedOpsWebApiClient=FedOpsWebClientProvider.apiClient) {
 private val marker=api.sessionMarker()
 suspend fun list(taskId:String):List<PublishedModelOption> {
  require(taskId.matches(Regex("[a-f0-9]{24}")));api.requireSession(marker)
  val r=api.getSession("/fedops/api/task-releases/tasks/$taskId/releases?view=android",marker)
  if(!r.isSuccessful)throw FedOpsApiException(r.code,"MODEL_CATALOG_UNAVAILABLE")
  api.requireSession(marker);return parse(JsonParser.parseString(r.body).asJsonObject,taskId)
 }
 companion object {
  internal fun parse(root:JsonObject,taskId:String):List<PublishedModelOption> {
   check(root.get("schemaVersion")?.asString=="1.0.0" && root.get("taskId")?.asString==taskId){"MODEL_CATALOG_SCOPE_MISMATCH"}
   val current=root.get("currentPublishedReleaseId")?.takeUnless{it.isJsonNull}?.asString
   val rows=root.getAsJsonArray("items")?:error("MODEL_CATALOG_SCHEMA_INVALID")
   val seen=hashSetOf<String>()
   return rows.map {value->val r=value.asJsonObject
    val id=r.get("releaseId").asString;check(id.matches(Regex("[A-Za-z0-9_-]{1,128}")) && seen.add(id)){"MODEL_CATALOG_IDENTITY_INVALID"}
    check(r.get("status").asString in setOf("published","deprecated") && runCatching{java.time.Instant.parse(r.get("publishedAt").asString)}.isSuccess){"MODEL_CATALOG_NOT_PUBLISHED"}
    val revision=r.get("revision").asInt;val model=r.get("modelVersionId").asString
    check(revision>0 && model.matches(Regex("[a-f0-9]{24}"))){"MODEL_CATALOG_IDENTITY_INVALID"}
    val artifacts=r.getAsJsonArray("artifacts").map{a->val o=a.asJsonObject
     check(o.get("status").asString=="PUBLISHED" && o.get("manifestSha256").asString.matches(Regex("[a-f0-9]{64}"))){"MODEL_ARTIFACT_METADATA_INVALID"}
     ModelArtifactOption(o.get("artifactSetId").asString,o.get("inferenceFilesPresent").asBoolean,o.get("trainingFilesPresent").asBoolean)}
    PublishedModelOption(id,revision,model,id==current,artifacts,r.get("availability").asString)
   }
  }
 }
}
