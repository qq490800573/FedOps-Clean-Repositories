package com.example.llamacppondevice.viewmodel

import android.app.Application
import android.net.Uri
import android.util.Log

import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope

import com.example.llamacppondevice.federated.data.LocalDataContract
import com.example.llamacppondevice.federated.data.LocalDataProviderClient

import com.example.llamacppondevice.federated.ecg.EcgTrainingExtractor
import com.example.llamacppondevice.federated.ecg.EcgTrainingRuntime

import com.example.llamacppondevice.federated.fedops.FedOpsClientManager
import com.example.llamacppondevice.federated.fedops.FedOpsConfig
import com.example.llamacppondevice.federated.fedops.FedOpsEnvironment
import com.example.llamacppondevice.federated.fedops.FedOpsHttpClient

import com.example.llamacppondevice.federated.runtime.FederatedRuntimeStatus
import com.example.llamacppondevice.federated.runtime.FederatedRuntimePhase
import com.example.llamacppondevice.federated.task.FedOpsTaskBinding
import com.example.llamacppondevice.federated.task.FedOpsParticipationManifest
import com.example.llamacppondevice.federated.task.FedOpsTaskRepository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

import org.json.JSONObject


// =============================================================
// FedOps Campaign Lifecycle
// =============================================================

enum class FedOpsCampaignSyncState {
    IDLE,
    RUNNING,
    STOPPED,
    SERVER_FINALIZING,
    WEB_CAMPAIGN_COMPLETED_WAITING_SERVER,
    CAMPAIGN_COMPLETED,
    TIMED_OUT,
    ERROR
}


// =============================================================
// UI State
// =============================================================

data class FederatedLearningUiState(

    // ---------------------------------------------------------
    // Task
    // ---------------------------------------------------------

    val taskId: String =
        "",

    val taskName: String =
        "No Task selected",

    val runtimeName: String =
        "Not Available — checking installed contract",

    val publishedRevision: String? = null,
    val installedArtifact: String? = null,
    val serverCheckError: String? = null,
    val closedJoinRunId: String? = null,
    val observedNoCampaign: Boolean = false,
    val flowerEndpointStatus: String? = null,
    val publicationReason: String? = null,
    val modelDescriptor: String? = null,
    val contractDetails: String? = null,
    val executionReadiness: String = "Not Available — refresh authorization",

    val parameterContract: String =
        "Not Available — parameter contract not loaded",

    /**
     * P1.5 authenticated lifecycle metadata.
     *
     * taskId remains the runtime key used by the existing P1 Server Manager /
     * Flower route. registryTaskId is the MongoDB / Web API identity.
     */
    val registryTaskId: String? =
        null,

    val releaseId: String? =
        null,

    val campaignRunId: String? =
        null,

    /**
     * Device-side synchronization with the FedOps Web lifecycle.
     *
     * Flower local completion is intentionally kept separate from
     * Campaign completion confirmed by the Participation Manifest.
     */
    val campaignSyncState: FedOpsCampaignSyncState =
        FedOpsCampaignSyncState.IDLE,

    val campaignRunStatus: String? =
        null,

    val campaignRunEndedAt: String? =
        null,

    val serverCampaignStatus: String? =
        null,

    val serverCampaignEndedAt: String? =
        null,

    val registryModelVersion: Int? =
        null,

    val baseGlobalModelVersion: Int? =
        null,

    val targetGlobalModelVersion: Int? =
        null,

    val campaignSyncMessage: String =
        "Not synchronized",

    val participationApproved: Boolean =
        false,

    val runtimeCompatible: Boolean =
        false,

    val taskBoundFromAccount: Boolean =
        false,


    // ---------------------------------------------------------
    // Local Data
    // ---------------------------------------------------------

    val localDataState: com.example.llamacppondevice.federated.data.LocalDataState = com.example.llamacppondevice.federated.data.LocalDataState.SOURCE_NOT_FOUND,
    val dataSources: List<com.example.llamacppondevice.federated.data.LocalDatasetOption> = emptyList(),
    val selectedDatasetId: String? = null,
    val providerConnected: Boolean =
        false,

    val providerStatus: String =
        "확인 필요",

    val localSampleCount: Int? =
        null,

    val datasetUri: String? =
        null,


    // ---------------------------------------------------------
    // FedOps / Flower
    // ---------------------------------------------------------

    val serverReady: Boolean =
        false,

    val globalModelVersion: Int? =
        null,

    /**
     * Address reported by FedOps Server Manager.
     *
     * Example:
     *
     * 127.0.0.1:80
     *
     * This is display/control-plane information.
     *
     * For the current physical-device local development path,
     * the actual Flower gRPC connection is overridden below to:
     *
     * 127.0.0.1:50051
     */
    val flowerAddress: String? =
        null,


    // ---------------------------------------------------------
    // Federated Runtime
    // ---------------------------------------------------------

    /**
     * True while FedOpsClientManager is running.
     *
     * This means the Android client is participating / polling.
     * It does not necessarily mean local SGD is executing at
     * this exact moment.
     */
    val deviceSessionId: Long? = null,
    val managerRunning: Boolean =
        false,

    /**
     * Task-agnostic FL lifecycle state emitted by FedOpsClientManager.
     */
    val runtimePhase: FederatedRuntimePhase =
        FederatedRuntimePhase.IDLE,

    /**
     * Number of FIT_INS messages observed by the current Flower session.
     */
    val currentRound: Int? =
        null,

    /**
     * Total rounds reported by FIT_INS num_rounds.
     */
    val totalRounds: Int? =
        null,

    val trainingLoss: Float? =
        null,

    val trainingAccuracy: Float? =
        null,

    val trainingSamples: Int? =
        null,

    /**
     * Task-specific local runtime progress.
     *
     * For the current ECG runtime this contains messages such as
     * ECG_FULL_BATCH / ECG_FULL_EPOCH. It is intentionally separate
     * from the generic federated runtimeMessage below.
     */
    val localProgressMessage: String =
        "",

    /**
     * Latest generic federated runtime progress.
     *
     * Examples:
     *
     * FedOps Server Ready
     * FedOps Client running · waiting for FIT_INS
     * FIT_INS received · reading ECG dataset
     * ECG_FULL_EPOCH 1/1 loss=...
     */
    val runtimeMessage: String =
        "대기 중",

    val errorMessage: String? =
        null,

    // Display-only observations from the authenticated Participation Manifest.
    val latestReadyGlobalModelVersion: Long? = null,
    val actualOutputGlobalModelVersion: Long? = null
) {
    // Campaign and execution authorization are fetched live by the click handler.
    // A cached stopped Run must not prevent reaching that authoritative check.
    val canStartFl: Boolean get() = taskBoundFromAccount && participationApproved && runtimeCompatible &&
        flowerEndpointStatus !in setOf("FLOWER_ENDPOINT_GATEWAY_NOT_VERIFIED", "FLOWER_INSTALLATION_PROOF_REQUIRED") &&
        serverCheckError == null && serverReady && campaignRunStatus == "running" && !campaignRunId.isNullOrBlank() && !managerRunning && localDataState!=com.example.llamacppondevice.federated.data.LocalDataState.IMPORTING && localDataState!=com.example.llamacppondevice.federated.data.LocalDataState.DATASET_SELECTED && !datasetUri.isNullOrBlank()
}


internal fun FederatedLearningUiState.clearDeviceTraining() = copy(
    deviceSessionId = null, managerRunning = false, runtimePhase = FederatedRuntimePhase.IDLE,
    currentRound = null, totalRounds = null, trainingLoss = null, trainingAccuracy = null,
    trainingSamples = null, localProgressMessage = "", runtimeMessage = "Idle", errorMessage = null
)

internal fun FederatedLearningUiState.acceptDeviceStatus(
    runId: String, sessionId: Long, status: FederatedRuntimeStatus
): FederatedLearningUiState {
    if (campaignRunId != runId || deviceSessionId != sessionId) return this
    if (status.phase == FederatedRuntimePhase.COMPLETED || status.phase == FederatedRuntimePhase.IDLE ||
        status.error == "FLOWER_JOIN_DISABLED") {
        return clearDeviceTraining().copy(
            closedJoinRunId = if (status.error == "FLOWER_JOIN_DISABLED") runId else closedJoinRunId,
            errorMessage = status.error, runtimeMessage = status.message
        )
    }
    val failed = status.phase == FederatedRuntimePhase.ERROR
    return copy(runtimePhase = if (failed) FederatedRuntimePhase.IDLE else status.phase,
        currentRound = status.currentRound.takeUnless { failed }, totalRounds = status.totalRounds.takeUnless { failed },
        trainingSamples = status.numExamples.takeUnless { failed }, trainingLoss = status.loss.takeUnless { failed },
        trainingAccuracy = status.accuracy.takeUnless { failed }, runtimeMessage = status.message,
        localProgressMessage = if (failed) "" else localProgressMessage, errorMessage = status.error)
}

private fun FederatedLearningUiState.withManifestLineage(
    binding: FedOpsTaskBinding,
    manifest: FedOpsParticipationManifest
): FederatedLearningUiState {
    if (registryTaskId != binding.registryTaskId || taskId != binding.runtimeKey ||
        releaseId != binding.releaseId || binding.releaseId.isNullOrBlank() ||
        manifest.registryTaskId != binding.registryTaskId || manifest.runtimeKey != binding.runtimeKey ||
        manifest.releaseId != binding.releaseId) {
        return copy(latestReadyGlobalModelVersion = null, actualOutputGlobalModelVersion = null)
    }
    val latest = manifest.latestReadyGlobalModelVersion?.takeIf { it in 1L..9007199254740991L }
    val actual = manifest.actualOutputGlobalModelVersion?.takeIf {
        it in 1L..9007199254740991L && !campaignRunId.isNullOrBlank() &&
            campaignRunId == manifest.campaignRunId && campaignRunStatus == "completed" &&
            manifest.campaignRunStatus == "completed"
    }
    return copy(latestReadyGlobalModelVersion = latest, actualOutputGlobalModelVersion = actual)
}

