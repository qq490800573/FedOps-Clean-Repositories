package com.example.llamacppondevice

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.example.llamacppondevice.ui.components.FedOpsNavigation
import com.example.llamacppondevice.ui.auth.FedOpsAuthGate
import com.example.llamacppondevice.ui.components.FEDOPS_HOME_TAB
import com.example.llamacppondevice.ui.components.FEDERATED_TASK_TRAINING_TAB
import com.example.llamacppondevice.ui.components.FEDERATED_LOCAL_DATA_TAB
import com.example.llamacppondevice.ui.components.FEDERATED_DEVICE_MODEL_TAB
import com.example.llamacppondevice.ui.components.FEDERATED_MY_TASKS_TAB
import com.example.llamacppondevice.ui.components.FEDERATED_REGISTRY_TAB
import com.example.llamacppondevice.ui.screens.federated.FedOpsRegistryScreen
import com.example.llamacppondevice.ui.screens.HomeScreen
import com.example.llamacppondevice.ui.screens.AiModelScreen
import com.example.llamacppondevice.ui.screens.ChatScreen
import com.example.llamacppondevice.ui.screens.DownloadScreen
import com.example.llamacppondevice.ui.screens.ModelManagementScreen
import com.example.llamacppondevice.ui.screens.MemoryManageScreen
import com.example.llamacppondevice.ui.screens.RagDocumentScreen
import com.example.llamacppondevice.ui.screens.RagOnlyTestScreen
import com.example.llamacppondevice.ui.screens.SetupCheckScreen
import com.example.llamacppondevice.ui.screens.federated.FederatedTaskTrainingScreen
import com.example.llamacppondevice.ui.screens.federated.LocalDataScreen
import com.example.llamacppondevice.ui.screens.federated.DeviceModelsScreen
import com.example.llamacppondevice.ui.screens.federated.FedOpsMyTasksScreen
import com.example.llamacppondevice.ui.theme.LlamacppondeviceTheme
import com.example.llamacppondevice.federated.account.FedOpsSessionState
import com.example.llamacppondevice.viewmodel.DeviceStatusViewModel
import com.example.llamacppondevice.viewmodel.MainViewModel
import com.example.llamacppondevice.viewmodel.FederatedLearningViewModel
import com.example.llamacppondevice.viewmodel.FedOpsAccountViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private val federatedViewModel: FederatedLearningViewModel by viewModels()
    private val accountViewModel: FedOpsAccountViewModel by viewModels()

    private val deviceStatusViewModel: DeviceStatusViewModel by viewModels()

    override fun onStart() {
        super.onStart()
        deviceStatusViewModel.setForeground(true)
    }
    override fun onStop() {
        deviceStatusViewModel.setForeground(false)
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        deviceStatusViewModel.observeAccount(accountViewModel)

        setContent {
            LlamacppondeviceTheme {

                val authState by accountViewModel.uiState.collectAsState()
                LaunchedEffect(authState.sessionState) {
                    if (authState.sessionState !is FedOpsSessionState.LoggedIn) federatedViewModel.clearTaskBinding()
                }

                FedOpsAuthGate(
                    accountViewModel = accountViewModel
                ) {

                    MainScreen(
                        viewModel = viewModel,
                        federatedViewModel = federatedViewModel,
                        accountViewModel = accountViewModel,
                        deviceStatusViewModel = deviceStatusViewModel
                    )
                }
            }
        }
    }
}

