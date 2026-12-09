package com.example.llamacppondevice.federated.inference
import com.google.gson.JsonObject
import com.google.gson.JsonArray
/** A local model.predict tool bound to verified manifest files, never an FL or remote-Tool grant. */
internal fun localAgentBinding(manifest:JsonObject):JsonObject {
 val out=JsonObject().apply{addProperty("schemaVersion","1.0.0");addProperty("toolId","model.predict");addProperty("provider","onnxruntime-cpu");addProperty("remoteToolAI","NOT_CONFIGURED")}
 for(key in listOf("serverId","recipientAccountId","deviceId","taskId","releaseId","modelVersionId","artifactSetId","manifestSha256")){
  val value=manifest.get(key);check(value!=null&&!value.isJsonNull&&value.asString.isNotBlank()){"AGENT_BINDING_SCOPE_REQUIRED"};out.add(key,value)
 }
 val files=manifest.getAsJsonArray("downloads").map{it.asJsonObject}
 val inference=inferenceArtifactPath(manifest)
 fun declared(path:String):JsonObject {val f=files.single{it.get("path").asString==path};check(f.get("sha256").asString.matches(Regex("[a-f0-9]{64}"))){"AGENT_FILE_SHA_REQUIRED"};return JsonObject().apply{add("path",f.get("path"));add("sha256",f.get("sha256"))}}
 out.add("inference",declared(inference))
 val preprocessing=files.filter{it.get("role").asString=="preprocessing-contract"}
 check(preprocessing.size==1){"AGENT_PREPROCESSING_CONTRACT_REQUIRED"};out.add("preprocessing",declared(preprocessing.single().get("path").asString))
 val mapping=files.filter{it.get("role").asString=="parameter-mapping"}
 check(mapping.isNotEmpty()){"AGENT_PARAMETER_MAPPING_REQUIRED"}
 out.add("parameterMappings",JsonArray().apply{mapping.sortedBy{it.get("path").asString}.forEach{add(declared(it.get("path").asString))}})
 return out
}
internal fun verifyLocalAgentBinding(saved:JsonObject,manifest:JsonObject){check(saved==localAgentBinding(manifest)){"AGENT_BUILD_REQUIRED_FOR_SELECTED_MODEL"}}
