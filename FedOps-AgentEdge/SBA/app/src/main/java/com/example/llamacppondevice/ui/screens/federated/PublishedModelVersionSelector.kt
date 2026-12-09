package com.example.llamacppondevice.ui.screens.federated
import androidx.compose.runtime.*
import androidx.compose.material3.*
import androidx.compose.foundation.layout.*
import com.example.llamacppondevice.federated.device.*
import com.example.llamacppondevice.federated.web.FedOpsWebClientProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
@Composable fun PublishedModelVersionSelector(taskId:String?,selected:String?,enabled:Boolean=true,
 installed:List<DeviceExecutionClient.InstalledModelVersion> = emptyList(),onSelect:(String)->Unit) {
 val api=FedOpsWebClientProvider.apiClient;val key=listOf(taskId,api.sessionMarker());val latest=rememberUpdatedState(key)
 var rows by remember(key){mutableStateOf<List<PublishedModelOption>>(emptyList())};var error by remember(key){mutableStateOf<String?>(null)}
 var loading by remember(key){mutableStateOf(false)};var refresh by remember(key){mutableIntStateOf(0)};var expanded by remember(key){mutableStateOf(false)}
 LaunchedEffect(key,refresh){if(taskId==null)return@LaunchedEffect;loading=true
  try{val values=withContext(Dispatchers.IO){PublishedModelCatalog(api).list(taskId)};if(latest.value==key){rows=values;error=null}}
  catch(e:kotlinx.coroutines.CancellationException){throw e}catch(e:Exception){if(latest.value==key)error=if(e is com.example.llamacppondevice.federated.web.FedOpsApiException)"Model versions HTTP ${e.statusCode}" else e.message}
  finally{if(latest.value==key)loading=false}}
 Column {TextButton(enabled=enabled&&!loading,onClick={expanded=true}){Text("모델 버전 선택 / Select Model Version")}
 TextButton(enabled=enabled&&!loading,onClick={refresh++}){Text("버전 새로고침 / Refresh Versions")}}
 Box {DropdownMenu(expanded=expanded,onDismissRequest={expanded=false}){
  for(row in rows)DropdownMenuItem(text={Text("${if(row.current)"Current Published" else "Historical Published"} R${row.revision} · ${row.modelVersionId}")},onClick={onSelect(row.releaseId);expanded=false})
  for(row in installed.filter{v->rows.none{it.releaseId==v.releaseId}})DropdownMenuItem(text={Text("Installed R${row.revision} · ${row.modelVersionId}")},onClick={onSelect(row.releaseId);expanded=false})
 }}
 if(loading)LinearProgressIndicator()
 error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
 rows.firstOrNull{it.releaseId==selected}?.let{row->
  Text("${if(row.current)"Current Published" else "Historical Published"} R${row.revision} · ModelVersion ${row.modelVersionId}")
  if(row.artifacts.isEmpty())Text("WAITING_OWNER_ARTIFACT_PUBLICATION — this exact Revision has no Published Android ArtifactSet.")
  for(a in row.artifacts)Text("ArtifactSet ${a.artifactSetId} · ${if(installed.any{it.releaseId==row.releaseId&&it.artifactSetId==a.artifactSetId&&it.modelVersionId==row.modelVersionId})"Installed (revalidated on use)" else "Not installed"} · Inference files ${a.inferenceFilesPresent} · Training files ${a.trainingFilesPresent}")
 }
}
