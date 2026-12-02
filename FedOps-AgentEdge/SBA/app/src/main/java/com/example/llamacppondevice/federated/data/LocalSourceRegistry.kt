package com.example.llamacppondevice.federated.data
import java.io.File
import org.json.JSONObject
/** Display options are discovered from installed-task files and authorized provider capabilities. */
enum class LocalDataState { SOURCE_NOT_FOUND,SOURCE_AVAILABLE,PERMISSION_REQUIRED,DATASET_NOT_IMPORTED,IMPORTING,IMPORTED,CONTRACT_PENDING,CONTRACT_COMPATIBLE,CONTRACT_INCOMPATIBLE,DATASET_SELECTED,DATA_READY,IMPORT_FAILED }
data class LocalDatasetOption(val id:String,val sourceId:String,val label:String,val sampleCount:Int?,val compatible:Boolean,val reason:String="",val sourceState:LocalDataState=LocalDataState.SOURCE_AVAILABLE,val datasetState:LocalDataState=LocalDataState.IMPORTED) {
 val contractState get()=if(datasetState==LocalDataState.CONTRACT_PENDING)LocalDataState.CONTRACT_PENDING else if(compatible)LocalDataState.CONTRACT_COMPATIBLE else LocalDataState.CONTRACT_INCOMPATIBLE
}
object LocalSourceRegistry {
 val localImportMimeTypes=arrayOf("application/json","application/zip","text/csv","text/comma-separated-values","application/octet-stream")
 fun partition(manifestSha:String)=com.fedops.data.FileTensorSource.sha(manifestSha.toByteArray())
 fun payload(root:File,name:String):File {require(name==File(name).name && !name.startsWith(".")){"IMPORT_INTEGRITY_FAILED: path"};return File(root,name)}
 fun validatePayload(file:File,expectedSha:String,declaration:JSONObject):Int {
  require(file.isFile && com.fedops.data.FileTensorSource.fileSha(file)==expectedSha){"IMPORT_INTEGRITY_FAILED"}
  return LocalTensorSnapshot.openFile(file,declaration).samples("train").size
 }
 fun discoverLocal(root:File,declaration:JSONObject):List<LocalDatasetOption> = root.listFiles()?.filter{it.name.startsWith("dataset-")&&it.extension=="json"}?.map { metadata->
  var id=metadata.name;var label=id;var loaded=false
  try {
   val d=JSONObject(metadata.readText());id=d.getString("datasetId");label=d.getString("label");val fileName=d.getString("payloadFile");val sha=d.getString("payloadSha256");loaded=true
   val n=validatePayload(payload(root,fileName),sha,declaration);LocalDatasetOption(id,if(d.optString("origin")=="healthcollector") "sba.health-snapshot" else "sba.local",label,n,true)
  }catch(e:Exception){LocalDatasetOption(id,"sba.local",label,null,false,if(!loaded||e.message?.contains("IMPORT_INTEGRITY_FAILED")==true)"IMPORT_INTEGRITY_FAILED" else "DATA_CONTRACT_MISMATCH: ${e.message}")}
 } ?: emptyList()
 fun pendingLocal(files:List<File>):List<LocalDatasetOption> = files.map { file ->
  val format=file.extension.uppercase()
  LocalDatasetOption("pending:"+file.name,"sba.pending","Raw $format · "+file.name.take(12),null,false,
   "FORMAT_RECOGNIZED; bind to an authenticated installed model to parse and validate",datasetState=LocalDataState.CONTRACT_PENDING)
 }
 fun healthWithoutContract(capabilities:JSONObject):List<LocalDatasetOption> {
  val items=capabilities.optJSONArray("datasets")?:org.json.JSONArray()
  return List(items.length()){i->val d=items.getJSONObject(i);LocalDatasetOption("health:"+d.getString("datasetId"),"healthcollector",d.getString("datasetId"),if(d.has("sampleCount"))d.getInt("sampleCount")else null,false,"DATA_CONTRACT_UNAVAILABLE: select the authenticated current installation",datasetState=if(d.optString("status")=="IMPORTED_READY")LocalDataState.IMPORTED else LocalDataState.DATASET_NOT_IMPORTED)}
 }
 fun discoverHealth(capabilities:JSONObject,declaration:JSONObject):List<LocalDatasetOption> {
  val mapping=declaration.getJSONObject("data").optJSONObject("sourceMapping")
  val items=capabilities.optJSONArray("datasets")?:org.json.JSONArray()
  return List(items.length()){i->val d=items.getJSONObject(i);val id=d.getString("datasetId");val available=d.optString("status") in setOf("AVAILABLE","IMPORTED_READY");val match=available&&(mapping?.optString("datasetId")==id || com.fedops.data.HealthRawCsvContract.matches(declaration,d))
   LocalDatasetOption("health:$id","healthcollector",id,if(d.has("sampleCount"))d.getInt("sampleCount")else null,match,if(!available)"MISSING_LOCAL_SAMPLES" else if(!match)"DATA_CONTRACT_MISMATCH: declared source mapping required" else "Contract is revalidated by provider before binding",datasetState=if(available)LocalDataState.IMPORTED else LocalDataState.DATASET_NOT_IMPORTED)}
 }
}