@Composable
fun MainScreen(
    viewModel: MainViewModel,
    federatedViewModel: FederatedLearningViewModel,
    accountViewModel: FedOpsAccountViewModel,
    deviceStatusViewModel: DeviceStatusViewModel
) {
    val datasetContext=androidx.compose.ui.platform.LocalContext.current
    val tensorDatasetPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) {
            runCatching { datasetContext.contentResolver.takePersistableUriPermission(uri,android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            federatedViewModel.selectGenericTensorDataset(uri)
        }
    }
    // After authentication, P1.5 starts from the account-scoped Task list.
    var selectedTab by remember { mutableIntStateOf(FEDERATED_MY_TASKS_TAB) }
    var showHome by remember { mutableStateOf(false) }

    val downloadState by viewModel.downloadState.collectAsState()
    val models by viewModel.models.collectAsState()
    val currentModel by viewModel.currentModel.collectAsState()
    val engineState by viewModel.engineState.collectAsState()
    val inferenceConfig by viewModel.inferenceConfig.collectAsState()
    val messages by viewModel.messages.collectAsState()
    val isRagEnabled by viewModel.isRagEnabled.collectAsState()
    val isIndexing by viewModel.isIndexing.collectAsState()
    val documentNames by viewModel.documentNames.collectAsState(initial = emptyList())
    val ragError by viewModel.ragError.collectAsState()
    val embeddingModelDownloaded by viewModel.embeddingModelDownloaded.collectAsState()
    val embeddingDownloadState by viewModel.embeddingDownloadState.collectAsState()
    val embeddingModelLoaded by viewModel.embeddingModelLoaded.collectAsState()
    val isMemoryEnabled by viewModel.isMemoryEnabled.collectAsState()
    val isServerMemoryEnabled by viewModel.isServerMemoryEnabled.collectAsState()
    val agentEnabled by viewModel.agentEnabled.collectAsState()
    val isThinkingControlSupported by viewModel.isThinkingControlSupported.collectAsState()
    val showReActLog by viewModel.showReActLog.collectAsState()
    val reactLogText by viewModel.reactLogText.collectAsState()
    val isResponding by viewModel.isResponding.collectAsState()
    val responseStartMs by viewModel.responseStartMs.collectAsState()
    val ragOnlyResults by viewModel.ragOnlyResults.collectAsState()
    val ragOnlySearching by viewModel.ragOnlySearching.collectAsState()
    val ragOnlyError by viewModel.ragOnlyError.collectAsState()
    val localMemoryItems by viewModel.localMemoryItems.collectAsState()
    val localMemoryCount by viewModel.localMemoryCount.collectAsState()
    val serverSummary by viewModel.serverSummary.collectAsState()
    val serverProfile by viewModel.serverProfile.collectAsState()
    val serverHits by viewModel.serverHits.collectAsState()
    val memoryManageLoading by viewModel.memoryManageLoading.collectAsState()
    val memoryManageMessage by viewModel.memoryManageMessage.collectAsState()
    val federatedState by federatedViewModel.uiState.collectAsState()
    val accountState by accountViewModel.uiState.collectAsState()
    // Keep Device Models bound after Participation checks, including while an
    // expired grant blocks training. Verification must remain reachable.
    LaunchedEffect(accountState.taskBinding, accountState.manifestLoading) {
        val binding = accountState.taskBinding
        when {
            binding?.participationApproved != true -> {
                if (federatedViewModel.taskBinding.value != null) federatedViewModel.clearTaskBinding()
            }
            accountState.manifestLoading -> federatedViewModel.stopFederatedTraining()
            federatedViewModel.taskBinding.value != binding -> federatedViewModel.bindTask(binding)
        }
    }
    val availableDeviceAgents by viewModel.availableDeviceAgents.collectAsState()
    val selectedDeviceAgentId by viewModel.selectedDeviceAgentId.collectAsState()
    LaunchedEffect(selectedTab, federatedState.datasetUri) {
        viewModel.setDeviceAgentDatasetUri(federatedState.datasetUri)
        if (selectedTab == 3) viewModel.refreshDeviceAgents()
    }


    val accountUser =
        (
            accountState.sessionState
                as?
                FedOpsSessionState.LoggedIn
        )?.user

    FedOpsNavigation(
        selectedTab = if (showHome) FEDOPS_HOME_TAB else selectedTab,
        onSelectTab = {
            selectedTab = it
            showHome = false
        },
        onHomeClick = {
            showHome = true
        },
        accountLabel = "Connected · " + (accountUser?.displayName ?: accountUser?.username ?: "FedOps User"),
        onLogout = {

            /*
             * clearTaskBinding() closes/stops the current FL lifecycle and
             * removes the account-scoped Runtime binding before Web logout.
             */
            federatedViewModel
                .clearTaskBinding()

            accountViewModel
                .logout()
        }
    ) { innerPadding ->
        if (showHome) {
            HomeScreen(
                modelCount = models.size,
                currentModelName = currentModel?.name,
                embeddingModelDownloaded = embeddingModelDownloaded,
                downloadState = downloadState,
                embeddingDownloadState = embeddingDownloadState,
                onNavigate = {
                    selectedTab = it
                    showHome = false
                },
                modifier = Modifier.padding(innerPadding)
            )
        } else when (selectedTab) {
            0 -> SetupCheckScreen(
                models = models,
                currentModel = currentModel,
                downloadState = downloadState,
                embeddingModelDownloaded = embeddingModelDownloaded,
                embeddingDownloadState = embeddingDownloadState,
                onRefreshModels = { viewModel.refreshModels() },
                onStartModelDownload = { viewModel.startDownload(null) },
                onCancelModelDownload = { viewModel.cancelDownload() },
                onCheckEmbeddingModel = { viewModel.checkEmbeddingModel() },
                onDownloadEmbeddingModel = { viewModel.downloadEmbeddingModel() },
                modifier = Modifier.padding(innerPadding)
            )
            1 -> DownloadScreen(
                downloadState = downloadState,
                onDownloadClick = { url -> viewModel.startDownload(url) },
                onCancelClick = { viewModel.cancelDownload() },
                modifier = Modifier.padding(innerPadding)
            )
            2 -> ModelManagementScreen(
                models = models,
                currentModelId = currentModel?.id,
                onModelSelect = { modelId -> viewModel.selectModel(modelId) },
                onModelDelete = { modelId -> viewModel.deleteModel(modelId) },
                onRefresh = { viewModel.refreshModels() },
                modifier = Modifier.padding(innerPadding)
            )
            3 -> ChatScreen(
                currentModel = currentModel,
                availableDeviceAgents = availableDeviceAgents,
                selectedDeviceAgentId = selectedDeviceAgentId,
                onSelectDeviceAgent = { viewModel.selectDeviceAgent(it) },
                engineState = engineState,
                messages = messages,
                isRagEnabled = isRagEnabled,
                isMemoryEnabled = isMemoryEnabled,
                isServerMemoryEnabled = isServerMemoryEnabled,
                isAgentEnabled = agentEnabled,
                isThinkingEnabled = inferenceConfig.thinkingEnabled,
                isThinkingControlSupported = isThinkingControlSupported,
                showReActLog = showReActLog,
                reactLogText = reactLogText,
                isResponding = isResponding,
                responseStartMs = responseStartMs,
                onSendMessage = { message -> viewModel.sendMessage(message) },
                onLoadModel = { viewModel.loadCurrentModel() },
                onUnloadModel = { viewModel.unloadModel() },
                onStopGeneration = { viewModel.stopGeneration() },
                onClearChat = { viewModel.clearMessages() },
                onToggleRag = { viewModel.toggleRag() },
                onToggleMemory = { viewModel.toggleMemory() },
                onToggleServerMemory = { viewModel.toggleServerMemory() },
                onToggleAgent = { viewModel.toggleAgentMode() },
                onToggleThinking = { viewModel.toggleThinking() },
                onToggleReActLog = { viewModel.toggleReActLog() },
                modifier = Modifier.padding(innerPadding)
            )
            4 -> RagDocumentScreen(
                documentNames = documentNames,
                isIndexing = isIndexing,
                errorMessage = ragError,
                embeddingModelDownloaded = embeddingModelDownloaded,
                embeddingDownloadState = embeddingDownloadState,
                onNavigateBack = { selectedTab = 3 },
                onIndexDocument = { uri -> viewModel.indexDocument(uri) },
                onDeleteDocument = { documentName -> viewModel.deleteDocument(documentName) },
                onClearError = { viewModel.clearRagError() },
                onCheckEmbeddingModel = { viewModel.checkEmbeddingModel() },
                onDownloadEmbeddingModel = { viewModel.downloadEmbeddingModel() },
                onDeleteEmbeddingModel = { viewModel.deleteEmbeddingModel() },
                onDevResetRagData = { viewModel.resetRagDataForDev() },
                modifier = Modifier.padding(innerPadding)
            )
            5 -> {
                val stepsPrediction by viewModel.stepsPrediction.collectAsState()
                val weightPrediction by viewModel.weightPrediction.collectAsState()

                Box(Modifier.padding(innerPadding).consumeWindowInsets(innerPadding)) {
                    AiModelScreen(
                        onNavigateBack = { selectedTab = 3 },
                        ecgDatasetUri = federatedState.datasetUri,
                        onPredictSteps = { steps, hour, dow ->
                            viewModel.predictSteps(steps, hour, dow)
                        },
                        onPredictWeight = { dates, weights, bmis ->
                            viewModel.predictWeight(dates, weights, bmis)
                        },
                        stepsPredictionResult = stepsPrediction,
                        weightPredictionResult = weightPrediction
                    )
                }
            }
            6 -> RagOnlyTestScreen(
                embeddingModelDownloaded = embeddingModelDownloaded,
                embeddingModelLoaded = embeddingModelLoaded,
                embeddingDownloadState = embeddingDownloadState,
                isSearching = ragOnlySearching,
                errorMessage = ragOnlyError,
                results = ragOnlyResults,
                onCheckEmbeddingModel = { viewModel.checkEmbeddingModel() },
                onDownloadEmbeddingModel = { viewModel.downloadEmbeddingModel() },
                onLoadEmbeddingModel = { viewModel.loadEmbeddingModelForRagOnly() },
                onUnloadEmbeddingModel = { viewModel.unloadEmbeddingModelForRagOnly() },
                onSearch = { query -> viewModel.searchRagOnly(query) },
                onClearResults = { viewModel.clearRagOnlyResults() },
                onClearError = { viewModel.clearRagOnlyError() },
                modifier = Modifier.padding(innerPadding)
            )
            7 -> MemoryManageScreen(
                isLoading = memoryManageLoading,
                message = memoryManageMessage,
                localCount = localMemoryCount,
                localItems = localMemoryItems,
                serverSummary = serverSummary,
                serverProfile = serverProfile,
                serverHits = serverHits,
                onRefresh = { query -> viewModel.refreshMemoryManagement(query) },
                onClearLocal = { viewModel.clearLocalMemory() },
                onClearServer = { viewModel.clearServerMemory() },
                modifier = Modifier.padding(innerPadding)
            )
            FEDERATED_REGISTRY_TAB -> {
                if (accountUser == null) {
                    LaunchedEffect(Unit) { selectedTab = FEDERATED_MY_TASKS_TAB }
                } else key(accountUser) {
                    FedOpsRegistryScreen(
                        onMyTasks = {
                            accountViewModel.loadOwnedTasks()
                            selectedTab = FEDERATED_MY_TASKS_TAB
                        },
                        modifier = Modifier.padding(innerPadding)
                    )
                }
            }
            FEDERATED_MY_TASKS_TAB -> {

                val user =
                    accountUser

                if (
                    user != null
                ) {

                    FedOpsMyTasksScreen(
                        user =
                            user,

                        tasks =
                            accountState.tasks,

                        tasksLoading =
                            accountState.tasksLoading,

                        manifestLoading =
                            accountState.manifestLoading,

                        selectedTask =
                            accountState.selectedTask,

                        selectedManifest =
                            accountState.selectedManifest,

                        taskBinding =
                            accountState.taskBinding,

                        errorMessage =
                            accountState.errorMessage,

                        onRefresh = {
                            accountViewModel
                                .loadOwnedTasks()
                        },

                        onSelectTask = { task ->
                            accountViewModel
                                .selectTask(
                                    task
                                )
                        },

                        onOpenArtifacts = { binding ->
                            federatedViewModel.bindTask(binding);selectedTab=FEDERATED_DEVICE_MODEL_TAB;showHome=false
                        },
                        onOpenLocalUtility = { binding ->
                            federatedViewModel.bindTask(binding);selectedTab=FEDERATED_LOCAL_DATA_TAB;showHome=false
                        },
                        onEnterTask = { binding ->

                            federatedViewModel
                                .bindTask(
                                    binding
                                )

                            selectedTab =
                                FEDERATED_TASK_TRAINING_TAB

                            showHome =
                                false
                        },

                        onLogout = {

                            federatedViewModel
                                .clearTaskBinding()

                            accountViewModel
                                .logout()
                        },

                        modifier =
                            Modifier.padding(
                                innerPadding
                            )
                    )
                }
            }

            FEDERATED_TASK_TRAINING_TAB -> FederatedTaskTrainingScreen(
                state = federatedState,
                participationRefreshing = accountState.manifestLoading,
                onCheckServer = {
                    val selected = accountViewModel.uiState.value.selectedTask
                    if (federatedState.managerRunning || selected == null) {
                        federatedViewModel.checkFedOpsServer()
                    } else {
                        accountViewModel.selectTask(selected) { binding ->
                            if (binding.participationApproved) {
                                if (federatedViewModel.taskBinding.value != binding) {
                                    federatedViewModel.bindTask(binding)
                                }
                                federatedViewModel.checkFedOpsServer()
                            }
                        }
                    }
                },
                onStartTraining = {
                    val current = accountViewModel.uiState.value
                    if (!current.manifestLoading && current.taskBinding?.participationApproved == true &&
                        current.taskBinding == federatedViewModel.taskBinding.value
                    ) federatedViewModel.startFederatedTraining()
                },
                onStopTraining = {
                    federatedViewModel.stopFederatedTraining()
                },
                onRefreshCampaign = {
                    federatedViewModel.refreshCampaignLifecycle()
                },
                modifier = Modifier.padding(innerPadding)
            )
            FEDERATED_LOCAL_DATA_TAB -> LocalDataScreen(
                state = federatedState,
                onImportDataset = { tensorDatasetPicker.launch(com.example.llamacppondevice.federated.data.LocalSourceRegistry.localImportMimeTypes) },
                onRefreshSources = { federatedViewModel.refreshDataSources() },
                onRefreshHealth = { federatedViewModel.refreshDataSources(includeHealth=true) },
                onSelectDataset = { federatedViewModel.selectDataSource(it) },
                modifier = Modifier.padding(innerPadding)
            )
            FEDERATED_DEVICE_MODEL_TAB -> {
                val deviceStatus by deviceStatusViewModel.status.collectAsState()
                val deviceCapabilities by deviceStatusViewModel.capabilities.collectAsState()
                key(deviceStatus.scope?.storageKey, federatedState.registryTaskId) {
                    DeviceModelsScreen(
                        state = federatedState,
                        deviceStatus = deviceStatus,
                        localCapabilities = deviceCapabilities,
                        onRefreshStatus = deviceStatusViewModel::refresh,
                        modifier = Modifier.padding(innerPadding)
                    )
                }
            }
        }
    }
}