// =============================================================
// ViewModel
// =============================================================

class FederatedLearningViewModel(
    application: Application
) : AndroidViewModel(application) {


    companion object {

        private const val TAG =
            "FederatedLearningVM"


        // -----------------------------------------------------
        // Current Android client identity
        // -----------------------------------------------------

        private const val DEVICE_MAC =
            "android-client"

        private const val DEVICE_HOSTNAME =
            "android-device"


        // -----------------------------------------------------
        // HealthCollector timeout
        // -----------------------------------------------------

        private const val LOCAL_DATA_TIMEOUT_MS =
            10_000L


        // -----------------------------------------------------
        // Physical Android device Flower override
        //
        // Android 127.0.0.1:50051
        //        ↓ adb reverse
        // Mac localhost:50051
        //        ↓ SSH / port forward
        // WSL / Flower
        // -----------------------------------------------------


        // -----------------------------------------------------
        // P1.5-D Campaign lifecycle synchronization
        // -----------------------------------------------------

        private const val CAMPAIGN_POLL_INTERVAL_MS =
            3_000L

        private const val CAMPAIGN_POLL_MAX_ATTEMPTS =
            60
    }


    // =========================================================
    // UI State
    // =========================================================

    private val _uiState =
        MutableStateFlow(
            FederatedLearningUiState()
        )


    val uiState:
            StateFlow<FederatedLearningUiState> =
        _uiState.asStateFlow()


    // =========================================================
    // P1.5 Authenticated Task Binding
    //
    // No unauthenticated or legacy Task fallback is allowed.
    //
    // P1.5:
    //   authenticated Participation Manifest
    //      -> FedOpsTaskBinding
    //      -> binding.runtimeKey
    //      -> existing FedOpsClientManager
    // =========================================================

    private val _taskBinding =
        MutableStateFlow<FedOpsTaskBinding?>(null)

    val taskBinding:
            StateFlow<FedOpsTaskBinding?> =
        _taskBinding.asStateFlow()


    fun bindTask(
        binding: FedOpsTaskBinding
    ) {

        require(
            binding.participationApproved
        ) {
            "FedOps participation is not approved."
        }

        // An approved Task may be opened to install a Device Release.
        // Incompatible artifacts block the FL actions, not Task navigation.

        require(binding.runtimeKey.isNotBlank()) { "Participation runtimeKey is missing." }
        require(binding.registryTaskId.isNotBlank()) { "Registry Task ID is missing." }
        require(!binding.releaseId.isNullOrBlank()) { "Published Release ID is missing." }

        val previous = _taskBinding.value
        if (previous == binding) {
            refreshTrainingContract()
            refreshDataSources()
            refreshCampaignLifecycle()
            return
        }
        val sameDataScope = previous?.registryTaskId == binding.registryTaskId &&
            previous.runtimeKey == binding.runtimeKey && previous.releaseId == binding.releaseId &&
            previous.accountUserId == binding.accountUserId
        if (previous != binding) {
            stopFederatedTraining()
        }
        _taskBinding.value = binding

        _uiState.update {
            it.copy(
                runtimeName = "Not Available — loading installed contract",
                parameterContract = "Not Available — loading parameter contract",
                publishedRevision = binding.releaseVersion,
                closedJoinRunId = null, serverCheckError = null, observedNoCampaign = false, flowerEndpointStatus = null, installedArtifact = null, modelDescriptor = null, contractDetails = null,
                executionReadiness = "Not Available — checking authorization",
                taskId =
                    binding.runtimeKey,

                taskName =
                    binding.taskName,

                registryTaskId =
                    binding.registryTaskId,

                releaseId =
                    binding.releaseId,

                campaignRunId =
                    binding.campaignRunId,

                campaignSyncState =
                    FedOpsCampaignSyncState.IDLE,

                campaignRunStatus =
                    null,

                campaignRunEndedAt =
                    null,

                serverCampaignStatus =
                    null,

                serverCampaignEndedAt =
                    null,

                registryModelVersion =
                    binding.globalModelVersion,

                baseGlobalModelVersion =
                    null,

                targetGlobalModelVersion =
                    null,

                latestReadyGlobalModelVersion = null,
                actualOutputGlobalModelVersion = null,

                campaignSyncMessage =
                    "Waiting for local FL completion",

                participationApproved =
                    binding.participationApproved,

                runtimeCompatible =
                    binding.runtimeCompatible,

                taskBoundFromAccount =
                    true,

                serverReady =
                    false,

                globalModelVersion =
                    null,

                flowerAddress =
                    null,

                localDataState = if(sameDataScope) it.localDataState else com.example.llamacppondevice.federated.data.LocalDataState.SOURCE_NOT_FOUND,
                dataSources = if(sameDataScope) it.dataSources else emptyList(),
                selectedDatasetId = if(sameDataScope) it.selectedDatasetId else null,
                datasetUri =
                    if (sameDataScope) it.datasetUri else null,

                localSampleCount =
                    if (sameDataScope) it.localSampleCount else null,

                runtimeMessage =
                    "FedOps Task bound · ${binding.runtimeKey}",

                errorMessage =
                    null
            )
        }

        Log.i(
            TAG,
            "Authenticated task bound: " +
                    "registryTaskId=${binding.registryTaskId}, " +
                    "runtimeKey=${binding.runtimeKey}, " +
                    "releaseId=${binding.releaseId}, " +
                    "campaignRunId=${binding.campaignRunId}"
        )
        refreshCampaignLifecycle()
        refreshTrainingContract()
        refreshDataSources()
    }


    fun clearTaskBinding() {

        stopFederatedTraining()

        campaignSyncJob
            ?.cancel()

        campaignSyncJob =
            null

        _taskBinding.value =
            null

        _uiState.update {
            it.copy(
                closedJoinRunId = null, serverCheckError = null, observedNoCampaign = false, flowerEndpointStatus = null, installedArtifact = null,
                taskId =
                    "",

                taskName =
                    "No Task selected",

                registryTaskId =
                    null,

                releaseId =
                    null,

                campaignRunId =
                    null,

                campaignSyncState =
                    FedOpsCampaignSyncState.IDLE,

                campaignRunStatus =
                    null,

                campaignRunEndedAt =
                    null,

                serverCampaignStatus =
                    null,

                serverCampaignEndedAt =
                    null,

                registryModelVersion =
                    null,

                baseGlobalModelVersion =
                    null,

                targetGlobalModelVersion =
                    null,

                latestReadyGlobalModelVersion = null,
                actualOutputGlobalModelVersion = null,

                campaignSyncMessage =
                    "Not synchronized",

                participationApproved =
                    false,

                runtimeCompatible =
                    false,

                taskBoundFromAccount =
                    false,

                serverReady =
                    false,

                globalModelVersion =
                    null,

                flowerAddress =
                    null,

                datasetUri =
                    null,

                localSampleCount =
                    null,

                runtimeMessage =
                    "FedOps Task binding cleared",

                errorMessage =
                    null
            )
        }
    }


    private fun currentRuntimeKey(): String =
        requireNotNull(_taskBinding.value) {
            "Select an authorized FedOps Task before accessing FL Server."
        }.runtimeKey.also { key ->
            require(key.isNotBlank()) { "Selected Task has no runtimeKey." }
        }


    // =========================================================
    // Local Data Provider
    //
    // SBA
    //   ↓
    // AIDL
    //   ↓
    // HealthCollector
    // =========================================================

    private val localDataProviderClient =
        LocalDataProviderClient(
            application.applicationContext
        )


    // =========================================================
    // ECG Dataset Extractor
    //
    // content:// URI
    //   ↓
    // ContentResolver
    //   ↓
    // Contract validation
    //   ↓
    // EcgTrainingPayload
    // =========================================================

    private val ecgTrainingExtractor =
        EcgTrainingExtractor(
            application.applicationContext
        )


    // =========================================================
    // FedOps HTTP Control Plane
    // =========================================================

    private val fedOpsHttpClient = FedOpsHttpClient(
        registryTaskId = { checkNotNull(_taskBinding.value).registryTaskId },
        expectedReleaseId = { checkNotNull(checkNotNull(_taskBinding.value).releaseId) },
        participantIdentity = {
            val binding=checkNotNull(_taskBinding.value)
            val registration=com.example.llamacppondevice.federated.device.status.DevicePresenceClient(
                getApplication<android.app.Application>(), com.example.llamacppondevice.federated.web.FedOpsWebClientProvider.apiClient)
                .lookup(binding.registryTaskId,binding.accountUserId)
                ?: error("PARTICIPANT_DEVICE_REGISTRATION_REQUIRED")
            com.example.llamacppondevice.federated.fedops.ParticipantDeviceIdentity(
                registration.get("serverId").asString,registration.get("deviceId").asString)
        },
        flowerEndpointProof = {
            // Reuse the exact installed and server-verified model access scope.
            // No requestId or artifact identifier is inferred from the Task.
            val binding = checkNotNull(_taskBinding.value)
            val installed = com.example.llamacppondevice.federated.device.DeviceExecutionClient(
                getApplication<android.app.Application>()
            ).installedForLocalData(binding.registryTaskId, requireNotNull(binding.releaseId))
            val m = installed.manifest
            installed.requireSession()
            com.example.llamacppondevice.federated.fedops.FlowerEndpointProof(
                taskId = m.get("taskId").asString,
                runtimeKey = m.get("runtimeKey").asString,
                releaseId = m.get("releaseId").asString,
                serverId = m.get("serverId").asString,
                deviceId = installed.deviceId,
                requestId = m.get("requestId").asString,
                artifactSetId = m.get("artifactSetId").asString,
                manifestSha256 = m.get("manifestSha256").asString
            )
        }
    )

    // =========================================================
    // FedOps Web / Registry Lifecycle
    //
    // Uses the same process-wide authenticated Web client / Cookie
    // session as FedOpsAccountViewModel.
    // =========================================================

    private val fedOpsTaskRepository =
        FedOpsTaskRepository()

    private var campaignSyncJob:
            Job? =
        null


    // =========================================================
    // Generic Federated Runtime
    //
    // FederatedTrainingRuntime
    //             ↑
    //      EcgTrainingRuntime
    //
    // Dataset URI is resolved dynamically from UI state.
    // =========================================================

    // A new Runtime instance is created for every authorized Task/Release.
    // This avoids retaining a lazy Device Release from a previous Task.
    private fun refreshTrainingContract() {
        val binding=_taskBinding.value ?: return
        viewModelScope.launch {
            try {
                val client=com.example.llamacppondevice.federated.device.DeviceExecutionClient(getApplication<Application>())
                val installed=client.installedForLocalData(binding.registryTaskId,requireNotNull(binding.releaseId))
                val m=installed.manifest
                check(m.get("runtimeKey").asString==binding.runtimeKey) { "TRAINING_TASK_SCOPE_MISMATCH" }
                val scope = installed.manifest.getAsJsonArray("downloads")
                    .firstOrNull { it.asJsonObject.get("path")?.asString == "contracts/conversion.json" }
                    ?.let { org.json.JSONObject(java.io.File(installed.directory, "contracts/conversion.json").readText()).optString("scope") }
                if (_taskBinding.value != binding) return@launch
                _uiState.update { it.copy(installedArtifact = m.get("artifactSetId").asString) }
                val model=m.getAsJsonObject("deviceBundle").getAsJsonObject("modelContract")
                if(model.get("architectureId")?.asString in setOf("fedops.declarative-torch-graph:v1", "federated_task.local_training.model:build_model")) client.runtimePreflight(installed)
                else com.example.llamacppondevice.engine.EcgOrtContract.load(installed.directory)
                val parameters=model.getAsJsonArray("parameters")
                val runtime=m.getAsJsonObject("runtimeProfile")
                val details=parameters.joinToString("\n") { val p=it.asJsonObject; "${p.get("name").asString}: ${p.get("shape")} ${p.get("dtype").asString}" }
                if(_taskBinding.value!=binding)return@launch
                _uiState.update{it.copy(runtimeName="${runtime.get("id").asString} ${runtime.get("version").asString}",
                    parameterContract="${parameters.size()} tensors · verified ordered parameter contract",
                    installedArtifact=m.get("artifactSetId").asString,modelDescriptor=model.get("architectureId")?.asString,
                    contractDetails=details,executionReadiness="Checking current execution authorization")}
                if (!binding.runtimeCompatible) {
                    _uiState.update { it.copy(runtimeCompatible = false, executionReadiness = listOfNotNull(scope?.takeIf(String::isNotBlank), binding.compatibilityReason).joinToString(" · ")) }
                    return@launch
                }
                val admission = client.requireExecution(installed)
                val readiness = if (admission.get("authorizationMode")?.asString == "standard-account")
                    "Admission Ready - Join Grant Required" else "Execution Ready"
                if(_taskBinding.value==binding)_uiState.update{it.copy(runtimeCompatible=true,executionReadiness=readiness)}
            }catch(e:Exception){if(e is kotlinx.coroutines.CancellationException)throw e
                if(_taskBinding.value==binding)_uiState.update{it.copy(runtimeCompatible=false,executionReadiness="BLOCKED: ${e.message}")}}
        }
    }

    private suspend fun createTrainingRuntime(binding: FedOpsTaskBinding, runId: String, sessionId: Long): com.example.llamacppondevice.federated.runtime.FederatedTrainingRuntime {
        val context = getApplication<Application>().applicationContext
        val client = com.example.llamacppondevice.federated.device.DeviceExecutionClient(context)
        val installed = client.installedForLocalData(binding.registryTaskId, requireNotNull(binding.releaseId))
        val selectedDataset = _uiState.value.datasetUri
        val checkLocalSession = {
            installed.requireSession()
            check(_taskBinding.value == binding && _uiState.value.campaignRunId == runId &&
                _uiState.value.datasetUri == selectedDataset) { "FLOWER_TRAINING_SCOPE_CHANGED" }
        }
        val authorize: suspend () -> Unit = {
            checkLocalSession()
            val admission = client.requireExecution(installed)
            if (installed.manifest.has("requestId")) {
                check(admission.get("campaignRunId")?.asString == runId) { "FLOWER_TRAINING_RUN_CHANGED" }
            }
            checkLocalSession()
        }
        authorize()
        val model = installed.manifest.getAsJsonObject("deviceBundle").getAsJsonObject("modelContract")
        if (model.get("architectureId")?.asString in setOf("fedops.declarative-torch-graph:v1", "federated_task.local_training.model:build_model")) {
            val declaration = org.json.JSONObject(java.io.File(installed.directory,"contracts/conversion.json").readText())
            val uri = requireNotNull(selectedDataset) { "MISSING_DATA_CONTRACT: select local tensors" }
            val provider=com.example.llamacppondevice.federated.data.LocalTensorSnapshot.open(context,uri,declaration,installed.manifest.get("manifestSha256").asString).provider
            return com.example.llamacppondevice.engine.ManifestOrtTrainingRuntime(
                installed.directory, provider, checkLocalSession, authorize)
        }
        // Preserve only the explicitly validated legacy contract; never guess a Generic Task is ECG.
        com.example.llamacppondevice.engine.EcgOrtContract.load(installed.directory)
        return EcgTrainingRuntime(context = context, sourceDirectory = installed.directory,
            requireSourceExecution = authorize, checkLocalSession = checkLocalSession,
            expectedRuntimeKey = binding.runtimeKey,
            expectedReleaseRevision = binding.releaseVersion?.removePrefix("r")?.toIntOrNull(),
            datasetUriProvider = { _uiState.value.datasetUri.orEmpty() },
            onProgress = { progress ->
                Log.i(TAG, "ECG runtime: $progress")
                _uiState.update { if (it.deviceSessionId == sessionId && it.campaignRunId == runId) it.copy(localProgressMessage = progress) else it }
            })
    }


    // =========================================================
    // FedOps Client Manager
    //
    // Created when user presses Start FL.
    //
    // A fresh manager is created for each participation session.
    // =========================================================

    private var fedOpsClientManager:
            FedOpsClientManager? =
        null


    // =========================================================
    // HealthCollector Provider Check
    // =========================================================

    fun checkLocalDataProvider() {

        viewModelScope.launch {

            _uiState.update {
                it.copy(
                    providerStatus =
                        "HealthCollector 연결 확인 중...",

                    runtimeMessage =
                        "Local Data Provider 확인 중",

                    errorMessage =
                        null
                )
            }


            try {

                val capabilitiesJson =
                    withTimeout(
                        LOCAL_DATA_TIMEOUT_MS
                    ) {

                        localDataProviderClient
                            .getCapabilitiesJson()
                    }


                require(
                    capabilitiesJson.isNotBlank()
                ) {
                    "HealthCollector returned empty capabilities"
                }


                Log.i(
                    TAG,
                    "HealthCollector capabilities: " +
                            capabilitiesJson
                )


                _uiState.update {
                    it.copy(
                        providerConnected =
                            true,

                        providerStatus =
                            "Connected",

                        runtimeMessage =
                            "HealthCollector connected",

                        errorMessage =
                            null
                    )
                }

            } catch (
                t:
                Throwable
            ) {

                Log.e(
                    TAG,
                    "HealthCollector connection failed",
                    t
                )


                _uiState.update {
                    it.copy(
                        providerConnected =
                            false,

                        providerStatus =
                            "Disconnected",

                        runtimeMessage =
                            "HealthCollector connection failed",

                        errorMessage =
                            t.message
                                ?: t::class.java.simpleName
                    )
                }
            }
        }
    }


    // =========================================================
    // Prepare ECG Dataset
    // =========================================================

    fun prepareHealthContractDataset(datasetId:String) {
        if(_uiState.value.managerRunning || _uiState.value.localDataState==com.example.llamacppondevice.federated.data.LocalDataState.IMPORTING)return
        val binding = _taskBinding.value ?: return
        viewModelScope.launch {
            try {
                val context=getApplication<Application>()
                val installed=com.example.llamacppondevice.federated.device.DeviceExecutionClient(context).installedForLocalData(binding.registryTaskId,requireNotNull(binding.releaseId))
                val declaration=org.json.JSONObject(java.io.File(installed.directory,"contracts/conversion.json").readText())
                val caps=org.json.JSONObject(localDataProviderClient.getCapabilitiesJson());val datasets=caps.getJSONArray("datasets")
                val descriptor=(0 until datasets.length()).map{datasets.getJSONObject(it)}.singleOrNull{it.optString("datasetId")==datasetId}?:error("HEALTH_SOURCE_NOT_FOUND")
                val rawCsv=com.fedops.data.HealthRawCsvContract.matches(declaration,descriptor)
                val mapping=declaration.getJSONObject("data").optJSONObject("sourceMapping")
                require(rawCsv || mapping?.optString("datasetId")==datasetId){"DATA_CONTRACT_MISMATCH: HealthCollector source binding"}
                val request=org.json.JSONObject().put("dataType",if(rawCsv)com.fedops.data.HealthRawCsvContract.protocol else "tensor-contract-v1").put("datasetId",datasetId).put("contract",declaration)
                val uri=localDataProviderClient.prepareDataset(request.toString())
                check(_taskBinding.value==binding && !_uiState.value.managerRunning) { "DATA_SCOPE_CHANGED" }
                selectGenericTensorDataset(Uri.parse(uri),providerOrigin=true)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                if (_taskBinding.value == binding) datasetSelectionFailed(error)
            }
        }
    }
    fun refreshDataSources(includeHealth:Boolean=false) {
        if(_uiState.value.managerRunning)return
        viewModelScope.launch {
            val binding=_taskBinding.value
            val capabilities=if(includeHealth) runCatching { kotlinx.coroutines.withTimeout(15000){org.json.JSONObject(localDataProviderClient.getCapabilitiesJson())} } else Result.success(org.json.JSONObject())
            val pending=if(binding==null)emptyList() else try {
                com.example.llamacppondevice.federated.data.LocalSourceRegistry.pendingLocal(
                    com.example.llamacppondevice.federated.device.DeviceExecutionClient(getApplication<Application>()).pendingUserImports(binding.registryTaskId))
            } catch(e:kotlinx.coroutines.CancellationException){throw e} catch(e:Exception){emptyList()}
            try {
                requireNotNull(binding);val context=getApplication<Application>()
                val installed=com.example.llamacppondevice.federated.device.DeviceExecutionClient(context).installedForLocalData(binding.registryTaskId,requireNotNull(binding.releaseId))
                val declaration=org.json.JSONObject(java.io.File(installed.directory,"contracts/conversion.json").readText())
                val root=java.io.File(context.filesDir,"fedops/local-data/"+com.example.llamacppondevice.federated.data.LocalSourceRegistry.partition(installed.manifest.get("manifestSha256").asString))
                val local=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){com.example.llamacppondevice.federated.data.LocalSourceRegistry.discoverLocal(root,declaration)}
                val health=if(!includeHealth) _uiState.value.dataSources.filter { it.sourceId=="healthcollector" } else capabilities.map {com.example.llamacppondevice.federated.data.LocalSourceRegistry.discoverHealth(it,declaration)}.getOrElse{listOf(com.example.llamacppondevice.federated.data.LocalDatasetOption("health:unavailable","healthcollector","Authorized provider",null,false,"DATA_PROVIDER_UNAVAILABLE: ${it.message}",sourceState=if(it is SecurityException || it.cause is SecurityException)com.example.llamacppondevice.federated.data.LocalDataState.PERMISSION_REQUIRED else com.example.llamacppondevice.federated.data.LocalDataState.SOURCE_NOT_FOUND))}
                installed.requireSession()
                check(_taskBinding.value==binding)
                if(_uiState.value.managerRunning || _uiState.value.localDataState in setOf(com.example.llamacppondevice.federated.data.LocalDataState.IMPORTING,com.example.llamacppondevice.federated.data.LocalDataState.DATASET_SELECTED))return@launch
                val saved=context.getSharedPreferences("fedops-local-datasets",0).getString(root.name,null)
                val sourceStatus = if ((local + health).any { it.compatible }) {
                    "Compatible sources available"
                } else {
                    "MISSING_LOCAL_SAMPLES: import or configure a compatible dataset"
                }
                _uiState.update { state ->
                    val selectionInvalid = state.selectedDatasetId?.let { id ->
                        local.none { it.id == id && it.compatible }
                    } == true
                    if (selectionInvalid) state.copy(
                        dataSources = local + health + pending,
                        datasetUri = null,
                        selectedDatasetId = null,
                        localSampleCount = null,
                        localDataState = com.example.llamacppondevice.federated.data.LocalDataState.CONTRACT_INCOMPATIBLE,
                        providerStatus = sourceStatus,
                        errorMessage = "DATA_CONTRACT_MISMATCH: selected dataset is unavailable or incompatible",
                    ) else state.copy(
                        dataSources = local + health + pending,
                        providerStatus = if (state.localDataState == com.example.llamacppondevice.federated.data.LocalDataState.DATA_READY) {
                            state.providerStatus
                        } else {
                            sourceStatus
                        }
                    )
                }
                val eligible=(local+health).filter{it.compatible}
                val choice=eligible.firstOrNull{it.id==saved}
                if(choice!=null && choice.sourceId=="sba.local" && _uiState.value.datasetUri==null && !_uiState.value.managerRunning)selectDataSource(choice.id)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (_taskBinding.value == binding && !_uiState.value.managerRunning &&
                    _uiState.value.localDataState !in setOf(
                        com.example.llamacppondevice.federated.data.LocalDataState.IMPORTING,
                        com.example.llamacppondevice.federated.data.LocalDataState.DATASET_SELECTED
                    )) _uiState.update {
                    it.copy(dataSources=capabilities.map{c->com.example.llamacppondevice.federated.data.LocalSourceRegistry.healthWithoutContract(c)}.getOrDefault(emptyList())+pending,
                        datasetUri=null,selectedDatasetId=null,localSampleCount=null,
                        localDataState=com.example.llamacppondevice.federated.data.LocalDataState.CONTRACT_PENDING,
                        errorMessage=e.message,providerStatus="Installed contract lookup failed; source discovery is independent of download grant")
                }
            }
        }
    }
    fun selectDataSource(id:String) {
        if(_uiState.value.managerRunning || _uiState.value.localDataState==com.example.llamacppondevice.federated.data.LocalDataState.IMPORTING)return
        if(id.startsWith("pending:") && _uiState.value.dataSources.any{it.id==id && it.sourceId=="sba.pending"}) {
            selectGenericTensorDataset(null,pendingId=id.removePrefix("pending:"));return
        }
        val option=_uiState.value.dataSources.firstOrNull{it.id==id && it.compatible}?:return
        _uiState.update{it.copy(localDataState=com.example.llamacppondevice.federated.data.LocalDataState.DATASET_SELECTED)}
        if(option.sourceId=="healthcollector"){prepareHealthContractDataset(option.id.removePrefix("health:"));return}
        if(option.sourceId=="sba.health-snapshot") {
            // A saved snapshot is not fresh provider authorization. Read again through the authorized source.
            _uiState.update{it.copy(localDataState=com.example.llamacppondevice.federated.data.LocalDataState.IMPORT_FAILED,errorMessage="Select Read Health Data to refresh an authorized snapshot")};return
        }
        viewModelScope.launch {
            val binding=_taskBinding.value
            try {
                requireNotNull(binding);val context=getApplication<Application>()
                val installed=com.example.llamacppondevice.federated.device.DeviceExecutionClient(context).installedForLocalData(binding.registryTaskId,requireNotNull(binding.releaseId))
                val root=java.io.File(context.filesDir,"fedops/local-data/"+com.example.llamacppondevice.federated.data.LocalSourceRegistry.partition(installed.manifest.get("manifestSha256").asString))
                val descriptor=org.json.JSONObject(java.io.File(root,"dataset-$id.json").readText());val file=com.example.llamacppondevice.federated.data.LocalSourceRegistry.payload(root,descriptor.getString("payloadFile"))
                val declaration=org.json.JSONObject(java.io.File(installed.directory,"contracts/conversion.json").readText())
                val n = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    com.example.llamacppondevice.federated.data.LocalTensorSnapshot.openBound(
                        requireNotNull(root.parentFile), file, declaration, installed.manifest.get("manifestSha256").asString
                    ).provider.samples("train").size
                }
                installed.requireSession()
                check(_taskBinding.value==binding)
                context.getSharedPreferences("fedops-local-datasets",0).edit().putString(root.name,id).apply()
                _uiState.update{it.copy(localDataState=com.example.llamacppondevice.federated.data.LocalDataState.DATA_READY,selectedDatasetId=id,datasetUri=Uri.fromFile(file).toString(),localSampleCount=n,providerConnected=true,providerStatus="COMPATIBLE — ${option.label}",errorMessage=null)}
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (_taskBinding.value == binding) datasetSelectionFailed(e)
            }
        }
    }
    private fun datasetSelectionFailed(error: Exception) {
        val failure = if (error is SecurityException)
            com.example.llamacppondevice.federated.data.LocalDataState.PERMISSION_REQUIRED
        else com.example.llamacppondevice.federated.data.LocalDataState.IMPORT_FAILED
        _uiState.update { state ->
            val retainSelection = state.datasetUri != null && state.selectedDatasetId != null
            state.copy(
                localDataState = if (retainSelection)
                    com.example.llamacppondevice.federated.data.LocalDataState.DATA_READY else failure,
                errorMessage = error.message ?: "DATA_CONTRACT_MISMATCH",
            )
        }
    }
    fun selectGenericTensorDataset(uri: Uri?,providerOrigin:Boolean=false,pendingId:String?=null) {
        if(_uiState.value.managerRunning || _uiState.value.localDataState==com.example.llamacppondevice.federated.data.LocalDataState.IMPORTING)return
        viewModelScope.launch {
            val binding=_taskBinding.value
            _uiState.update { it.copy(
                localDataState = com.example.llamacppondevice.federated.data.LocalDataState.IMPORTING,
                errorMessage = null,
            ) }
            try {
                requireNotNull(binding)
                val context=getApplication<Application>()
                val client=com.example.llamacppondevice.federated.device.DeviceExecutionClient(context)
                val rawImport=if(providerOrigin)null else if(pendingId!=null)client.pendingUserImport(binding.registryTaskId,pendingId)
                    else client.stageUserImport(binding.registryTaskId,requireNotNull(uri))
                val rawFile=rawImport?.file
                check(_taskBinding.value==binding){"Dataset Task scope changed"}
                val installed=try { client.installedForLocalData(binding.registryTaskId,requireNotNull(binding.releaseId)) }
                catch(e:kotlinx.coroutines.CancellationException){throw e}
                catch(e:IllegalStateException){
                    if(rawFile!=null && e.message=="INSTALLED_BUNDLE_NOT_FOUND_FOR_CURRENT_SCOPE") {
                        rawImport?.requireSession?.invoke()
                        val pending=com.example.llamacppondevice.federated.data.LocalSourceRegistry.pendingLocal(client.pendingUserImports(binding.registryTaskId))
                        rawImport?.requireSession?.invoke()
                        if(_taskBinding.value==binding)_uiState.update{it.copy(localDataState=com.example.llamacppondevice.federated.data.LocalDataState.CONTRACT_PENDING,providerStatus="Raw file saved and format recognized; install model then Bind imported data",dataSources=it.dataSources.filterNot{r->r.sourceId=="sba.pending"}+pending,errorMessage=null)}
                        return@launch
                    };throw e
                }
                rawImport?.verifyInstallation?.invoke(installed)
                val declarationText=java.io.File(installed.directory,"contracts/conversion.json").readText()
                val declaration=org.json.JSONObject(declarationText)
                val result=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    installed.requireSession()
                    rawImport?.verifyInstallation?.invoke(installed)
                    val partition=com.fedops.data.FileTensorSource.sha(installed.manifest.get("manifestSha256").asString.toByteArray())
                    val root=java.io.File(context.filesDir,"fedops/local-data/$partition").apply{mkdirs()}
                    val info=if(rawFile!=null)rawFile.name else context.contentResolver.query(requireNotNull(uri),arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use{c->if(c.moveToFirst())c.getString(0)else null}.orEmpty()
                    val imported=rawFile ?: java.io.File(root,"input-${java.util.UUID.randomUUID()}.json").also { file ->
                        context.contentResolver.openInputStream(requireNotNull(uri))!!.use{input->file.outputStream().use{output->val buf=ByteArray(65536);var bytes=0L;while(true){val n=input.read(buf);if(n<0)break;bytes+=n;require(bytes<=128L*1024*1024){"DATA_SOURCE_TOO_LARGE"};output.write(buf,0,n)}}}
                    }
                    val extension=com.fedops.data.RawImportFormat.detect(imported).extension
                    require(extension in setOf("zip","csv","json")){"DATA_FORMAT_RECOGNIZED_BUT_DECODER_UNAVAILABLE: $extension"}
                    // Existing shared decoder is extension-based; provider export must be a JSON tensor document.
                    require(rawFile!=null || extension=="json" || (providerOrigin && extension=="csv" && com.example.llamacppondevice.engine.SourceRawDataConsumer.supports(declaration))){"PROVIDER_TENSOR_FORMAT_UNSUPPORTED"}
                    val declaredRaw=com.example.llamacppondevice.engine.SourceRawDataConsumer.supports(declaration) && extension in setOf("csv","zip")
                    val imageArchive=!declaredRaw && extension=="zip" && com.example.llamacppondevice.federated.data.ImageArchiveDataSource.supports(imported)
                    val sourceFile=if(imageArchive)java.io.File(root,"images-${java.util.UUID.randomUUID()}.tensor.json").apply{writeText(com.example.llamacppondevice.federated.data.ImageArchiveDataSource.tensors(imported,declaration))}else imported
                    val sourceDatasetId=com.fedops.data.FileTensorSource.fileSha(imported)
                    val source=com.fedops.data.FileTensorSource(sourceFile,if(imageArchive)"sba.image-archive" else "sba.local-file",sourceDatasetId)
                    val compact=declaredRaw && extension=="zip" && com.example.llamacppondevice.engine.SourceRawDataConsumer.isCompactIdx(declaration)
                    val raw=if(compact)null else if(declaredRaw) com.example.llamacppondevice.engine.SourceRawDataConsumer.convert(imported,declarationText) else source.openTensorBatch(sourceDatasetId,declaration)
                    val provider=if(compact) com.example.llamacppondevice.engine.SourceRawDataConsumer.compact(imported,declarationText) else com.example.llamacppondevice.engine.JsonTensorDataProvider(requireNotNull(raw),declaration)
                    val datasetId=(if(providerOrigin)"health-" else "local-")+com.fedops.data.FileTensorSource.fileSha(imported)
                    rawImport?.verifyInstallation?.invoke(installed)
                    installed.requireSession()
                    val data=java.io.File(root,if(compact) "$datasetId.idx.zip" else "$datasetId.json");val staging=java.io.File(root,"${java.util.UUID.randomUUID()}.tmp");if(compact) imported.copyTo(staging,overwrite=false) else staging.writeText(requireNotNull(raw))
                    if(compact) require(com.fedops.data.FileTensorSource.fileSha(staging)==sourceDatasetId) { "COMPACT_SNAPSHOT_CHANGED" }
                    if(data.exists()) {require(com.fedops.data.FileTensorSource.fileSha(data)==com.fedops.data.FileTensorSource.fileSha(staging)){"IMPORT_INTEGRITY_FAILED"};staging.delete()}else check(staging.renameTo(data))
                    java.io.File(root,"dataset-$datasetId.json").writeText(org.json.JSONObject().put("datasetId",datasetId).put("label",info.ifBlank{datasetId}).put("payloadFile",data.name).put("payloadSha256",com.fedops.data.FileTensorSource.fileSha(data)).put("origin",if(providerOrigin)"healthcollector" else "local").put("conversionContractSha256",com.example.llamacppondevice.engine.tensorContractDigest(declaration)).toString())
                    context.getSharedPreferences("fedops-local-datasets",0).edit().putString(root.name,datasetId).apply()
                    java.io.File(root,"descriptor.json").writeText((if(declaredRaw) org.json.JSONObject().put("sourceId","sba.local-file").put("datasetId",sourceDatasetId).put("sampleCount",provider.samples("train").size+provider.samples("eval").size+provider.samples("test").size).put("parityStatus","PARITY_UNVERIFIED") else source.describeDataset(sourceDatasetId)).put("contractStatus",if(declaredRaw)"DIAGNOSTIC_ONLY" else "COMPATIBLE").toString())
                    Triple(Uri.fromFile(data).toString(),provider.samples("train").size,if(declaredRaw)"DIAGNOSTIC_ONLY / PARITY_UNVERIFIED — $info" else info)
                }
                rawImport?.verifyInstallation?.invoke(installed)
                check(_taskBinding.value==binding){"Dataset Task scope changed"}
                _uiState.update{it.copy(datasetUri=result.first,selectedDatasetId=java.io.File(requireNotNull(Uri.parse(result.first).path)).name.removeSuffix(".idx.zip").removeSuffix(".json"),localSampleCount=result.second,providerConnected=true,localDataState=com.example.llamacppondevice.federated.data.LocalDataState.DATA_READY,providerStatus=if(result.third.startsWith("DIAGNOSTIC_ONLY / PARITY_UNVERIFIED"))result.third else "COMPATIBLE — ${result.third}",runtimeMessage=if(result.third.startsWith("DIAGNOSTIC_ONLY / PARITY_UNVERIFIED"))"Local diagnostic tensors only; Source parity and formal FL are not verified" else "Source: imported local data; declared preprocessing/split applied on device",errorMessage=null)}
                refreshDataSources()
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                if (_taskBinding.value == binding) datasetSelectionFailed(error)
            }
        }
    }

    fun prepareEcgDataset(
        maxSamples: Int = 100
    ) {

        viewModelScope.launch {

            _uiState.update {
                it.copy(
                    localSampleCount =
                        null,

                    runtimeMessage =
                        "ECG Dataset 준비 중...",

                    errorMessage =
                        null
                )
            }


            try {

                // ------------------------------------------------
                // 1. Build dataset request
                // ------------------------------------------------

                val requestJson =
                    JSONObject()
                        .put(
                            "dataType",
                            LocalDataContract.DATA_TYPE_ECG
                        )
                        .put(
                            "schemaVersion",
                            LocalDataContract.SCHEMA_VERSION_1
                        )
                        .put(
                            "maxSamples",
                            maxSamples
                        )
                        .toString()


                // ------------------------------------------------
                // 2. Ask HealthCollector to prepare dataset
                // ------------------------------------------------

                val preparedDatasetUri =
                    withTimeout(
                        LOCAL_DATA_TIMEOUT_MS
                    ) {

                        localDataProviderClient
                            .prepareDataset(
                                requestJson
                            )
                    }


                require(
                    preparedDatasetUri.isNotBlank()
                ) {
                    "HealthCollector returned empty dataset URI"
                }


                // ------------------------------------------------
                // 3. Read + validate the returned content:// URI
                // ------------------------------------------------

                val payload =
                    withTimeout(
                        LOCAL_DATA_TIMEOUT_MS
                    ) {

                        ecgTrainingExtractor
                            .extract(
                                Uri.parse(
                                    preparedDatasetUri
                                )
                            )
                    }


                // ------------------------------------------------
                // 4. Save real dataset state
                // ------------------------------------------------

                _uiState.update {
                    it.copy(
                        providerConnected =
                            true,

                        providerStatus =
                            "Connected",

                        datasetUri =
                            preparedDatasetUri,

                        localSampleCount =
                            payload.sampleCount,

                        runtimeMessage =
                            "ECG Dataset Ready · " +
                                    "${payload.sampleCount} samples",

                        errorMessage =
                            null
                    )
                }


                Log.i(
                    TAG,
                    "ECG dataset prepared: " +
                            "samples=${payload.sampleCount}, " +
                            "uri=$preparedDatasetUri"
                )

            } catch (
                t:
                Throwable
            ) {

                Log.e(
                    TAG,
                    "ECG dataset preparation failed",
                    t
                )


                _uiState.update {
                    it.copy(
                        localSampleCount =
                            null,

                        runtimeMessage =
                            "ECG Dataset preparation failed",

                        errorMessage =
                            t.message
                                ?: t::class.java.simpleName
                    )
                }
            }
        }
    }


    // =========================================================
    // FedOps Server Status
    //
    // Control Plane only
    // =========================================================

    private var nextDeviceSessionId = 0L

    private fun reconcileDeviceSession(runId: String?, status: String?) {
        val current = _uiState.value
        if (current.campaignRunId != runId ||
            (status != "running" && current.deviceSessionId != null)) {
            stopFederatedTraining()
        }
    }

    fun checkFedOpsServer() {
        val binding = _taskBinding.value
        if (binding == null || binding.runtimeKey.isBlank()) {
            _uiState.update { it.copy(serverReady = false, observedNoCampaign = false,
                serverCheckError = "Select a Task to check FL Server.") }
            return
        }

        val requestedRun = _uiState.value.campaignRunId
        viewModelScope.launch {

            _uiState.update {
                it.copy(
                    runtimeMessage =
                        "FedOps Server 확인 중...",

                    serverCheckError = null, observedNoCampaign = false
                )
            }


            try {

                val status =
                    withContext(
                        Dispatchers.IO
                    ) {

                        fedOpsHttpClient
                            .getRuntimeStatus(
                                taskId =
                                    binding.runtimeKey,

                                deviceMac =
                                    DEVICE_MAC,
                                observeOnly = !binding.runtimeCompatible || !_uiState.value.runtimeCompatible
                            )
                    }


                if (_taskBinding.value != binding || _uiState.value.campaignRunId != requestedRun) return@launch

                reconcileDeviceSession(status.campaignRunId, status.campaignRunStatus)
                val observedServerReady = status.ready || status.flowerEndpointStatus in setOf(
                    "FLOWER_ENDPOINT_GATEWAY_NOT_VERIFIED", "FLOWER_INSTALLATION_PROOF_REQUIRED", "FLOWER_GATEWAY_JOIN_AUTH_PENDING")
                _uiState.update {
                    it.copy(
                        flowerEndpointStatus = status.flowerEndpointStatus,
                        publicationReason = status.publicationReason,
                        observedNoCampaign = status.campaignRunStatus !in setOf("running", "starting") && !status.ready,
                        campaignRunId = status.campaignRunId,
                        campaignRunStatus = status.campaignRunStatus,
                        actualOutputGlobalModelVersion = if (it.campaignRunId == status.campaignRunId &&
                            status.campaignRunStatus == "completed") it.actualOutputGlobalModelVersion else null,
                        serverReady =
                            observedServerReady,

                        globalModelVersion =
                            status.globalModelVersion
                                .takeIf {
                                        version ->

                                    version >=
                                            0
                                },

                        flowerAddress =
                            status.flowerAddress,

                        runtimeMessage = when {
                            status.campaignRunStatus !in setOf("running", "starting") -> "No Active Campaign"
                            observedServerReady -> "FedOps Server Ready"
                            else -> "Server Starting"
                        },
                        serverCheckError = null
                    )
                }


                Log.i(
                    TAG,
                    "FedOps status: " +
                            "ready=${status.ready}, " +
                            "globalModelVersion=${status.globalModelVersion}, " +
                            "serverFlower=${status.flowerAddress}"
                )
                val gate = _uiState.value
                Log.i(TAG, "Check FL Server: run=${status.campaignRunId}, endpointStatus=${status.flowerEndpointStatus}, endpointReturned=${status.flowerAddress != null}")
                Log.i(TAG, "StartFL gate: enabled=${gate.canStartFl}, idle=${!gate.managerRunning}, serverReady=${gate.serverReady}, datasetReadableCandidate=${!gate.datasetUri.isNullOrBlank()}, approved=${gate.participationApproved}, compatible=${gate.runtimeCompatible}, taskBound=${gate.taskBoundFromAccount}, runId=${gate.campaignRunId}, campaign=${gate.campaignRunStatus}; executionGrant=checked-at-start")
                refreshCampaignLifecycle()

            } catch (
                t:
                Throwable
            ) {

                if (t is kotlinx.coroutines.CancellationException) throw t
                if (_taskBinding.value != binding) return@launch
                Log.e(
                    TAG,
                    "FedOps Server check failed",
                    t
                )


                _uiState.update {
                    it.copy(
                        serverReady =
                            false,

                        globalModelVersion =
                            null,

                        flowerAddress =
                            null,

                        runtimeMessage =
                            "FedOps Server check failed",

                        serverCheckError =
                            com.example.llamacppondevice.federated.web.fedOpsConnectionMessage(t) + ": " +
                                (t.message ?: t::class.java.simpleName)
                    )
                }
            }
        }
    }


    // =========================================================
    // Federated Training
    // =========================================================

    /**
     * Start real FedOps / Flower participation.
     *
     * Required preconditions:
     *
     * 1. FedOps Server = Ready
     * 2. HealthCollector ECG dataset prepared
     * 3. Dataset successfully parsed by SBA
     *
     *
     * Real data path:
     *
     * Server
     *   ↓
     * Flower FIT_INS
     *   ↓
     * FedOpsClientManager
     *   ↓
     * FlowerParameterCodec
     *   ↓
     * EcgTrainingRuntime
     *   ↓
     * EcgFullModelLocalTrainer
     *   ↓
     * FIT_RES
     */
    private var executionStartJob: kotlinx.coroutines.Job? = null

    fun startFederatedTraining() {
        if (executionStartJob?.isActive == true) return
        executionStartJob = viewModelScope.launch { startAuthorizedFederatedTraining() }
    }

    private suspend fun startAuthorizedFederatedTraining() {
        val activeBinding = _taskBinding.value
        if (activeBinding == null || !activeBinding.participationApproved ||
            !activeBinding.runtimeCompatible || activeBinding.runtimeKey.isBlank()) {
            _uiState.update { it.copy(managerRunning = false, errorMessage =
                "Select an approved Task and install a compatible Device Release before FL.") }
            return
        }

        val currentState =
            _uiState.value


        // --------------------------------------------------------
        // 1. Validate Server
        // --------------------------------------------------------

        if (
            !currentState.serverReady
        ) {

            _uiState.update {
                it.copy(
                    managerRunning =
                        false,

                    runtimeMessage =
                        "FL 시작 불가",

                    errorMessage =
                        "FedOps Server is not ready. " +
                                "Run Check FL Server first."
                )
            }


            return
        }


        // --------------------------------------------------------
        // 2. Validate local dataset URI
        // --------------------------------------------------------

        val datasetUri =
            currentState
                .datasetUri
                ?.trim()
                .orEmpty()


        if (
            datasetUri.isBlank()
        ) {

            _uiState.update {
                it.copy(
                    managerRunning =
                        false,

                    runtimeMessage =
                        "FL 시작 불가",

                    errorMessage =
                        "Select a contract-compatible local dataset before starting FL."
                )
            }


            return
        }


        // --------------------------------------------------------
        // 3. Validate real sample count
        // --------------------------------------------------------

        val sampleCount =
            currentState
                .localSampleCount


        if (
            sampleCount ==
            null ||
            sampleCount <=
            0
        ) {

            _uiState.update {
                it.copy(
                    managerRunning =
                        false,

                    runtimeMessage =
                        "FL 시작 불가",

                    errorMessage =
                        "Local dataset is not ready."
                )
            }


            return
        }


        // --------------------------------------------------------
        // 4. Do not create a duplicate manager
        // --------------------------------------------------------

        if (
            fedOpsClientManager
                ?.isRunning() ==
            true
        ) {

            _uiState.update {
                it.copy(
                    managerRunning =
                        true,

                    runtimeMessage =
                        if (
                            fedOpsClientManager
                                ?.isTraining() ==
                            true
                        ) {

                            "FedOps Client running · training"

                        } else {

                            "FedOps Client running · waiting for FIT_INS"
                        },

                    errorMessage =
                        null
                )
            }


            return
        }


        try {
            val live = fedOpsTaskRepository.getParticipationManifest(activeBinding.registryTaskId)
            check(_taskBinding.value == activeBinding && live.runtimeKey == activeBinding.runtimeKey && live.releaseId == activeBinding.releaseId) {
                "Task/Release scope changed; refresh participation."
            }
            check(live.campaignRunStatus == "running" && !live.campaignRunId.isNullOrBlank()) {
                "Start a new Campaign through the Owner Web page before starting FL. Historical stopped Runs cannot execute."
            }
            _uiState.update {
                it.copy(campaignRunId = live.campaignRunId, campaignRunStatus = live.campaignRunStatus)
                    .withManifestLineage(activeBinding, live)
            }

            // ----------------------------------------------------
            // 5. Dispose previous manager instance
            //
            // close() cancels its CoroutineScope permanently,
            // therefore a fresh Manager instance is created.
            // ----------------------------------------------------

            fedOpsClientManager
                ?.close()


            fedOpsClientManager =
                null


            // ----------------------------------------------------
            // 6. Use the selected Server and the server-discovered Flower endpoint.

            val sessionId = ++nextDeviceSessionId
            val trainingRuntime = createTrainingRuntime(activeBinding, requireNotNull(live.campaignRunId), sessionId)
            check(_taskBinding.value == activeBinding && _uiState.value.campaignRunId == live.campaignRunId &&
                _uiState.value.campaignRunStatus == "running") { "Task or Run changed during execution authorization" }
            // Force contract validation before starting the network session.
            trainingRuntime.parameterLayout

            val joinClient = com.example.llamacppondevice.federated.device.DeviceExecutionClient(
                getApplication<Application>())
            val joinInstallation = joinClient.installedForLocalData(activeBinding.registryTaskId,
                requireNotNull(activeBinding.releaseId))
            val joinRunId = requireNotNull(live.campaignRunId)
            val joinProvider: (suspend (String) -> String)? = if (joinInstallation.manifest.has("requestId")) {
                { host ->
                    check(_taskBinding.value == activeBinding) { "FLOWER_JOIN_TASK_CHANGED" }
                    val current = fedOpsTaskRepository.getParticipationManifest(activeBinding.registryTaskId)
                    check(current.runtimeKey == activeBinding.runtimeKey && current.releaseId == activeBinding.releaseId &&
                        current.campaignRunId == joinRunId && current.campaignRunStatus == "running") {
                        "FLOWER_JOIN_CAMPAIGN_CHANGED"
                    }
                    val token = joinClient.requestFlowerJoinToken(joinInstallation, host,
                        activeBinding.runtimeKey, joinRunId)
                    check(_taskBinding.value == activeBinding) { "FLOWER_JOIN_TASK_CHANGED" }
                    token
                }
            } else null

            val manager =
                FedOpsClientManager(

                    fedopsTaskId =
                        currentRuntimeKey(),

                    httpClient =
                        fedOpsHttpClient,

                    trainingRuntime =
                        trainingRuntime,

                    deviceMac =
                        DEVICE_MAC,

                    deviceHostname =
                        DEVICE_HOSTNAME,

                    enableFederatedSession =
                        true,

                    requestJoinCredential = joinProvider,
                    flowerTlsSockets = { host ->
                        com.example.llamacppondevice.federated.flower.flowerLabTlsSockets(
                            getApplication<Application>(), host
                        )
                    },

                    onRuntimeStatusChanged = { status ->
                        viewModelScope.launch {
                            val current = _uiState.value
                            if (_taskBinding.value != activeBinding || current.deviceSessionId != sessionId ||
                                current.campaignRunId != joinRunId) return@launch
                            val updated = _uiState.updateAndGet { it.acceptDeviceStatus(joinRunId, sessionId, status) }
                            if (updated.deviceSessionId == null) {
                                fedOpsClientManager?.close()
                                fedOpsClientManager = null
                                if (status.phase == FederatedRuntimePhase.COMPLETED) startCampaignCompletionSync(joinRunId)
                            }
                        }
                    }
                )


            fedOpsClientManager =
                manager


            // ----------------------------------------------------
            // 7. Start FedOps participation
            // ----------------------------------------------------

            _uiState.update {
                it.copy(
                    closedJoinRunId = null, deviceSessionId = sessionId,
                    managerRunning =
                        true,

                    runtimePhase =
                        FederatedRuntimePhase.WAITING_FOR_SERVER,

                    currentRound =
                        null,

                    totalRounds =
                        null,

                    trainingLoss =
                        null,

                    trainingAccuracy =
                        null,

                    trainingSamples =
                        null,

                    localProgressMessage =
                        "",

                    // Starting the device client does not change the last observed Registry campaign.
                    runtimeMessage =
                        "Waiting for FedOps FL server",

                    errorMessage =
                        null
                )
            }


            manager.start()


            Log.i(
                TAG,
                "FedOps client started: " +
                        "taskId=${currentRuntimeKey()}, " +
                        "samples=$sampleCount, " +
                        "datasetUri=$datasetUri, " +
                        "flower=${_uiState.value.flowerAddress}"
            )

        } catch (
            t:
            Throwable
        ) {

            if (t is kotlinx.coroutines.CancellationException) throw t
            Log.e(
                TAG,
                "Unable to start FedOps client",
                t
            )


            fedOpsClientManager
                ?.close()


            fedOpsClientManager =
                null


            _uiState.update {
                it.copy(
                    managerRunning =
                        false,

                    runtimeMessage =
                        "Federated Training start failed",

                    errorMessage =
                        t.message
                            ?: t::class.java.simpleName
                )
            }
        }
    }


    // =========================================================
    // P1.5-D Campaign Completion Synchronization
    // =========================================================

    /**
     * Called automatically after the local Flower runtime reaches
     * FederatedRuntimePhase.COMPLETED.
     *
     * Local completion means:
     *
     *     final FIT_RES was produced / sent by the device.
     *
     * It does NOT mean:
     *
     *     FedOps Campaign aggregation, persistence, lifecycle update,
     *     and target Global Model commit are complete.
     *
     * Therefore the device polls the authenticated Participation
     * Manifest until campaignRun.status becomes a terminal success
     * state.
     */
    private fun startCampaignCompletionSync(expectedCampaignRunId: String) {

        if (
            campaignSyncJob
                ?.isActive ==
            true
        ) {
            return
        }

        val binding =
            _taskBinding.value

        if (
            binding ==
            null
        ) {

            _uiState.update {
                it.copy(
                    campaignSyncState =
                        FedOpsCampaignSyncState.ERROR,

                    campaignSyncMessage =
                        "Local FL completed, but no authenticated FedOps Task binding is available."
                )
            }

            return
        }

        val registryTaskId =
            binding.registryTaskId
                .trim()

        if (
            registryTaskId.isBlank()
        ) {

            _uiState.update {
                it.copy(
                    campaignSyncState =
                        FedOpsCampaignSyncState.ERROR,

                    campaignSyncMessage =
                        "Local FL completed, but Registry Task ID is missing."
                )
            }

            return
        }

        campaignSyncJob =
            viewModelScope.launch {

                _uiState.update {
                    it.copy(
                        campaignSyncState =
                            FedOpsCampaignSyncState.SERVER_FINALIZING,

                        campaignSyncMessage =
                            "Device training completed · waiting for FedOps Campaign finalization",

                        errorMessage =
                            null
                    )
                }

                repeat(
                    CAMPAIGN_POLL_MAX_ATTEMPTS
                ) {
                        attempt ->

                    val manifest =
                        try {

                            withContext(
                                Dispatchers.IO
                            ) {

                                fedOpsTaskRepository
                                    .getParticipationManifest(
                                        registryTaskId
                                    )
                            }

                        } catch (
                            t:
                            Throwable
                        ) {

                            Log.w(
                                TAG,
                                "Campaign sync poll failed: " +
                                        "attempt=${attempt + 1}",
                                t
                            )

                            _uiState.update {
                                it.copy(
                                    campaignSyncState =
                                        FedOpsCampaignSyncState.SERVER_FINALIZING,

                                    campaignSyncMessage =
                                        "Server finalizing · status refresh failed, retrying (${attempt + 1}/$CAMPAIGN_POLL_MAX_ATTEMPTS)"
                                )
                            }

                            delay(
                                CAMPAIGN_POLL_INTERVAL_MS
                            )

                            return@repeat
                        }


                    // ------------------------------------------------
                    // Guard against accidentally following another
                    // Campaign that starts after this device session.
                    // ------------------------------------------------

                    if (_taskBinding.value != binding || _uiState.value.campaignRunId != expectedCampaignRunId) return@launch

                    val actualCampaignRunId =
                        manifest
                            .campaignRunId
                            ?.trim()
                            ?.takeIf {
                                it.isNotBlank()
                            }

                    if (
                        expectedCampaignRunId !=
                        actualCampaignRunId
                    ) {

                        _uiState.update {
                            it.copy(
                                campaignSyncState =
                                    FedOpsCampaignSyncState.ERROR,

                                campaignSyncMessage =
                                    "Campaign Run changed during synchronization. " +
                                            "Expected $expectedCampaignRunId, " +
                                            "received $actualCampaignRunId.",

                                errorMessage =
                                    "FedOps Campaign Run mismatch"
                            )
                        }

                        return@launch
                    }


                    // ------------------------------------------------
                    // Refresh lifecycle facts from Web / Registry.
                    // ------------------------------------------------

                    _uiState.update {
                        it.copy(
                            campaignRunId =
                                actualCampaignRunId
                                    ?: it.campaignRunId,

                            campaignRunStatus =
                                manifest
                                    .campaignRunStatus,

                            campaignRunEndedAt =
                                manifest
                                    .campaignRunEndedAt,

                            serverCampaignStatus =
                                manifest
                                    .serverCampaignStatus,

                            serverCampaignEndedAt =
                                manifest
                                    .serverCampaignEndedAt,

                            registryModelVersion =
                                manifest
                                    .registryModelVersion,

                            baseGlobalModelVersion =
                                manifest
                                    .baseGlobalModelVersion,

                            targetGlobalModelVersion =
                                manifest
                                    .targetGlobalModelVersion,

                            campaignSyncState =
                                FedOpsCampaignSyncState.SERVER_FINALIZING,

                            campaignSyncMessage =
                                buildCampaignSyncMessage(
                                    manifest
                                )
                        ).withManifestLineage(binding, manifest)
                    }


                    // ------------------------------------------------
                    // Web Campaign status is the lifecycle truth.
                    // We do not equate local Round 5/5 with this state.
                    // ------------------------------------------------

                    val webCampaignCompleted =
                        isCampaignCompleted(
                            manifest
                                .campaignRunStatus
                        )

                    val serverCampaignCompleted =
                        isCampaignCompleted(
                            manifest
                                .serverCampaignStatus
                        )

                    /*
                     * P1.5-D correction:
                     *
                     * Web Campaign completion and aggregation-server
                     * completion are separate facts.
                     *
                     * Do not mark the device lifecycle as fully completed
                     * until an explicit server Campaign status is obtained.
                     */
                    if (
                        webCampaignCompleted &&
                        serverCampaignCompleted
                    ) {

                        _uiState.update {
                            it.copy(
                                campaignSyncState =
                                    FedOpsCampaignSyncState.CAMPAIGN_COMPLETED,

                                campaignSyncMessage =
                                    buildCampaignCompletedMessage(
                                        manifest
                                    ),

                                errorMessage =
                                    null
                            )
                        }

                        Log.i(
                            TAG,
                            "FedOps Web + server Campaign completed: " +
                                    "runId=${manifest.campaignRunId}, " +
                                    "base=${manifest.baseGlobalModelVersion}, " +
                                    "target=${manifest.targetGlobalModelVersion}, " +
                                    "serverStatus=${manifest.serverCampaignStatus}"
                        )

                        return@launch
                    }

                    if (
                        webCampaignCompleted
                    ) {

                        _uiState.update {
                            it.copy(
                                campaignSyncState =
                                    FedOpsCampaignSyncState
                                        .WEB_CAMPAIGN_COMPLETED_WAITING_SERVER,

                                campaignSyncMessage =
                                    "Web Campaign completed · waiting for explicit aggregation-server Campaign status"
                            )
                        }
                    }


                    delay(
                        CAMPAIGN_POLL_INTERVAL_MS
                    )
                }


                _uiState.update {
                    it.copy(
                        campaignSyncState =
                            FedOpsCampaignSyncState.TIMED_OUT,

                        campaignSyncMessage =
                            "Local FL completed, but FedOps Campaign did not reach completed state within the device polling window."
                    )
                }
            }
    }


    /**
     * Manual one-shot refresh for the Training screen.
     *
     * Useful when the automatic polling window timed out or when the
     * user wants to verify the latest Web lifecycle state.
     */
    fun refreshCampaignLifecycle() {

        val binding =
            _taskBinding.value
                ?: run {

                    _uiState.update {
                        it.copy(
                            campaignSyncState =
                                FedOpsCampaignSyncState.ERROR,

                            campaignSyncMessage =
                                "No authenticated FedOps Task is bound."
                        )
                    }

                    return
                }

        val requestedRun = _uiState.value.campaignRunId
        viewModelScope.launch {

            try {

                val manifest =
                    withContext(
                        Dispatchers.IO
                    ) {

                        fedOpsTaskRepository
                            .getParticipationManifest(
                                binding.registryTaskId
                            )
                    }

                if (_taskBinding.value != binding || _uiState.value.campaignRunId != requestedRun) return@launch
                check(manifest.runtimeKey == binding.runtimeKey && manifest.releaseId == binding.releaseId) {
                    "Campaign scope changed; refresh Task participation."
                }
                reconcileDeviceSession(manifest.campaignRunId, manifest.campaignRunStatus)
                _uiState.update {
                    it.copy(
                        serverReady = manifest.campaignRunStatus == "running" && manifest.serverReady == true,
                        flowerEndpointStatus = it.flowerEndpointStatus.takeIf { _ ->
                            it.campaignRunId == manifest.campaignRunId && manifest.campaignRunStatus == "running"
                        },
                        flowerAddress = if(manifest.campaignRunStatus == "running" && it.campaignRunId == manifest.campaignRunId) it.flowerAddress else null,
                        campaignRunId =
                            manifest.campaignRunId,

                        campaignRunStatus =
                            manifest.campaignRunStatus,

                        campaignRunEndedAt =
                            manifest.campaignRunEndedAt,

                        serverCampaignStatus =
                            manifest.serverCampaignStatus,

                        serverCampaignEndedAt =
                            manifest.serverCampaignEndedAt,

                        registryModelVersion =
                            manifest.registryModelVersion,

                        baseGlobalModelVersion =
                            manifest.baseGlobalModelVersion,

                        targetGlobalModelVersion =
                            manifest.targetGlobalModelVersion,

                        campaignSyncState =
                            resolveCampaignSyncState(
                                webStatus =
                                    manifest.campaignRunStatus,

                                serverStatus =
                                    manifest.serverCampaignStatus
                            ),

                        campaignSyncMessage =
                            buildLifecycleMessage(
                                manifest
                            ),

                        errorMessage =
                            null
                    ).withManifestLineage(binding, manifest)
                }

            } catch (
                t:
                Throwable
            ) {

                Log.e(
                    TAG,
                    "Unable to refresh FedOps Campaign lifecycle",
                    t
                )

                _uiState.update {
                    it.copy(
                        campaignSyncState =
                            FedOpsCampaignSyncState.ERROR,

                        campaignSyncMessage =
                            "Campaign lifecycle refresh failed",

                        errorMessage =
                            t.message
                                ?: t::class.java.simpleName
                    )
                }
            }
        }
    }


    private fun resolveCampaignSyncState(
        webStatus: String?,
        serverStatus: String?
    ): FedOpsCampaignSyncState {

        val webCompleted =
            isCampaignCompleted(
                webStatus
            )

        val serverCompleted =
            isCampaignCompleted(
                serverStatus
            )

        return when {
            webStatus in setOf("starting", "running") -> FedOpsCampaignSyncState.RUNNING
            webStatus in setOf("stopped", "failed") -> FedOpsCampaignSyncState.STOPPED

            webCompleted &&
                serverCompleted ->
                FedOpsCampaignSyncState.CAMPAIGN_COMPLETED

            webCompleted ->
                FedOpsCampaignSyncState
                    .WEB_CAMPAIGN_COMPLETED_WAITING_SERVER

            else ->
                FedOpsCampaignSyncState.SERVER_FINALIZING
        }
    }


    private fun buildLifecycleMessage(
        manifest:
        com.example.llamacppondevice.federated.task.FedOpsParticipationManifest
    ): String {

        val webCompleted =
            isCampaignCompleted(
                manifest.campaignRunStatus
            )

        val serverCompleted =
            isCampaignCompleted(
                manifest.serverCampaignStatus
            )

        return when {

            webCompleted &&
                serverCompleted ->
                buildCampaignCompletedMessage(
                    manifest
                )

            webCompleted ->
                "Web Campaign completed · server Campaign status has not been confirmed"

            else ->
                buildCampaignSyncMessage(
                    manifest
                )
        }
    }


    private fun isCampaignCompleted(
        status: String?
    ): Boolean {

        return when (
            status
                ?.trim()
                ?.lowercase()
        ) {
            "completed",
            "complete",
            "finished",
            "succeeded",
            "success" ->
                true

            else ->
                false
        }
    }


    private fun buildCampaignSyncMessage(
        manifest:
        com.example.llamacppondevice.federated.task.FedOpsParticipationManifest
    ): String {

        val status =
            manifest
                .campaignRunStatus
                ?: "unknown"

        val serverStatus =
            manifest
                .serverCampaignStatus
                ?: "unknown"

        return "Server finalizing · " +
                "Campaign=$status · " +
                "Server=$serverStatus"
    }


    private fun buildCampaignCompletedMessage(
        manifest:
        com.example.llamacppondevice.federated.task.FedOpsParticipationManifest
    ): String {

        val base =
            manifest
                .baseGlobalModelVersion

        val target =
            manifest
                .targetGlobalModelVersion

        val lineage =
            if (
                base != null &&
                target != null
            ) {
                "v$base → v$target"
            } else {
                "Unknown"
            }

        return "FedOps Web Campaign + aggregation-server Campaign completed"
    }


    // =========================================================
    // Stop Federated Training
    // =========================================================

    fun stopFederatedTraining() {
        _uiState.update { it.clearDeviceTraining() }
        executionStartJob?.cancel()

        campaignSyncJob
            ?.cancel()

        campaignSyncJob =
            null

        try {

            /*
             * close(), rather than only stop(), is intentional.
             *
             * The Manager owns its own CoroutineScope.
             * Next Start FL creates a completely fresh Manager.
             */
            fedOpsClientManager
                ?.close()

        } catch (
            t:
            Throwable
        ) {

            Log.w(
                TAG,
                "FedOps manager close failed",
                t
            )
        }


        fedOpsClientManager =
            null


        Log.i(
            TAG,
            "FedOps client stopped"
        )
    }


    // =========================================================
    // ViewModel Cleanup
    // =========================================================

    override fun onCleared() {

        campaignSyncJob
            ?.cancel()

        campaignSyncJob =
            null

        try {

            fedOpsClientManager
                ?.close()

        } catch (
            t:
            Throwable
        ) {

            Log.w(
                TAG,
                "FedOps manager cleanup failed",
                t
            )
        }


        fedOpsClientManager =
            null


        super.onCleared()
    }
}
