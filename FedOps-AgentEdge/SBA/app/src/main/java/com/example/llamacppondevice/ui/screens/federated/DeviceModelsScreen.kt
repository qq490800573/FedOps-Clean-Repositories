package com.example.llamacppondevice.ui.screens.federated

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.llamacppondevice.federated.device.*
import com.example.llamacppondevice.federated.device.status.*
import com.example.llamacppondevice.federated.web.FedOpsWebClientProvider
import com.example.llamacppondevice.ui.components.FedOpsCard
import com.example.llamacppondevice.ui.components.FedOpsPage
import com.example.llamacppondevice.viewmodel.*
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

@Composable
fun DeviceModelsScreen(state:FederatedLearningUiState,deviceStatus:DeviceStatusState,
 localCapabilities:DeviceLocalCapabilities,onRefreshStatus:()->Unit,modifier:Modifier=Modifier) {
 val context=LocalContext.current
 val session=deviceStatus.scope
 val task=state.registryTaskId
 var selectedRelease by remember(task,state.releaseId){mutableStateOf(state.releaseId)}
 val key="${session?.storageKey}:$task:${selectedRelease}"
 val scope=rememberCoroutineScope()
 val currentKey=rememberUpdatedState(key)
 var registration by remember(key){mutableStateOf<JsonObject?>(null)}
 var request by remember(key){mutableStateOf<JsonObject?>(null)}
 var manifest by remember(key){mutableStateOf<JsonObject?>(null)}
 var listing by remember(key){mutableStateOf<JsonObject?>(null)}
 var phase by remember(key){mutableStateOf("NOT_REQUESTED")}
 var message by remember(key){mutableStateOf<String?>(null)}
 var busy by remember(key){mutableStateOf(false)}
 var progress by remember(key){mutableStateOf("")}
 var refresh by remember(key){mutableIntStateOf(0)}
 var details by remember(key){mutableStateOf(false)}
 var statusFresh by remember(key){mutableStateOf(false)}
 var localVerified by remember(key){mutableStateOf(false)}
 var localObserved by remember(key){mutableStateOf(false)}
 var repairMissing by remember(key){mutableStateOf(false)}
 var evidenceAvailable by remember(key){mutableStateOf(false)}
 var legacy by remember(key){mutableStateOf<JsonObject?>(null)}
 val client=remember(key){DeviceDownloadRequestClient()}
 val repo=remember(key){PublishedDeviceReleaseRepository(context,installationScope=session?.storageKey,currentSourceScope={registration?.let{r->session?.let{SourceDeliveryScope(r.get("serverId").asString,it.accountUserId,task?:"",r.get("deviceId").asString)}}})}
 fun unchanged()=currentKey.value==key
 suspend fun reload() {
  val active=session?:return
  val selectedTask=task?:return
  busy=true;message=null;statusFresh=false;repairMissing=false
  var stage="Device registration"
  try {
   // My Tasks may have registered a different Task during sign-in. Use the
   // existing server-authorized registration API for this selected Task only.
   // Registration is presence/identity, never model-download or FL permission.
   val presenceClient=DevicePresenceClient(context,FedOpsWebClientProvider.apiClient)
   val found=presenceClient.lookup(selectedTask,active.accountUserId)
       ?: presenceClient.report(selectedTask,active.accountUserId,localCapabilities,null,null)
   if(!unchanged())return
   registration=found
   stage="Model Access status"
   val rows=client.list(selectedTask,active.accountUserId,found.get("deviceId").asString,selectedRelease)
   if(!unchanged())return
   check(rows.get("serverId")==found.get("serverId")){"DOWNLOAD_SERVER_SCOPE_MISMATCH"}
   listing=rows
   check(rows.get("releaseId")?.asString==selectedRelease){"ASSIGNED_RELEASE_DELIVERY_UNAVAILABLE: the selected Release was not resolved; no newer Release is substituted."}
   val candidates=rows.getAsJsonArray("items").map{it.asJsonObject}.filter{
    it.getAsJsonObject("binding").get("releaseId")==rows.get("releaseId") && it.getAsJsonObject("binding").get("artifactSetId")==rows.get("artifactSetId")}
   for(row in candidates) {
    val binding=row.getAsJsonObject("binding")
    check(binding.get("serverId")==rows.get("serverId") && binding.get("artifactSetManifestSha256")==rows.get("artifactSetDigest")) {"DOWNLOAD_ARTIFACT_SCOPE_MISMATCH"}
   }
   check(candidates.size<=1){"DOWNLOAD_REQUEST_AMBIGUOUS"}
   // A failed online refresh must not erase a previously hash-verified local bundle.
   manifest?.let { previous ->
    if(!currentArtifactMatchesInstallation(rows,previous)) {
     manifest=null;localVerified=false;localObserved=false;evidenceAvailable=false
    }
   }
   request=candidates.singleOrNull()
   phase=request?.getAsJsonObject("modelAccess")?.get("state")?.asString?:rows.getAsJsonObject("modelAccess").get("state").asString
   message=request?.get("reason")?.takeUnless{it.isJsonNull}?.asString ?: rows.getAsJsonArray("reasonCodes").joinToString(" · "){it.asString}.takeIf{it.isNotEmpty()}
   if(request?.getAsJsonObject("modelAccess")?.get("downloadStatus")?.asString=="DOWNLOAD_AUTHORIZED" && request?.let(::installationReportRequired)==false) {
    stage="Installed bundle verification"
    val remote=client.manifest(selectedTask,active.accountUserId,found.get("deviceId").asString,request!!.get("requestId").asString,found.get("serverId").asString)
    if(!unchanged())return
    manifest=remote
    val expected=SourceDeliveryScope(found.get("serverId").asString,active.accountUserId,selectedTask,found.get("deviceId").asString)
    val installed=withContext(Dispatchers.IO){repo.installedSourceBound(remote,expected)!=null}
    if(unchanged()) {
     localVerified=installed;localObserved=true
     if(!installed)phase="DOWNLOAD_AUTHORIZED"
     else {
      val execution=DeviceExecutionClient(context);val installedScope=execution.installed(selectedTask,checkNotNull(selectedRelease))
      evidenceAvailable=withContext(Dispatchers.IO){execution.hasVerification(installedScope)}
      if(phase=="EXECUTION_READY") {execution.runtimePreflight(installedScope);execution.requireExecution(installedScope)}
     }
    }
   }
   // Download expiry does not delete a verified installation or authorize its execution.
   if(!localVerified) {
    val retained=try { DeviceExecutionClient(context).installedForLocalData(selectedTask,checkNotNull(selectedRelease),rows.get("artifactSetId")?.asString) }
    catch(e:CancellationException){throw e}
    catch(e:Exception){
     if(unchanged() && e.message=="INSTALLED_BUNDLE_NOT_FOUND_FOR_CURRENT_SCOPE") {repairMissing=true;localObserved=true}
     null
    }
    if(retained!=null && unchanged() && currentArtifactMatchesInstallation(rows,retained.manifest)) {
     manifest=retained.manifest;localVerified=true;localObserved=true
     evidenceAvailable=withContext(Dispatchers.IO){DeviceExecutionClient(context).hasVerification(retained)}
     val downloadState=phase
     if(request?.getAsJsonObject("deliveryStatus")?.getAsJsonObject("preFl")?.get("executionReady")?.asBoolean==true) {
      stage="Runtime execution preflight"
      val execution=DeviceExecutionClient(context)
      execution.runtimePreflight(retained)
      execution.requireExecution(retained)
     }
     if(phase!="EXECUTION_READY")phase="EXECUTION_BLOCKED"
     message="INSTALLED_VERIFIED retained. Current access state: $downloadState. Local data preparation does not renew download grants or approve execution."
    }
   }
   if(unchanged()) { statusFresh=true;phase=deliveryPhase(request?.getAsJsonObject("deliveryStatus"),phase,localVerified) }
  }catch(e:CancellationException){throw e}catch(e:Exception){if(unchanged()){statusFresh=false;phase=if(localVerified)"EXECUTION_BLOCKED" else "FAILED";message=deliveryFailure(stage,e)}}finally{if(unchanged())busy=false}
 }
 LaunchedEffect(key,refresh){reload()}
 fun repairAllowed():Boolean {
  return statusFresh && repairMissing && !localVerified && !state.managerRunning &&
   state.participationApproved && listing?.get("artifactStatus")?.asString=="published" &&
   request?.let(::hasVerifiedRepairReceipt)==true
 }
 suspend fun repair() {
  if(!repairAllowed() || busy)return
  val active=session?:return;val selectedTask=task?:return;val device=registration?:return
  val release=selectedRelease?:return
  busy=true;message=null
  try {
   val rows=client.list(selectedTask,active.accountUserId,device.get("deviceId").asString,release)
   if(!unchanged())return
   check(rows.get("serverId")==device.get("serverId") && rows.get("releaseId")?.asString==release && rows.get("artifactStatus")?.asString=="published") {"REPAIR_SCOPE_MISMATCH"}
   val previous=checkNotNull(request)
   val row=rows.getAsJsonArray("items").map{it.asJsonObject}.single{it.get("requestId")==previous.get("requestId")}
   check(row.getAsJsonObject("binding")==previous.getAsJsonObject("binding")){"REPAIR_BINDING_CHANGED"}
   check(hasVerifiedRepairReceipt(row)){"REPAIR_AUTHORIZATION_REQUIRED"}
   try {
    DeviceExecutionClient(context).installedForLocalData(selectedTask,release,rows.get("artifactSetId").asString)
    error("REPAIR_NOT_REQUIRED")
   } catch(e:CancellationException){throw e} catch(e:Exception){
    if(e.message!="INSTALLED_BUNDLE_NOT_FOUND_FOR_CURRENT_SCOPE")throw e
   }
   if(!unchanged())return
   check(!state.managerRunning){"REPAIR_CLIENT_RUNNING"}
   client.request(selectedTask,device.get("deviceId").asString,true,release,repairInstallation=true)
   if(unchanged()){manifest=null;localVerified=false;repairMissing=false;evidenceAvailable=false;refresh++}
  }catch(e:CancellationException){throw e}catch(e:Exception){if(unchanged()){statusFresh=false;message=deliveryFailure("Repair Installation",e)}}finally{if(unchanged())busy=false}
 }

 suspend fun primary() {
  val active=session?:return;val selectedTask=task?:return;val device=registration?:run{onRefreshStatus();refresh++;return}
  val previous=deliveryPhase(request?.getAsJsonObject("deliveryStatus"),phase,localVerified);busy=true;message=null
  var stage="Model Access"
  try {
   when(previous) {
    "NOT_REQUESTED","EXPIRED" -> {
     val next=client.request(selectedTask,device.get("deviceId").asString,previous!="NOT_REQUESTED",selectedRelease)
     if(unchanged()){request=next;refresh++}
    }
    "DOWNLOAD_AUTHORIZED" -> {
     val selected=checkNotNull(request)
     val requestId=selected.get("requestId").asString
     stage="Download Manifest validation"
     val remote=client.manifest(selectedTask,active.accountUserId,device.get("deviceId").asString,requestId,device.get("serverId").asString)
     if(!unchanged())return
     val binding=selected.getAsJsonObject("binding")
     for(field in listOf("releaseId","artifactSetId","artifactSetManifestSha256")) {
      check(remote.get(field)==binding.get(field)) {"DOWNLOAD_MANIFEST_BINDING_MISMATCH: $field"}
     }
     manifest=remote
     stage="Bundle download and installation"
     val expected=SourceDeliveryScope(device.get("serverId").asString,active.accountUserId,selectedTask,device.get("deviceId").asString)
     client.progress(selectedTask,device.get("deviceId").asString,request!!.get("requestId").asString,remote,"DOWNLOADING",0)
     phase="DOWNLOADING"
     repo.install(remote,selectedTask,expected){stage,done,total->if(unchanged()){phase=stage;progress="$done/$total files"}}
     if(!unchanged())return
     // Report only after the real installer has committed and reverified every declared file.
     checkNotNull(withContext(Dispatchers.IO){repo.installedSourceBound(remote,expected)});localVerified=true;localObserved=true
     client.progress(selectedTask,device.get("deviceId").asString,request!!.get("requestId").asString,remote,"VERIFYING",remote.getAsJsonArray("downloads").size())
     client.confirmInstallation(selectedTask,active.accountUserId,device.get("deviceId").asString,request!!.get("requestId").asString,remote,
      verifyLocal={withContext(Dispatchers.IO){checkNotNull(repo.installedSourceBound(remote,expected))}},
      reportPresence={DevicePresenceClient(context,FedOpsWebClientProvider.apiClient).report(selectedTask,active.accountUserId,localCapabilities,remote,device.get("deviceId").asString);Unit})
     if(unchanged()){progress="Local Files Ready — SHA256 verified";refresh++}
    }
    "INSTALLED_VERIFIED","EXECUTION_BLOCKED","EXECUTION_READY" -> {
     val execution=DeviceExecutionClient(context)
     val installed=execution.installedForLocalData(selectedTask,checkNotNull(selectedRelease))
     check(installed.manifest.get("requestId")==request?.get("requestId")) { "MODEL_ACCESS_SCOPE_MISMATCH" }
     if(request?.let(::installationReportRequired)==true) {
      client.confirmInstallation(selectedTask,active.accountUserId,device.get("deviceId").asString,request!!.get("requestId").asString,installed.manifest,
       verifyLocal={withContext(Dispatchers.IO){SourceDeliveryInstaller.verify(installed.directory,installed.manifest)}},
       reportPresence={DevicePresenceClient(context,FedOpsWebClientProvider.apiClient).report(selectedTask,active.accountUserId,localCapabilities,installed.manifest,device.get("deviceId").asString);Unit})
      refresh++
     }
     val report=withContext(Dispatchers.IO){execution.runtimePreflight(installed)}
     if(phase=="EXECUTION_READY") {execution.requireExecution(installed);message="Execution Ready. Use the existing Task Training entry with an admitted Campaign; no training was started."}
     else {
      // Local diagnosis remains available even while the production evidence API is disabled.
      if(!withContext(Dispatchers.IO){execution.hasVerification(installed)}) {
       withContext(Dispatchers.IO){execution.generateVerification(installed,state.datasetUri){next->if(unchanged())progress=next}}
       if(unchanged()){evidenceAvailable=true;message="Local native verification passed. Prepare Native Witness for a fresh server challenge when enabled; FL execution remains blocked."}
       return
      }
      val candidate=withContext(Dispatchers.IO){execution.prepareNativeWitness(installed,state.datasetUri){next->if(unchanged())progress=next}}
      if(unchanged()){
       val challengeId=candidate.getAsJsonObject("challenge").get("challengeId").asString
       evidenceAvailable=true
       message="Fresh native witness candidate saved: $challengeId. Independent verification is required. FL execution remains blocked."
      }
     }
    }
    else -> {onRefreshStatus();refresh++}
   }
  }catch(e:CancellationException){throw e}catch(e:Exception){if(unchanged()){phase=if(localVerified)"EXECUTION_BLOCKED" else previous;message=deliveryFailure(stage,e)}}finally{if(unchanged())busy=false}
 }
 FedOpsPage(modifier=modifier,scrollable=true) {
  Text("Device Models",style=MaterialTheme.typography.headlineSmall)
  FedOpsCard { Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
   Text("Device Summary",style=MaterialTheme.typography.titleMedium)
   Text("${deviceStatus.connection} · ${if(deviceStatus.authenticated)"Authenticated" else "Sign in required"}")
   Text("Registration: ${registration?.get("registrationStatus")?.asString?:"Unconfirmed"} · Presence: ${if(statusFresh)registration?.get("presence")?.asString?:"Unconfirmed" else "Unconfirmed — refresh"} · Runtime: ${request?.getAsJsonObject("modelAccess")?.getAsJsonObject("executionReadiness")?.get("status")?.asString?:"Unverified"}")
   TextButton(onClick={details=!details}){Text(if(details)"Hide technical details" else "Technical details")}
   if(details){Text("${localCapabilities.androidApi} · ${localCapabilities.abis.joinToString()}\n${localCapabilities.ortRuntime}");Text(registration?.toString()?:"No server registration loaded")}
  }}
  FedOpsCard { Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
   Text("Selected Task",style=MaterialTheme.typography.titleMedium)
   // The picker must receive the source-bound local inventory, not the
   // default empty list. Never infer installation from an access grant.
   val verifiedInstalledVersions = manifest?.takeIf { localVerified }?.let { m ->
    runCatching {
     listOf(DeviceExecutionClient.InstalledModelVersion(
      m.get("releaseId").asString,
      m.get("artifactSetId").asString,
      m.get("modelVersionId").asString,
      m.get("revision").asInt
     ))
    }.getOrDefault(emptyList())
   } ?: emptyList()
   PublishedModelVersionSelector(task,selectedRelease,!busy,verifiedInstalledVersions){selectedRelease=it}
   if (task != null && session != null && !state.managerRunning) {
       androidx.compose.runtime.key(session.storageKey, task, state.taskId) { GlobalModelVersions(task, state.taskId, selectedRelease) }
   }
   Text(state.taskName);Text("Selected Source: ${selectedRelease?:"Select a Task in My Tasks"}")
   Text("Participation: ${if(state.participationApproved)"Approved" else "Server authorization required"}")
   Text("Artifact: ${listing?.get("artifactStatus")?.asString?:"Unconfirmed"}")
  }}
  FedOpsCard { Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
   Text("Model Access",style=MaterialTheme.typography.titleMedium)
   val projection=request?.getAsJsonObject("deliveryStatus")
   val preFl=projection?.getAsJsonObject("preFl")
   val publishedArtifact=listing?.get("artifactStatus")?.asString=="published"
   Text(if(statusFresh&&!publishedArtifact)"Not Available — waiting for Artifact Publication" else if(statusFresh&&localVerified&&preFl?.get("artifactReady")?.asBoolean==true&&preFl.get("executionReady").asBoolean)"Ready for FL — FIT not started here" else if(!statusFresh)"Status Unavailable — refresh required" else phase)
   Text("Download: ${if(statusFresh) request?.getAsJsonObject("modelAccess")?.get("downloadStatus")?.asString?:"Not requested" else "Unavailable"} · Local bundle verified: ${localBundleObservation(localVerified,localObserved)} · FIT ready: ${statusFresh&&localVerified&&preFl?.get("executionReady")?.asBoolean==true}")
   request?.getAsJsonObject("modelAccess")?.let{a->Text("Server installation: ${if(statusFresh)a.getAsJsonObject("installedVerification").get("status").asString else "Unconfirmed — refresh"}");Text(a.getAsJsonArray("reasonCodes").joinToString(" · "){it.asString})}
   if(progress.isNotEmpty())Text(progress)
   message?.let{Text(it,color=if(phase=="FAILED")MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)}
   if(busy)CircularProgressIndicator()
   Button(onClick={scope.launch{if(statusFresh&&publishedArtifact)primary() else {onRefreshStatus();refresh++}}},enabled=!busy&&session!=null&&task!=null){Text(if(!statusFresh)"Refresh Status" else if(!publishedArtifact)"Not Available — Refresh" else if(localVerified && request?.has("requestId")==true && phase in setOf("INSTALLED_VERIFIED","EXECUTION_BLOCKED")) (if(evidenceAvailable) "Prepare Native Witness" else "Verify Model Locally") else deliveryPrimaryAction(projection,phase,localVerified,evidenceAvailable))}

   if(repairAllowed()) {
    var confirmRepair by remember(key){mutableStateOf(false)}
    Button(onClick={confirmRepair=true},enabled=!busy){Text("Repair Installation")}
    if(confirmRepair) AlertDialog(onDismissRequest={confirmRepair=false},title={Text("Repair Installation")},
     text={Text("Stop all on-device local training and FL participation before requesting a fresh download. Existing Task authorization is required.")},
     confirmButton={TextButton(onClick={confirmRepair=false;scope.launch{repair()}}){Text("Request Repair")}},
     dismissButton={TextButton(onClick={confirmRepair=false}){Text("Cancel")}})
   }
   Text("Download Model downloads, verifies and atomically installs the complete bundle. Download verification does not certify or authorize execution.")
   if(details){Text(request?.toString()?:"No request");manifest?.getAsJsonArray("downloads")?.forEach{Text(it.asJsonObject.get("path").asString)}}
   var advanced by remember(key){mutableStateOf(false)}
   TextButton(onClick={advanced=!advanced}){Text("Advanced")}
   if(advanced){
    Button(onClick={scope.launch{busy=true;try{legacy=repo.discover(checkNotNull(task))}catch(e:CancellationException){throw e}catch(e:Exception){message=e.message}finally{busy=false}}},enabled=!busy&&task!=null){Text("Inspect Legacy v1 delivery")}
    legacy?.let{remote->Text(remote.toString());Button(onClick={scope.launch{busy=true;try{repo.install(remote,checkNotNull(task))}catch(e:CancellationException){throw e}catch(e:Exception){message=e.message}finally{busy=false}}},enabled=!busy){Text("Download verified Legacy bundle")}}
   }
  }}
 }
}

// The participant installation endpoint has already revalidated the exact source-bound receipt.
internal fun hasVerifiedRepairReceipt(row: JsonObject): Boolean {
 val access=row.getAsJsonObject("modelAccess") ?: return false
 return row.get("status")?.asString=="INSTALLED" &&
  access.get("approvalStatus")?.asString=="APPROVED" &&
  access.getAsJsonObject("installedVerification")?.get("status")?.asString=="INSTALLED_VERIFIED"
}

/** A failed online read is not a local integrity result; this grants no execution permission. */
internal fun localBundleObservation(verified:Boolean,observed:Boolean):String =
 if(verified) "true" else if(observed) "false" else "Not checked"
