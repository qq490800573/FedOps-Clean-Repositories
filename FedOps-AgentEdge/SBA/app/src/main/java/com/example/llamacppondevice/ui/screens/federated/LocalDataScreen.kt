package com.example.llamacppondevice.ui.screens.federated
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import com.example.llamacppondevice.federated.device.DeviceExecutionClient
import com.example.llamacppondevice.federated.web.FedOpsWebClientProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.llamacppondevice.ui.components.*
import com.example.llamacppondevice.viewmodel.FederatedLearningUiState

@Composable fun LocalDataScreen(state:FederatedLearningUiState,onImportDataset:()->Unit,onRefreshSources:()->Unit,onSelectDataset:(String)->Unit,modifier:Modifier=Modifier,onRefreshHealth:()->Unit=onRefreshSources) {
 val context=LocalContext.current
 val api=FedOpsWebClientProvider.apiClient
 val key=listOf(state.registryTaskId,state.releaseId,api.sessionMarker())
 val currentKey=rememberUpdatedState(key)
 val scope=rememberCoroutineScope()
 var localJob by remember{mutableStateOf<kotlinx.coroutines.Job?>(null)}
 var localRunning by remember(key){mutableStateOf(false)}
 var localProgress by remember(key,state.datasetUri){mutableStateOf("NOT_RUN")}
 var localResult by remember(key,state.datasetUri){mutableStateOf<String?>(null)}
 var agentProgress by remember(key){mutableStateOf("NOT_RUN")}
 var agentResult by remember(key){mutableStateOf<String?>(null)}
 var activeOperation by remember(key){mutableStateOf("LOCAL_TRAIN")}
 var agentRelease by remember(key){mutableStateOf(state.releaseId)}
 var agentArtifact by remember(key){mutableStateOf<String?>(null)}
 var agentCatalog by remember(key){mutableStateOf<List<DeviceExecutionClient.InstalledModelVersion>>(emptyList())}
 var catalogError by remember(key){mutableStateOf<String?>(null)}
 var evidenceStatus by remember(key,state.selectedDatasetId){mutableStateOf<String?>(null)}
 LaunchedEffect(key,state.datasetUri) {
  val uri=state.datasetUri ?: return@LaunchedEffect
  val task=state.registryTaskId ?: return@LaunchedEffect
  val release=state.releaseId ?: return@LaunchedEffect
  val saved=try {
   withContext(Dispatchers.IO){DeviceExecutionClient(context,api).savedLocalTrainResult(task,release,uri)}
  } catch(e:kotlinx.coroutines.CancellationException){throw e} catch(_:Exception){null}
  if(saved!=null && !localRunning && localProgress=="NOT_RUN"){
   localProgress="SUCCEEDED"
   localResult=saved.getAsJsonObject("metrics").toString()+" · checkpoint SHA256: "+saved.get("checkpointSha256").asString
  }
 }
 LaunchedEffect(key,state.selectedDatasetId,state.datasetUri) {
  val taskId=state.registryTaskId ?: return@LaunchedEffect
  val releaseId=state.releaseId ?: return@LaunchedEffect
  val client=DeviceExecutionClient(context,api)
  while (true) {
   evidenceStatus = try {
    withContext(Dispatchers.IO){client.savedSnapshotEvidence(taskId,releaseId,state.selectedDatasetId)}
     ?.get("status")?.asString
   } catch (error:kotlinx.coroutines.CancellationException) { throw error }
     catch (_:Exception) { "UNAVAILABLE" }
   kotlinx.coroutines.delay(60_000)
  }
 }
 LaunchedEffect(key) {
  val selected=state.registryTaskId
  if(!selected.isNullOrBlank())try {
   val versions=withContext(Dispatchers.IO){DeviceExecutionClient(context,api).installedModelVersions(selected)}
   if(currentKey.value==key)agentCatalog=versions
  } catch(error:kotlinx.coroutines.CancellationException){throw error}
    catch(error:Exception){if(currentKey.value==key)catalogError=error.message?:error.javaClass.simpleName}
 }

 DisposableEffect(key){onDispose{localJob?.cancel()}}

 LaunchedEffect(state.registryTaskId,state.releaseId){onRefreshSources()}
 fun runAgent(test:Boolean) {
  val taskId=state.registryTaskId;val releaseId=agentRelease;val dataset=state.datasetUri
  if(localRunning || taskId.isNullOrBlank() || releaseId.isNullOrBlank() || (test && dataset.isNullOrBlank()))return
  localRunning=true;activeOperation=if(test)"AGENT_TEST" else "AGENT_BUILD";agentProgress=if(test)"AGENT_TEST_RUNNING" else "AGENT_BUILD_RUNNING";agentResult=null
  localJob=scope.launch {
   try {
    val result=withContext(Dispatchers.IO) {
     val client=DeviceExecutionClient(context,api)
     val installed=client.installedForLocalData(taskId,releaseId,agentArtifact)
     if(test)client.testLocalAgent(installed,checkNotNull(dataset)) else client.buildLocalAgent(installed)
    }
    if(currentKey.value==key){agentProgress=result.get("status").asString;agentResult=result.toString()}
   } catch(error:kotlinx.coroutines.CancellationException) {
    if(currentKey.value==key)agentProgress="CANCELLED"
    throw error
   } catch(error:Exception) {
    if(currentKey.value==key){agentProgress="FAILED";agentResult=error.message?:error.javaClass.simpleName}
   } finally {if(currentKey.value==key)localRunning=false}
  }
 }
 FedOpsPage(modifier=modifier,scrollable=true) {
  Text("로컬 도구 / Local Train & Agent",style=MaterialTheme.typography.headlineSmall)
  Text("Raw user files can be imported before model installation. Bind to an installed Data Contract to validate samples. Importing never starts training.")
  FedOpsCard(Modifier.fillMaxWidth()) {Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
   Text("${state.localDataState} · ${state.providerStatus}")
   Text("Selected Dataset: ${state.selectedDatasetId ?: "Not selected"}")
   Text("Training Samples: ${state.localSampleCount ?: "Unknown"}")
   state.errorMessage?.let{Text(it,color=MaterialTheme.colorScheme.error)}
   evidenceStatus?.let { status ->
    Text(if(status=="VERIFIED") "Saved Snapshot numerical evidence verified" else "Saved Snapshot evidence: $status")
   }
   val dataBusy=localRunning || state.managerRunning || state.localDataState in setOf(com.example.llamacppondevice.federated.data.LocalDataState.IMPORTING,com.example.llamacppondevice.federated.data.LocalDataState.DATASET_SELECTED)
   Text("Select Data Source",style=MaterialTheme.typography.titleMedium)
   Text("Local Import and HealthCollector are independent. Choose one snapshot for training.")
   Text("Local Import",style=MaterialTheme.typography.titleMedium)
   Button(enabled=!dataBusy,onClick=onImportDataset){Text("Import Local Dataset")}
   for(source in state.dataSources.filter { it.sourceId in setOf("sba.local","sba.pending") }) {
    Text("${source.label} · ${source.sampleCount ?: "Unknown"} samples")
    Text(if(source.compatible)"COMPATIBLE" else source.reason)
    if(source.sourceId=="sba.pending") OutlinedButton(enabled=!dataBusy,onClick={onSelectDataset(source.id)}){Text("Bind imported data")}
    else if(source.compatible) OutlinedButton(enabled=!dataBusy,onClick={onSelectDataset(source.id)}){Text(if(state.selectedDatasetId==source.id)"Selected" else "Use local snapshot")}
   }
   HorizontalDivider()
   Text("HealthCollector",style=MaterialTheme.typography.titleMedium)
   OutlinedButton(enabled=!dataBusy,onClick=onRefreshHealth){Text("Discover / Refresh Health Data")}
   for(source in state.dataSources.filter { it.sourceId in setOf("healthcollector","sba.health-snapshot") }) {
    Text("${source.label} · ${source.sampleCount ?: "Unknown"} samples")
    Text("${source.sourceState} / ${source.datasetState} / ${source.contractState}")
    Text(if(source.compatible)"COMPATIBLE" else source.reason)
    if(source.compatible && source.sourceId=="healthcollector") OutlinedButton(enabled=!dataBusy,onClick={onSelectDataset(source.id)}){Text("Read Health Data")}
    if(source.sourceId=="sba.health-snapshot")Text(if(state.selectedDatasetId==source.id)"Selected health snapshot" else "Saved snapshot — read health data to refresh")
   }
   if(dataBusy)Text("Data selection locked during import or execution.")
   HorizontalDivider()
   Text("Installed Model Agent",style=MaterialTheme.typography.titleMedium)
   Text("Selected Release: ${agentRelease ?: "Select an installed Release"}. This selection does not change the Campaign or FL model.")
   PublishedModelVersionSelector(state.registryTaskId,agentRelease,!localRunning,agentCatalog){chosen->
    agentRelease=chosen;agentArtifact=null;agentResult=null;agentProgress="NOT_RUN"
   }
   val agentInstalled=agentCatalog.any{it.releaseId==agentRelease && (agentArtifact==null || it.artifactSetId==agentArtifact)}
   if(!agentInstalled)Text("Install this exact Release in Device Models before Build Agent. No other Release is substituted.")
   catalogError?.let{Text(it,color=MaterialTheme.colorScheme.error)}
   Text("Agent: $agentProgress")
   agentResult?.let{Text(it)}
   Text("Agent Test uses one selected local sample, without Local Train or Campaign. Input is revalidated for the selected model.")
   Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
    Button(enabled=!localRunning && agentInstalled,onClick={runAgent(false)}){Text("Build Agent")}
    OutlinedButton(enabled=!dataBusy && !state.datasetUri.isNullOrBlank() && agentInstalled,onClick={runAgent(true)}){Text("Agent Test")}
   }
   HorizontalDivider()
   Text("Independent Local Train Test",style=MaterialTheme.typography.titleMedium)
   Text("Runs one real Source batch on a private copy. No Flower, Campaign, or weight upload. The installed Bundle stays unchanged.")
   Text(localProgress)
   localResult?.let{Text(it)}
   Button(enabled=!dataBusy && !state.datasetUri.isNullOrBlank() && !state.releaseId.isNullOrBlank(),onClick={
    val taskId=state.registryTaskId
    val releaseId=state.releaseId
    val dataset=state.datasetUri
    if(!taskId.isNullOrBlank() && !releaseId.isNullOrBlank() && !dataset.isNullOrBlank()) {
     localRunning=true;activeOperation="LOCAL_TRAIN_FULL";localProgress="PREPARING";localResult=null
     localJob=scope.launch {
      try {
       val result=withContext(Dispatchers.IO) {
        val client=DeviceExecutionClient(context,api)
        val installed=client.installedForLocalData(taskId,releaseId)
        client.localTrainFull(installed,dataset){stage->
         if(currentKey.value==key)localProgress=stage
        }
       }
       if(currentKey.value==key){localProgress="SUCCEEDED";localResult=result.getAsJsonObject("metrics").toString()+" · checkpoint SHA256: "+result.get("checkpointSha256").asString}
      } catch(error:kotlinx.coroutines.CancellationException) {
       if(currentKey.value==key)localProgress="CANCELLED"
       throw error
      } catch(error:Exception) {
       if(currentKey.value==key){localProgress="FAILED";localResult=error.message?:error.javaClass.simpleName}
      } finally { if(currentKey.value==key)localRunning=false }
     }
    }
   }){Text("Run Local Train")}
   Button(enabled=!dataBusy && !state.datasetUri.isNullOrBlank() && !state.releaseId.isNullOrBlank(),onClick={
    val taskId=state.registryTaskId
    val releaseId=state.releaseId
    val dataset=state.datasetUri
    if(!taskId.isNullOrBlank() && !releaseId.isNullOrBlank() && !dataset.isNullOrBlank()) {
     localRunning=true;activeOperation="LOCAL_TRAIN";localProgress="PREPARING";localResult=null
     localJob=scope.launch {
      try {
       val result=withContext(Dispatchers.IO) {
        val client=DeviceExecutionClient(context,api)
        val installed=client.installedForLocalData(taskId,releaseId)
        client.localTrainTest(installed,dataset){stage->
         if(currentKey.value==key)localProgress=stage
        }
       }
       if(currentKey.value==key){localProgress="SUCCEEDED";localResult=result.getAsJsonObject("metrics").toString()+" · checkpoint SHA256: "+result.get("checkpointSha256").asString}
      } catch(error:kotlinx.coroutines.CancellationException) {
       if(currentKey.value==key)localProgress="CANCELLED"
       throw error
      } catch(error:Exception) {
       if(currentKey.value==key){localProgress="FAILED";localResult=error.message?:error.javaClass.simpleName}
      } finally { if(currentKey.value==key)localRunning=false }
     }
    }
   }){Text("Run Local Train Test")}
   if(localRunning)TextButton(onClick={localJob?.cancel()}){Text("Cancel ${activeOperation.replace('_',' ')}")}
  }}
 }
}
