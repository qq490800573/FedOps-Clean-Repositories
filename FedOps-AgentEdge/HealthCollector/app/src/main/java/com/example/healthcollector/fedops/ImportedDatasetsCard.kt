package com.example.healthcollector.fedops
import android.net.Uri
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable fun ImportedDatasetsCard() {
 val context=LocalContext.current;val store=remember{ImportedDatasetStore(context)};val scope=rememberCoroutineScope()
 var selected by remember{mutableStateOf("")};var newId by remember{mutableStateOf("")};var message by remember{mutableStateOf("")};var version by remember{mutableIntStateOf(0)};var busy by remember{mutableStateOf(false)}
 var replacement by remember{mutableStateOf<Pair<String,Uri>?>(null)};var preview by remember{mutableStateOf("")}
 fun import(id:String,uri:Uri,confirmed:Boolean=false){scope.launch{busy=true;try{val result=withContext(Dispatchers.IO){store.import(id,uri,confirmed)};message="$id: ${result.getInt("sampleCount")} rows — IMPORTED_READY";version++}catch(e:Exception){if(e.message?.contains("IMPORT_REPLACEMENT_CONFIRMATION_REQUIRED")==true)replacement=id to uri else message=e.message.orEmpty()}finally{busy=false}}}
 val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null)import(selected,uri)}
 replacement?.let{pending->AlertDialog(onDismissRequest={replacement=null},title={Text("Confirm dataset replacement")},text={Text("Activate a new version of ${pending.first}? Previous data and import history will be retained.")},confirmButton={TextButton(onClick={replacement=null;import(pending.first,pending.second,true)}){Text("Confirm Replace")}},dismissButton={TextButton(onClick={replacement=null}){Text("Cancel")}})}
 Card {Column {
  Text("Imported Dataset Management")
  OutlinedTextField(value=newId,onValueChange={newId=it},label={Text("Dataset ID")},enabled=!busy)
  Button(onClick={selected=newId;picker.launch(arrayOf("text/csv","text/comma-separated-values","application/octet-stream"))},enabled=!busy && ImportedDatasetStore.isValidImportedDatasetId(newId)){Text("Import Dataset")}
  val ids=remember(version){
   val items=store.list()
   val catalog=(0 until items.length()).map{items.getJSONObject(it).getString("datasetId")}
   val inbox=java.io.File(context.filesDir,"fedops/import-inbox")
   val prepared=inbox.listFiles()?.filter{it.isFile && it.extension=="csv" && ImportedDatasetStore.isValidImportedDatasetId(it.nameWithoutExtension) && it.canonicalFile.parentFile==inbox.canonicalFile}?.map{it.nameWithoutExtension}.orEmpty()
   (catalog+prepared).distinct().sorted()
  }
  for(id in ids) {
   val d=remember(version,id){store.describe(id)}
   Text("$id · IMPORTED_DATASET")
   Text("${d.optString("status")} · ${d.optInt("sampleCount")} samples · DB rows ${d.optInt("databaseRowCount")}")
   Text("Last Import: ${d.optString("lastImport","—")} · ${d.optString("contractStatus","TASK_CONTRACT_REQUIRED")}")
   val prepared=java.io.File(context.filesDir,"fedops/import-inbox/$id.csv")
   Button(onClick={selected=id;picker.launch(arrayOf("text/csv","text/comma-separated-values","application/octet-stream"))},enabled=!busy){Text(if(d.optString("status")=="NOT_IMPORTED")"Import $id" else "Replace $id")}
   if(prepared.isFile && prepared.canonicalFile.parentFile==prepared.parentFile!!.canonicalFile) Button(onClick={import(id,Uri.fromFile(prepared))},enabled=!busy){Text("Import prepared $id")}
   TextButton(onClick={preview=d.toString(2)}){Text("Query $id")}
  }
  Button(onClick={version++},enabled=!busy){Text("Refresh Datasets")}
  if(message.isNotBlank())Text(message)
  if(preview.isNotBlank()) {Text("Dataset Schema / Version / First 5 Records");Text(preview)}
 }}
}
