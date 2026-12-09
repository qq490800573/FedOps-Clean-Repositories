package com.example.healthcollector.fedops
import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import com.fedops.data.FileTensorSource
import com.example.healthcollector.database.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
/** Existing importer owns files and the additive Room catalog; callers never write database records. */
class ImportedDatasetStore(private val context:Context) {
 companion object {
  fun isValidImportedDatasetId(id:String):Boolean=id.matches(Regex("[a-zA-Z0-9][a-zA-Z0-9_-]{0,95}")) && !id.equals("ecg",ignoreCase=true)
  fun discoveryDescriptor(value:JSONObject):JSONObject=JSONObject(value.toString()).apply{remove("preview")}
  fun assertReplacementAllowed(previousSha:String?,newSha:String,confirmed:Boolean) {if(previousSha!=null && previousSha!=newSha && !confirmed)error("IMPORT_REPLACEMENT_CONFIRMATION_REQUIRED")}
 }
 private val root=File(context.filesDir,"fedops/imported-datasets").apply{mkdirs()}
 private val db=AppDatabase.getInstance(context)
 private fun valid(id:String){require(isValidImportedDatasetId(id)){"INVALID_IMPORTED_DATASET_ID"}}
 fun import(id:String,uri:Uri,confirmReplace:Boolean=false):JSONObject=runBlocking(Dispatchers.IO) {
  valid(id);val temp=File(root,"import-${java.util.UUID.randomUUID()}.tmp")
  try {
   context.contentResolver.openInputStream(uri)!!.use{input->temp.outputStream().use{output->val buffer=ByteArray(8192);var bytes=0;while(true){val n=input.read(buffer);if(n<0)break;bytes+=n;require(bytes<=8*1024*1024){"DATA_SOURCE_TOO_LARGE"};output.write(buffer,0,n)}}}
   val rows=FileTensorSource.csv(temp.readText());val header=rows.first()
   require(header.isNotEmpty() && header.all{it.isNotBlank()} && header.distinct().size==header.size && rows.size>1){"DATA_CONTRACT_MISMATCH: invalid CSV schema"}
   require(rows.drop(1).all{it.size==header.size}){"DATA_CONTRACT_MISMATCH: CSV row width"}
   val sha=FileTensorSource.fileSha(temp);val version="$id-$sha";val dao=db.importedDatasetDao();val current=dao.active(id)
   val previousSha=current?.sha256 ?: File(root,"$id.csv").takeIf{it.isFile}?.let{FileTensorSource.fileSha(it)}
   assertReplacementAllowed(previousSha,sha,confirmReplace)
   val file=File(root,"$version.csv")
   if(file.exists())require(FileTensorSource.fileSha(file)==sha){"IMPORT_INTEGRITY_FAILED"}else check(temp.renameTo(file))
   val schema=JSONObject().put("columns",JSONArray(header)).put("units","not-declared-by-input-package").put("samplingRate","not-declared").put("windowSemantics","requires-source-contract").put("origin","user-imported-offline-dataset-not-device-collected")
   db.runInTransaction {
    if(dao.version(version)==null){
     dao.insert(ImportedDatasetEntity(version,id,file.path,sha,rows.size-1,java.time.Instant.now().toString(),schema.toString(),"IMPORTED_DATASET",false))
     dao.insertRows(rows.drop(1).mapIndexed{i,row->ImportedDatasetSampleEntity(version,i,JSONObject().apply{header.forEachIndexed{k,name->put(name,row[k])}}.toString())})
    }
    require(dao.count(version)==rows.size-1){"IMPORT_DATABASE_COUNT_MISMATCH"}
    dao.deactivate(id);dao.activate(version)
   }
   describe(id)
  } finally {temp.delete()}
 }
 fun describe(id:String):JSONObject=runBlocking(Dispatchers.IO) {
  valid(id);val record=db.importedDatasetDao().active(id)
  if(record==null)JSONObject().put("datasetId",id).put("sourceType","IMPORTED_DATASET").put("status","NOT_IMPORTED").put("sampleCount",0)
  else {
   val file=File(record.filePath);val count=db.importedDatasetDao().count(record.versionId)
   val ok=file.isFile && FileTensorSource.fileSha(file)==record.sha256 && count==record.sampleCount
   JSONObject().put("datasetId",id).put("sourceId","healthcollector.imported").put("sourceType",record.sourceType).put("version",record.versionId).put("status",if(ok)"IMPORTED_READY" else "IMPORT_INTEGRITY_FAILED").put("sampleCount",record.sampleCount).put("databaseRowCount",count).put("lastImport",record.importedAt).put("sha256",record.sha256).put("schema",JSONObject(record.schemaJson)).put("contractStatus","TASK_CONTRACT_REQUIRED").put("preview",JSONArray(db.importedDatasetDao().preview(record.versionId).map{JSONObject(it)}))
  }
 }
 fun list():JSONArray=runBlocking(Dispatchers.IO) { JSONArray().apply {
  for(id in db.importedDatasetDao().activeDatasetIds())put(discoveryDescriptor(describe(id)).apply {
   if(optString("status")=="IMPORTED_READY")put("rawCsvContract",com.fedops.data.HealthRawCsvContract.protocol)
  })
 } }
 fun exportRawCsv(request:JSONObject):File=runBlocking(Dispatchers.IO) {
  val id=request.getString("datasetId");valid(id)
  val state=discoveryDescriptor(describe(id)).put("rawCsvContract",com.fedops.data.HealthRawCsvContract.protocol)
  require(com.fedops.data.HealthRawCsvContract.matches(request.getJSONObject("contract"),state)){"DATA_CONTRACT_MISMATCH: raw CSV declaration"}
  val record=checkNotNull(db.importedDatasetDao().active(id));require(record.versionId==state.getString("version") && record.sha256==state.getString("sha256")){"HEALTH_SOURCE_CHANGED"}
  val source=File(record.filePath).canonicalFile;require(source.parentFile==root.canonicalFile && source.isFile && source.length() in 1..(8L*1024*1024) && FileTensorSource.fileSha(source)==record.sha256){"IMPORT_INTEGRITY_FAILED"}
  val cache=File(context.cacheDir,"fedops_datasets").apply{mkdirs()};val output=File(cache,"raw-${java.util.UUID.randomUUID()}.csv")
  try {source.copyTo(output,overwrite=false);require(FileTensorSource.fileSha(output)==record.sha256 && db.importedDatasetDao().active(id)?.versionId==record.versionId){"HEALTH_SOURCE_CHANGED"};output}
  catch(e:Exception){output.delete();throw e}
 }
 fun export(request:JSONObject):File=runBlocking(Dispatchers.IO) {
  val id=request.getString("datasetId");valid(id);val state=describe(id);require(state.getString("status")=="IMPORTED_READY"){"MISSING_LOCAL_SAMPLES or IMPORT_INTEGRITY_FAILED"}
  val record=checkNotNull(db.importedDatasetDao().active(id));val contract=request.getJSONObject("contract")
  require(contract.getJSONObject("data").getJSONObject("sourceMapping").getString("datasetId")==id){"DATA_CONTRACT_MISMATCH: dataset binding"}
  val input=File(record.filePath).canonicalFile
  require(input.parentFile==root.canonicalFile && input.isFile && FileTensorSource.fileSha(input)==record.sha256){"IMPORT_INTEGRITY_FAILED"}
  val text=FileTensorSource(input,"healthcollector.imported",id).openPreparedCsv(id,contract)
  require(FileTensorSource.fileSha(input)==record.sha256 && db.importedDatasetDao().active(id)?.versionId==record.versionId){"HEALTH_SOURCE_CHANGED"}
  val cache=File(context.cacheDir,"fedops_datasets").apply{mkdirs()}
  val bytes=text.toByteArray(Charsets.UTF_8)
  val output=File(cache,"tensor-${FileTensorSource.sha(bytes)}.json")
  val staged=File.createTempFile("tensor-export-", ".tmp",cache)
  try {
   staged.writeBytes(bytes)
   java.nio.file.Files.move(staged.toPath(),output.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,
    java.nio.file.StandardCopyOption.REPLACE_EXISTING)
   output
  } finally { staged.delete() }
 }
}
