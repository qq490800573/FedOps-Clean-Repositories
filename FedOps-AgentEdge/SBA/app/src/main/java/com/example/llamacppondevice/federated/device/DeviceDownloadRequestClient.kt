package com.example.llamacppondevice.federated.device

import com.example.llamacppondevice.BuildConfig
import com.example.llamacppondevice.federated.web.*
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** Uses the same authenticated Main transport. Device capabilities are reports, never certification. */
class DeviceDownloadRequestClient(private val api:FedOpsWebApiClient=FedOpsWebClientProvider.apiClient,
 private val ortVersion:()->String={ai.onnxruntime.OrtEnvironment.getEnvironment().version},
 private val trainingAvailable:()->Boolean={ai.onnxruntime.OrtEnvironment.getEnvironment().isTrainingEnabled}) {
 private val marker=api.sessionMarker()
 private fun root(taskId:String):String { api.requireSession(marker);require(taskId.matches(Regex("[a-f0-9]{24}")));return "/fedops/api/task-releases/tasks/$taskId/model-access" }
 private fun headers(deviceId:String):Map<String,String>{require(deviceId.matches(Regex("device-[a-f0-9]{64}")));return mapOf("X-FedOps-Device-ID" to deviceId)}
 private fun read(response:FedOpsWebApiClient.Response):JsonObject {
  api.requireSession(marker)
  val result=runCatching{JsonParser.parseString(response.body).asJsonObject}.getOrNull()
  if(!response.isSuccessful)throw FedOpsApiException(response.code,result?.get("code")?.asString ?: "DOWNLOAD_REQUEST_FAILED")
  return checkNotNull(result)
 }
 suspend fun list(taskId:String,accountId:String,deviceId:String,releaseId:String?=null):JsonObject {
  if(releaseId!=null)require(releaseId.matches(Regex("[A-Za-z0-9_-]{1,128}")))
  val releaseQuery=releaseId?.let{"&releaseId="+java.net.URLEncoder.encode(it,"UTF-8")} ?: ""
  api.requireSession(marker);val result=read(api.get(root(taskId)+"?deviceId=$deviceId"+releaseQuery,headers(deviceId)))
  if(releaseId!=null)check(result.get("releaseId")?.asString==releaseId){"DOWNLOAD_RELEASE_SCOPE_MISMATCH"}
  check(result.get("taskId").asString==taskId && result.get("recipientAccountId").asString==accountId)
  result.getAsJsonArray("items").forEach{val row=it.asJsonObject;check(row.get("accountId").asString==accountId&&row.get("deviceId").asString==deviceId&&row.get("taskId").asString==taskId);validateDeliveryProjection(row)}
  return result
 }
 suspend fun request(taskId:String,deviceId:String,retry:Boolean,releaseId:String?=null,repairInstallation:Boolean=false):JsonObject {
  if(releaseId!=null)require(releaseId.matches(Regex("[A-Za-z0-9_-]{1,128}")))
  api.requireSession(marker)
  val runtime=JsonObject().apply{addProperty("applicationAbi",BuildConfig.FEDOPS_ANDROID_RUNTIME_ABI);addProperty("ortVersion",ortVersion());addProperty("trainingApiAvailable",trainingAvailable())}
  val body=JsonObject().apply{addProperty("deviceId",deviceId);add("runtime",runtime);addProperty("retry",retry);if(repairInstallation)addProperty("repairInstallation",true);if(releaseId!=null)addProperty("releaseId",releaseId)}
  return read(api.postJson(root(taskId),body.toString(),headers(deviceId))).also {row->
   check(row.get("taskId")?.asString==taskId && row.get("deviceId")?.asString==deviceId){"DOWNLOAD_REQUEST_SCOPE_MISMATCH"}
   if(releaseId!=null)check(row.getAsJsonObject("binding").get("releaseId")?.asString==releaseId){"DOWNLOAD_RELEASE_SCOPE_MISMATCH"}
  }
 }
 suspend fun manifest(taskId:String,accountId:String,deviceId:String,requestId:String,serverId:String):JsonObject {
  api.requireSession(marker)
  require(requestId.matches(Regex("download-[a-f0-9]{64}")))
  return read(api.get(root(taskId)+"/$requestId/manifest",headers(deviceId))).also{
   SourceDeliveryManifest.validate(it,SourceDeliveryScope(serverId,accountId,taskId,deviceId));SourceDeliveryManifest.validateRuntime(it,BuildConfig.FEDOPS_ANDROID_RUNTIME_ABI,ortVersion());check(it.get("requestId").asString==requestId)
  }
 }
 suspend fun progress(taskId:String,deviceId:String,requestId:String,manifest:JsonObject,stage:String,completed:Int):JsonObject {
  require(requestId.matches(Regex("download-[a-f0-9]{64}")))
  val body=JsonObject().apply{addProperty("stage",stage);add("manifestSha256",manifest.get("manifestSha256"));addProperty("completedFiles",completed);addProperty("totalFiles",manifest.getAsJsonArray("downloads").size())}
  return read(api.postJson(root(taskId)+"/$requestId/progress",body.toString(),headers(deviceId)))
 }
 suspend fun installed(taskId:String,deviceId:String,requestId:String,manifest:JsonObject):JsonObject {
  require(requestId.matches(Regex("download-[a-f0-9]{64}")))
  val body=JsonObject().apply{add("manifestSha256",manifest.get("manifestSha256"));addProperty("fileCount",manifest.getAsJsonArray("downloads").size())}
  return read(api.postJson(root(taskId)+"/$requestId/installed",body.toString(),headers(deviceId)))
 }
 /** One installation-report sequence for fresh installs and saved-file retries. Never authorizes FL. */
 suspend fun confirmInstallation(taskId:String,accountId:String,deviceId:String,requestId:String,
  manifest:JsonObject,verifyLocal:suspend()->Unit,reportPresence:suspend()->Unit):JsonObject {
  api.requireSession(marker)
  check(manifest.get("requestId")?.asString==requestId) { "INSTALLATION_REQUEST_SCOPE_MISMATCH" }
  val server=manifest.get("serverId").asString
  SourceDeliveryManifest.validateInstalled(manifest,SourceDeliveryScope(server,accountId,taskId,deviceId))
  verifyLocal();api.requireSession(marker)
  reportPresence();api.requireSession(marker)
  val receipt=installed(taskId,deviceId,requestId,manifest)
  check(receipt.get("requestId")?.asString==requestId && receipt.get("taskId")?.asString==taskId &&
   receipt.get("accountId")?.asString==accountId && receipt.get("deviceId")?.asString==deviceId) { "INSTALLATION_RECEIPT_SCOPE_MISMATCH" }
  val binding=receipt.getAsJsonObject("binding")
  for(k in listOf("serverId","releaseId","artifactSetId","artifactSetManifestSha256"))
   check(binding.get(k)==manifest.get(k)) { "INSTALLATION_RECEIPT_BINDING_MISMATCH" }
  validateDeliveryProjection(receipt)
  return receipt
 }

}
