package com.example.llamacppondevice.viewmodel

import android.app.Application
import com.example.llamacppondevice.deviceagent.DeviceAgentGateway
import com.example.llamacppondevice.deviceagent.DeviceAgentRequest
import com.example.llamacppondevice.deviceagent.DeviceAgentDescriptor
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.llamacppondevice.aimodel.StepsOnnxModel
import com.example.llamacppondevice.aimodel.WeightsOnnxModel
import com.example.llamacppondevice.data.DownloadState
import com.example.llamacppondevice.data.InferenceConfig
import com.example.llamacppondevice.data.ModelInfo
import com.example.llamacppondevice.llama.InferenceEngine
import com.example.llamacppondevice.manager.ChatManager
import com.example.llamacppondevice.manager.ModelDownloadManager
import com.example.llamacppondevice.manager.ModelStorageManager
import com.example.llamacppondevice.memory.MemoryManager
import com.example.llamacppondevice.memory.data.ChatMessageEntity
import com.example.llamacppondevice.memory.server.ServerMemoryHit
import com.example.llamacppondevice.agent.AgentPrompts
import com.example.llamacppondevice.agent.AgentScenario
import com.example.llamacppondevice.agent.AgentPromptConfig
import com.example.llamacppondevice.agent.AgentRuntimeConfigLoader
import com.example.llamacppondevice.rag.RagConfig
import com.example.llamacppondevice.rag.data.DocumentChunk
import com.example.llamacppondevice.ui.screens.Message
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONObject

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val downloadManager = ModelDownloadManager(application)
    private val storageManager = ModelStorageManager(application)
    private val chatManager = ChatManager(application)
    private val memoryManager: MemoryManager = chatManager.getMemoryManager()

    // Download State
    private val _downloadState = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val downloadState: StateFlow<DownloadState> = _downloadState.asStateFlow()

    // Model Management
    val models: StateFlow<List<ModelInfo>> = storageManager.models
    val currentModel: StateFlow<ModelInfo?> = storageManager.currentModel

    private val deviceAgents = DeviceAgentGateway(application)
    private val _selectedDeviceAgentId = MutableStateFlow<String?>(null)
    val selectedDeviceAgentId: StateFlow<String?> = _selectedDeviceAgentId.asStateFlow()
    private val _availableDeviceAgents = MutableStateFlow<List<DeviceAgentDescriptor>>(emptyList())
    val availableDeviceAgents: StateFlow<List<DeviceAgentDescriptor>> = _availableDeviceAgents.asStateFlow()
    private var preparedAgentDatasetUri: String? = null

    fun refreshDeviceAgents() {
        _availableDeviceAgents.value = deviceAgents.listAgents()
        if (_selectedDeviceAgentId.value !in _availableDeviceAgents.value.map { it.id }) {
            _selectedDeviceAgentId.value = null
        }
    }
    fun selectDeviceAgent(agentId: String?) {
        refreshDeviceAgents()
        require(agentId == null || _availableDeviceAgents.value.any { it.id == agentId }) { "Agent not registered" }
        _selectedDeviceAgentId.value = agentId
    }
    fun setDeviceAgentDatasetUri(uri: String?) { preparedAgentDatasetUri = uri }

    // Chat
    val engineState: StateFlow<InferenceEngine.State> = chatManager.engineState
    val inferenceConfig: StateFlow<InferenceConfig> = chatManager.inferenceConfig
    val isThinkingControlSupported: StateFlow<Boolean> = chatManager.isThinkingControlSupported

    private val _messages = MutableStateFlow<List<Message>>(emptyList())
    val messages: StateFlow<List<Message>> = _messages.asStateFlow()

    // RAG
    private val ragManager = chatManager.getRagManager()
    val isRagEnabled: StateFlow<Boolean> = ragManager.isRagEnabled
    val isIndexing: StateFlow<Boolean> = ragManager.isIndexing
    val documentNames: Flow<List<String>> = ragManager.getDocumentNames()

    private val _ragError = MutableStateFlow<String?>(null)
    val ragError: StateFlow<String?> = _ragError.asStateFlow()

    private val _embeddingModelDownloaded = MutableStateFlow(false)
    val embeddingModelDownloaded: StateFlow<Boolean> = _embeddingModelDownloaded.asStateFlow()

    private val _embeddingDownloadState = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val embeddingDownloadState: StateFlow<DownloadState> = _embeddingDownloadState.asStateFlow()

    private val _embeddingModelLoaded = MutableStateFlow(false)
    val embeddingModelLoaded: StateFlow<Boolean> = _embeddingModelLoaded.asStateFlow()

    private val _ragOnlyResults = MutableStateFlow<List<DocumentChunk>>(emptyList())
    val ragOnlyResults: StateFlow<List<DocumentChunk>> = _ragOnlyResults.asStateFlow()

    private val _ragOnlySearching = MutableStateFlow(false)
    val ragOnlySearching: StateFlow<Boolean> = _ragOnlySearching.asStateFlow()

    private val _ragOnlyError = MutableStateFlow<String?>(null)
    val ragOnlyError: StateFlow<String?> = _ragOnlyError.asStateFlow()

    private val _agentEnabled = MutableStateFlow(false)
    val agentEnabled: StateFlow<Boolean> = _agentEnabled.asStateFlow()

    private val _showReActLog = MutableStateFlow(false)
    val showReActLog: StateFlow<Boolean> = _showReActLog.asStateFlow()

    private val _reactLogText = MutableStateFlow("")
    val reactLogText: StateFlow<String> = _reactLogText.asStateFlow()

    private val _isResponding = MutableStateFlow(false)
    val isResponding: StateFlow<Boolean> = _isResponding.asStateFlow()

    private val _responseStartMs = MutableStateFlow(0L)
    val responseStartMs: StateFlow<Long> = _responseStartMs.asStateFlow()
    val isMemoryEnabled: StateFlow<Boolean> = memoryManager.isMemoryEnabled
    val isServerMemoryEnabled: StateFlow<Boolean> = chatManager.isServerMemoryEnabled
    @Volatile private var lastBackfillMs: Long = 0L

    private val _localMemoryItems = MutableStateFlow<List<ChatMessageEntity>>(emptyList())
    val localMemoryItems: StateFlow<List<ChatMessageEntity>> = _localMemoryItems.asStateFlow()

    private val _localMemoryCount = MutableStateFlow(0)
    val localMemoryCount: StateFlow<Int> = _localMemoryCount.asStateFlow()

    private val _serverSummary = MutableStateFlow<String?>(null)
    val serverSummary: StateFlow<String?> = _serverSummary.asStateFlow()

    private val _serverProfile = MutableStateFlow<String?>(null)
    val serverProfile: StateFlow<String?> = _serverProfile.asStateFlow()

    private val _serverHits = MutableStateFlow<List<ServerMemoryHit>>(emptyList())
    val serverHits: StateFlow<List<ServerMemoryHit>> = _serverHits.asStateFlow()

    private val _memoryManageLoading = MutableStateFlow(false)
    val memoryManageLoading: StateFlow<Boolean> = _memoryManageLoading.asStateFlow()

    private val _memoryManageMessage = MutableStateFlow<String?>(null)
    val memoryManageMessage: StateFlow<String?> = _memoryManageMessage.asStateFlow()

    // AI Model Predictions
    private val _stepsPrediction = MutableStateFlow<Float?>(null)
    val stepsPrediction: StateFlow<Float?> = _stepsPrediction.asStateFlow()

    private val _weightPrediction = MutableStateFlow<Float?>(null)
    val weightPrediction: StateFlow<Float?> = _weightPrediction.asStateFlow()

    // Lazy initialization of ONNX models
    private val stepsModel: StepsOnnxModel by lazy {
        StepsOnnxModel(application)
    }

    private val weightsModel: WeightsOnnxModel by lazy {
        WeightsOnnxModel(application)
    }

    init {
        // 초기화
        viewModelScope.launch {
            storageManager.refreshModels()
            // 임베딩 모델 상태 확인 및 자동 다운로드
            checkEmbeddingModel()
        }
    }

    // RAG Embedding Model Functions
    fun checkEmbeddingModel() {
        viewModelScope.launch {
            val isDownloaded = ragManager.isEmbeddingModelDownloaded()
            _embeddingModelDownloaded.value = isDownloaded
            _embeddingModelLoaded.value = ragManager.isEmbeddingModelLoaded()
        }
    }

    fun downloadEmbeddingModel() {
        viewModelScope.launch(Dispatchers.IO) {
            ragManager.downloadEmbeddingModel()
                .collect { state ->
                    _embeddingDownloadState.value = state

                    // 다운로드 완료 시 상태 업데이트
                    if (state is DownloadState.Success) {
                        _embeddingModelDownloaded.value = true
                    }
                }
        }
    }

    fun deleteEmbeddingModel() {
        viewModelScope.launch {
            try {
                val deleted = ragManager.deleteEmbeddingModel()
                if (deleted) {
                    _embeddingModelDownloaded.value = false
                    _embeddingDownloadState.value = DownloadState.Idle
                    _embeddingModelLoaded.value = false
                }
            } catch (e: Exception) {
                e.printStackTrace()
                // TODO: Show error message
            }
        }
    }

    fun loadEmbeddingModelForRagOnly() {
        viewModelScope.launch {
            try {
                val loaded = ragManager.loadEmbeddingModel()
                _embeddingModelLoaded.value = loaded
                if (!loaded) {
                    _ragOnlyError.value = "임베딩 모델 로드 실패"
                }
            } catch (e: Exception) {
                _ragOnlyError.value = e.message ?: "임베딩 모델 로드 실패"
            }
        }
    }

    fun unloadEmbeddingModelForRagOnly() {
        viewModelScope.launch {
            try {
                ragManager.unloadEmbeddingModel()
            } finally {
                _embeddingModelLoaded.value = false
            }
        }
    }

    fun searchRagOnly(query: String, topK: Int = RagConfig.DEFAULT_TOP_K) {
        viewModelScope.launch {
            if (query.isBlank()) {
                _ragOnlyError.value = "검색어를 입력하세요."
                return@launch
            }

            try {
                _ragOnlySearching.value = true
                _ragOnlyError.value = null
                _ragOnlyResults.value = ragManager.retrieveRelevantChunks(query, topK)
            } catch (e: Exception) {
                _ragOnlyResults.value = emptyList()
                _ragOnlyError.value = e.message ?: "RAG 검색 실패"
            } finally {
                _ragOnlySearching.value = false
            }
        }
    }

    fun clearRagOnlyResults() {
        _ragOnlyResults.value = emptyList()
    }

    fun clearRagOnlyError() {
        _ragOnlyError.value = null
    }

    // Download Functions
    fun startDownload(url: String? = null) {
        viewModelScope.launch {
            downloadManager.downloadModel(url)
                .collect { state ->
                    _downloadState.value = state

                    // 다운로드 완료 시 자동으로 모델 추가
                    if (state is DownloadState.Success) {
                        storageManager.addModel(state.modelInfo)
                    }
                }
        }
    }

    fun cancelDownload() {
        downloadManager.cancelDownload()
    }

    // Model Management Functions
    fun selectModel(modelId: String) {
        viewModelScope.launch {
            storageManager.setCurrentModel(modelId)
        }
    }

    fun deleteModel(modelId: String) {
        viewModelScope.launch {
            val success = storageManager.deleteModel(modelId)
            if (!success) {
                // TODO: Show error message
            }
        }
    }

    fun refreshModels() {
        viewModelScope.launch {
            storageManager.refreshModels()
        }
    }

    // Chat Functions
    fun loadCurrentModel() {
        val model = currentModel.value ?: return

        viewModelScope.launch(Dispatchers.Default) {
            try {
                // 모델 로드 시 자동으로 설정된 시스템 프롬프트 적용
                chatManager.loadModel(model, applySystemPrompt = true)
            } catch (e: Exception) {
                e.printStackTrace()
                // TODO: Show error message
            }
        }
    }

    fun sendMessage(userMessage: String) {
        if (userMessage.isBlank()) return

        // 사용자 메시지 추가
        val userMsg = Message(text = userMessage, isUser = true)
        _messages.value = _messages.value + userMsg

        // AI 응답 플레이스홀더 추가
        val assistantMsg = Message(text = "", isUser = false)
        _messages.value = _messages.value + assistantMsg
        _reactLogText.value = ""
        _isResponding.value = true
        _responseStartMs.value = android.os.SystemClock.elapsedRealtime()

        viewModelScope.launch(Dispatchers.Default) {
            val responseBuilder = StringBuilder()
            if (isMemoryEnabled.value) {
                runCatching { memoryManager.storeUserMessage(userMessage) }
            }

            try {
                if (_selectedDeviceAgentId.value != null) {
                    val agentId = requireNotNull(_selectedDeviceAgentId.value)
                    val normalized = userMessage.lowercase()
                    val operation = if (listOf("status", "상태", "버전", "version", "ready", "model", "모델").any { normalized.contains(it) }) "status" else "predict"
                    val index = Regex("\\d+").find(userMessage)?.value?.toIntOrNull()?.minus(1) ?: 0
                    val result = deviceAgents.invoke(DeviceAgentRequest(
                        agentId = agentId, operationId = operation,
                        datasetUri = preparedAgentDatasetUri,
                        sampleIndex = if (operation == "predict") index else 0
                    ))
                    responseBuilder.append(result.text)
                    updateLastAssistantMessage(result.text)
                } else if (_agentEnabled.value) {
                    val finalText = runAgentStream(userMessage)
                    responseBuilder.append(finalText)
                    updateLastAssistantMessage(responseBuilder.toString())
                } else {
                    chatManager.sendMessage(userMessage)
                        .collect { token ->
                            responseBuilder.append(token)
                            updateLastAssistantMessage(responseBuilder.toString())
                        }
                }
            } catch (e: Exception) {
                e.printStackTrace()

                // 에러 메시지로 교체
                updateLastAssistantMessage("오류가 발생했습니다: ${e.message}")
            } finally {
                if (isMemoryEnabled.value) {
                    val assistantText = stripLatencySuffix(responseBuilder.toString())
                    if (assistantText.isNotBlank()) {
                        runCatching { memoryManager.storeAssistantMessage(assistantText) }
                        val now = System.currentTimeMillis()
                        if (now - lastBackfillMs >= 15_000L) {
                            lastBackfillMs = now
                            runCatching { memoryManager.runEmbeddingBackfillOnce() }
                        }
                    }
                }
                _isResponding.value = false
            }
        }
    }

    fun toggleAgentMode() {
        _agentEnabled.value = !_agentEnabled.value
    }

    fun toggleThinking() {
        if (!isThinkingControlSupported.value) return

        viewModelScope.launch(Dispatchers.Default) {
            runCatching {
                chatManager.setThinkingEnabled(!inferenceConfig.value.thinkingEnabled)
                clearMessages()
            }.onFailure { e ->
                Log.e("MainViewModel", "Failed to toggle thinking mode", e)
            }
        }
    }

    fun toggleReActLog() {
        _showReActLog.value = !_showReActLog.value
        if (!_showReActLog.value) {
            _reactLogText.value = ""
        }
    }

    private fun updateLastAssistantMessage(text: String) {
        val updatedMessages = _messages.value.toMutableList()
        val lastIndex = updatedMessages.lastIndex
        if (lastIndex >= 0) {
            updatedMessages[lastIndex] = updatedMessages[lastIndex].copy(text = text)
            _messages.value = updatedMessages
        }
    }

    private suspend fun runAgentStream(userMessage: String): String {
        val totalStart = android.os.SystemClock.elapsedRealtime()
        val promptConfig = AgentPrompts.loadConfig(getApplication())
        val runtimeConfig = AgentRuntimeConfigLoader.loadConfig(getApplication())
        val scenario = selectScenario(promptConfig, userMessage, runtimeConfig.routerMaxTokens)
        val includeRagTool = shouldIncludeRagTool(
            userMessage,
            scenario,
            runtimeConfig.ragDecisionMaxTokens
        )
        val finalLanguage = if (containsKorean(userMessage)) "Korean" else "English"
        val messageForAgent = chatManager.buildMemoryAugmentedPrompt(userMessage)
        var prompt = AgentPrompts.buildAgentPrompt(
            config = promptConfig,
            userMessage = messageForAgent,
            scenario = scenario,
            showReActLog = _showReActLog.value,
            finalLanguage = finalLanguage,
            includeRagTool = includeRagTool,
            reactRulesEnabled = runtimeConfig.reactRulesEnabled,
            reactRulesDisabled = runtimeConfig.reactRulesDisabled
        )

        var transcript = StringBuilder()
        val streamToLog = _showReActLog.value
        if (streamToLog) {
            transcript.append("Router: ").append(scenario.name).append("\n")
            transcript.append("RAG gate: ").append(if (includeRagTool) "YES" else "NO").append("\n")
        }

        repeat(runtimeConfig.maxToolIterations) { iteration ->
            if (streamToLog) {
                transcript.append("ReAct iteration: ")
                    .append(iteration + 1)
                    .append("/")
                    .append(runtimeConfig.maxToolIterations)
                    .append("\n")
            }
            val output = streamCompletion(
                prompt = prompt,
                transcript = transcript,
                streamToUi = streamToLog,
                streamFinalToUi = true
            )
            val toolCall = parseToolCall(output)
            if (toolCall == null) {
                var finalAnswer = extractFinalAnswer(output)
                if (isScenarioLabel(finalAnswer)) {
                    finalAnswer = if (containsKorean(userMessage)) {
                        "안녕하세요! 무엇을 도와드릴까요?"
                    } else {
                        "Hi! How can I help you?"
                    }
                }
                val totalMs = android.os.SystemClock.elapsedRealtime() - totalStart
                val finalWithTime = "$finalAnswer\n\n[Total time: ${formatDuration(totalMs)}]"
                updateLastAssistantMessage(finalWithTime)
                if (streamToLog) {
                    transcript.append("Final: ").append(finalAnswer).append("\n")
                    transcript.append("Total time: ").append(formatDuration(totalMs)).append("\n")
                    _reactLogText.value = transcript.toString()
                }
                return finalWithTime
            }

            val toolStart = android.os.SystemClock.elapsedRealtime()
            val observation = executeTool(toolCall)
            val toolMs = android.os.SystemClock.elapsedRealtime() - toolStart
            if (streamToLog) {
                transcript.append("Action: ").append(toolCall.action).append("\n")
                transcript.append("Action Input: ").append(toolCall.inputJson).append("\n")
                transcript.append("\nObservation: ").append(observation).append("\n")
                transcript.append("Tool time: ").append(formatDuration(toolMs)).append("\n")
            }
            prompt = AgentPrompts.buildObservationPrompt(
                config = promptConfig,
                observation = observation,
                scenario = scenario,
                showReActLog = _showReActLog.value,
                finalLanguage = finalLanguage,
                includeRagTool = includeRagTool,
                reactRulesEnabled = runtimeConfig.reactRulesEnabled,
                reactRulesDisabled = runtimeConfig.reactRulesDisabled
            )
        }

        val totalMs = android.os.SystemClock.elapsedRealtime() - totalStart
        if (streamToLog) {
            transcript.append("Final: ").append("I could not complete the request. Please try again.").append("\n")
            transcript.append("Total time: ").append(formatDuration(totalMs)).append("\n")
            _reactLogText.value = transcript.toString()
        }
        return "I could not complete the request. Please try again.\n\n[Total time: ${formatDuration(totalMs)}]"
    }

    private suspend fun streamCompletion(
        prompt: String,
        transcript: StringBuilder,
        streamToUi: Boolean,
        streamFinalToUi: Boolean
    ): String {
        val buffer = StringBuilder()
        chatManager.streamCompletion(prompt, maxTokens = 512)
            .collect { token ->
                buffer.append(token)
                if (streamToUi) {
                    transcript.append(token)
                }
                if (streamFinalToUi) {
                    val finalText = extractFinalAnswerForStreaming(buffer.toString())
                    if (!finalText.isNullOrBlank()) {
                        updateLastAssistantMessage(finalText)
                    }
                }
            }
        return buffer.toString()
    }

    private suspend fun selectScenario(
        promptConfig: AgentPromptConfig,
        userMessage: String,
        routerMaxTokens: Int
    ): AgentScenario {
        val routerPrompt = AgentPrompts.routerPrompt(promptConfig, userMessage)
        val output = chatManager.generateCompletion(routerPrompt, maxTokens = routerMaxTokens)
        val label = output.trim().uppercase()
        val modelScenario = when {
            label.contains("COMBINED") -> AgentScenario.COMBINED_PREDICTION
            label.contains("WEIGHT") -> AgentScenario.WEIGHT_PREDICTION
            label.contains("STEPS") -> AgentScenario.STEPS_PREDICTION
            else -> AgentScenario.QA
        }
        return enforceScenarioGuard(userMessage, modelScenario)
    }

    private fun enforceScenarioGuard(
        userMessage: String,
        modelScenario: AgentScenario
    ): AgentScenario {
        val wantsWeight = hasWeightPredictionIntent(userMessage)
        val wantsSteps = hasStepsPredictionIntent(userMessage)
        val guarded = when (modelScenario) {
            AgentScenario.WEIGHT_PREDICTION -> if (wantsWeight) modelScenario else AgentScenario.QA
            AgentScenario.STEPS_PREDICTION -> if (wantsSteps) modelScenario else AgentScenario.QA
            AgentScenario.COMBINED_PREDICTION -> if (wantsWeight && wantsSteps) modelScenario else AgentScenario.QA
            AgentScenario.QA -> AgentScenario.QA
        }
        if (guarded != modelScenario) {
            Log.i(
                "MainViewModel",
                "Scenario guard override: model=$modelScenario -> guarded=$guarded, user='${userMessage.take(80)}'"
            )
        }
        return guarded
    }

    private fun hasWeightPredictionIntent(text: String): Boolean {
        val msg = text.lowercase()
        val topic = listOf("weight", "bmi", "체중", "몸무게", "체지방")
        val intent = listOf("predict", "forecast", "estimate", "예측", "전망", "추정")
        return topic.any { msg.contains(it) } && intent.any { msg.contains(it) }
    }

    private fun hasStepsPredictionIntent(text: String): Boolean {
        val msg = text.lowercase()
        val topic = listOf("steps", "걸음", "걸음수", "보행")
        val intent = listOf("predict", "forecast", "estimate", "예측", "전망", "추정")
        return topic.any { msg.contains(it) } && intent.any { msg.contains(it) }
    }

    private fun parseToolCall(text: String): ToolCall? {
        val lines = text.lines()
        val finalIndex = lines.indexOfFirst { it.startsWith("Final:") }
        val actionIndex = lines.indexOfFirst { it.startsWith("Action:") }
        val inputIndex = lines.indexOfFirst { it.startsWith("Action Input:") }
        if (actionIndex == -1 || inputIndex == -1) return null
        if (finalIndex != -1 && actionIndex > finalIndex) return null
        if (inputIndex < actionIndex) return null

        // If the model already produced normal prose before Action,
        // treat this turn as a final answer instead of a tool call.
        val hasSubstantiveTextBeforeAction = lines
            .take(actionIndex)
            .any { line ->
                val t = line.trim()
                t.isNotEmpty() &&
                    !t.startsWith("Thought:") &&
                    !t.startsWith("Observation:") &&
                    !t.startsWith("Action:") &&
                    !t.startsWith("Action Input:")
            }
        if (hasSubstantiveTextBeforeAction) return null

        val action = lines[actionIndex].removePrefix("Action:").trim()
        if (action.isEmpty()) return null
        if (action != "rag_search" && action != "predict_next_steps" && action != "predict_next_weight") {
            return null
        }

        val inputLine = lines[inputIndex].removePrefix("Action Input:").trim()
        val inputRaw = if (inputLine.isNotEmpty()) {
            inputLine
        } else {
            val buffer = StringBuilder()
            for (i in inputIndex + 1 until lines.size) {
                val line = lines[i]
                if (line.startsWith("Observation:") || line.startsWith("Final:") || line.startsWith("Action:")) {
                    break
                }
                buffer.appendLine(line)
            }
            buffer.toString().trim()
        }

        val cleaned = inputRaw
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()

        if (cleaned.isEmpty()) return null
        if (!cleaned.startsWith("{")) return null
        val jsonObj = runCatching { JSONObject(cleaned) }.getOrNull()
        if (jsonObj == null) {
            Log.w("MainViewModel", "Ignoring malformed tool JSON: $cleaned")
            return null
        }
        if (!isToolInputValid(action, jsonObj)) return null
        return ToolCall(action = action, inputJson = cleaned)
    }

    private fun isToolInputValid(action: String, json: JSONObject): Boolean {
        return when (action) {
            "rag_search" -> {
                val query = json.optString("query", "")
                if (query.isBlank()) return false
                if (!json.has("top_k")) return false
                val topKAny = json.opt("top_k") ?: return false
                topKAny is Number && topKAny.toInt() in 1..8
            }
            "predict_next_steps" -> json.has("steps_window")
            "predict_next_weight" -> json.has("dates") && json.has("weights") && json.has("bmis")
            else -> false
        }
    }

    private suspend fun executeTool(call: ToolCall): String {
        return when (call.action) {
            "rag_search" -> executeRagTool(call.inputJson)
            "predict_next_steps" -> executeStepsTool(call.inputJson)
            "predict_next_weight" -> executeWeightsTool(call.inputJson)
            else -> "Tool not found: ${call.action}"
        }
    }

    private suspend fun executeRagTool(inputJson: String): String {
        if (!ragManager.isEmbeddingModelDownloaded()) {
            return "Embedding model not downloaded."
        }
        val runtimeConfig = AgentRuntimeConfigLoader.loadConfig(getApplication())
        val json = JSONObject(inputJson)
        val query = json.optString("query")
        val topK = json.optInt("top_k", runtimeConfig.ragTopK)
        if (query.isBlank()) return "Missing query."
        val chunks = ragManager.retrieveRelevantChunks(query, topK)
        if (chunks.isEmpty()) return "No relevant documents found."
        return chunks.joinToString("\n") { chunk ->
            "[${chunk.documentName}#${chunk.chunkIndex}] ${chunk.text.take(RagConfig.PROMPT_MAX_CHARS)}"
        }
    }

    private fun executeStepsTool(inputJson: String): String {
        val json = JSONObject(inputJson)
        val stepsArray = json.optJSONArray("steps_window") ?: return "Missing steps_window."
        val startHour = json.optInt("start_hour", 0)
        val startDow = json.optInt("start_dow", 0)
        val steps = FloatArray(stepsArray.length()) { idx ->
            stepsArray.optDouble(idx, 0.0).toFloat()
        }
        return try {
            val pred = stepsModel.predictNext(steps, startHour, startDow)
            "predict_next_steps result: $pred"
        } catch (e: Exception) {
            "predict_next_steps error: ${e.message}"
        }
    }

    private fun executeWeightsTool(inputJson: String): String {
        val json = JSONObject(inputJson)
        val datesArray = json.optJSONArray("dates") ?: return "Missing dates."
        val weightsArray = json.optJSONArray("weights") ?: return "Missing weights."
        val bmisArray = json.optJSONArray("bmis") ?: return "Missing bmis."
        val dates = FloatArray(datesArray.length()) { idx ->
            datesArray.optDouble(idx, 0.0).toFloat()
        }
        val weights = FloatArray(weightsArray.length()) { idx ->
            weightsArray.optDouble(idx, 0.0).toFloat()
        }
        val bmis = FloatArray(bmisArray.length()) { idx ->
            bmisArray.optDouble(idx, 0.0).toFloat()
        }
        return try {
            val pred = weightsModel.predictFromRawData(dates, weights, bmis)
            "predict_next_weight result: $pred"
        } catch (e: Exception) {
            "predict_next_weight error: ${e.message}"
        }
    }

    private fun extractFinalAnswer(text: String): String {
        extractFinalAnswerForDisplay(text)?.let { return it }

        val inlineFinal = FINAL_INLINE_PATTERNS
            .asSequence()
            .mapNotNull { regex -> regex.findAll(text).lastOrNull()?.groupValues?.getOrNull(1) }
            .lastOrNull()
            ?.trim()
        if (!inlineFinal.isNullOrBlank()) {
            return inlineFinal
        }

        return text.lineSequence()
            .filterNot { line ->
                line.startsWith("Thought:") ||
                    line.startsWith("Action:") ||
                    line.startsWith("Action Input:") ||
                    line.startsWith("Observation:") ||
                    line.startsWith("Scenario:", ignoreCase = true) ||
                    line.startsWith("Final:", ignoreCase = true) ||
                    line.startsWith("Final answer:", ignoreCase = true)
            }
            .joinToString("\n")
            .trim()
    }

    private fun extractFinalAnswerForStreaming(text: String): String? {
        return extractFinalAnswerForDisplay(text)
            ?: FINAL_INLINE_PATTERNS
                .asSequence()
                .mapNotNull { regex -> regex.findAll(text).lastOrNull()?.groupValues?.getOrNull(1) }
                .lastOrNull()
                ?.trim()
    }

    private fun extractFinalAnswerForDisplay(text: String): String? {
        val lines = text.lines()
        for (i in lines.indices.reversed()) {
            val trimmed = lines[i].trimStart()
            val marker = FINAL_LINE_MARKERS.firstOrNull { marker ->
                trimmed.startsWith(marker, ignoreCase = true)
            } ?: continue
            val first = trimmed.substring(marker.length).trimStart()
            val tail = lines.drop(i + 1).joinToString("\n").trim()
            val merged = buildString {
                if (first.isNotBlank()) append(first)
                if (tail.isNotBlank()) {
                    if (isNotEmpty()) append('\n')
                    append(tail)
                }
            }.trim()
            if (merged.isNotBlank()) return merged
        }
        return null
    }

    companion object {
        private val FINAL_LINE_MARKERS = listOf("Final answer:", "Final:")
        private val FINAL_INLINE_PATTERNS = listOf(
            Regex("(?is)\\bfinal\\s+answer\\s*:\\s*(.+)$"),
            Regex("(?is)\\bfinal\\s*:\\s*(.+)$")
        )
    }

    private fun containsKorean(text: String): Boolean {
        return text.any { ch -> ch in '\uAC00'..'\uD7A3' }
    }

    private data class ToolCall(val action: String, val inputJson: String)

    private suspend fun shouldIncludeRagTool(
        userMessage: String,
        scenario: AgentScenario,
        ragDecisionMaxTokens: Int
    ): Boolean {
        if (scenario != AgentScenario.QA && scenario != AgentScenario.COMBINED_PREDICTION) return false
        return shouldUseRagByModel(userMessage, ragDecisionMaxTokens)
    }

    private suspend fun shouldUseRagByModel(
        userMessage: String,
        ragDecisionMaxTokens: Int
    ): Boolean {
        val ruleDecision = ruleBasedRagDecision(userMessage)
        if (ruleDecision != null) return ruleDecision

        val looksKnowledgeQuery = looksLikeKnowledgeQuestion(userMessage)
        val prompt = """
Need document retrieval to answer accurately?
Reply ONLY YES or NO.

User: $userMessage
""".trimIndent()
        val output = chatManager.generateCompletion(prompt, maxTokens = ragDecisionMaxTokens)
            .trim()
            .uppercase()
        if (output.startsWith("Y")) return true
        if (looksKnowledgeQuery) {
            Log.i("MainViewModel", "RAG gate override: knowledge-like QA query, output=$output")
            return true
        }
        // fallback: short heuristic to avoid false negatives
        val msg = userMessage.lowercase()
        val keywords = listOf(
            "document", "pdf", "paper", "source", "citation", "cite", "reference",
            "guide", "manual", "spec", "standard", "definition",
            "문서", "논문", "출처", "근거", "pdf", "정의", "설명"
        )
        return msg.length >= 20 || keywords.any { msg.contains(it) }
    }

    private fun ruleBasedRagDecision(userMessage: String): Boolean? {
        val msg = userMessage.lowercase()
        val yesKeywords = listOf(
            "disease", "symptom", "diagnosis", "medication", "drug", "side effect",
            "guideline", "evidence", "clinical", "reference", "citation", "paper", "study",
            "normal range", "lab", "test", "standard", "definition",
            "질병", "증상", "진단", "약물", "부작용", "가이드라인", "근거", "논문", "출처",
            "검사", "정상범위", "기준", "표준", "정의",
            "결핵", "폐결핵", "암", "질환", "치료", "병리", "감염", "의학"
        )
        if (yesKeywords.any { msg.contains(it) }) return true

        val noTopics = listOf("weight", "bmi", "steps", "체중", "비만", "걸음", "걸음수")
        val noIntents = listOf("predict", "forecast", "estimate", "예측", "전망")
        if (noTopics.any { msg.contains(it) } && noIntents.any { msg.contains(it) }) {
            return false
        }
        return null
    }

    private fun looksLikeKnowledgeQuestion(userMessage: String): Boolean {
        val msg = userMessage.lowercase()
        val questionSignals = listOf(
            "차이", "비교", "설명", "정의", "의미", "왜", "어떻게", "무엇",
            "what", "why", "how", "difference", "compare", "explain", "definition"
        )
        val domainSignals = listOf(
            "폐결핵", "결핵", "질병", "증상", "진단", "치료", "약물", "부작용",
            "검사", "정상", "기준", "문헌", "가이드라인", "clinical", "disease", "diagnosis"
        )
        val hasQuestionSignal = questionSignals.any { msg.contains(it) }
        val hasDomainSignal = domainSignals.any { msg.contains(it) }
        return hasQuestionSignal || hasDomainSignal
    }

    private fun isScenarioLabel(text: String): Boolean {
        val normalized = text
            .trim()
            .lineSequence()
            .lastOrNull()
            ?.trim()
            .orEmpty()
            .replace(Regex("""^\s*Scenario\s*:\s*""", RegexOption.IGNORE_CASE), "")
            .trim()
            .uppercase()
            .removeSuffix(".")

        return normalized == "QA" ||
            normalized == "WEIGHT_PREDICTION" ||
            normalized == "STEPS_PREDICTION" ||
            normalized == "COMBINED_PREDICTION"
    }

    private fun formatDuration(ms: Long): String {
        return if (ms >= 1000) {
            val seconds = ms / 1000.0
            String.format("%.2fs", seconds)
        } else {
            "${ms}ms"
        }
    }

    private fun stripLatencySuffix(text: String): String {
        return text.replace(Regex("""\n\n\[Total time: .+?]$"""), "").trim()
    }

    fun toggleMemory() {
        memoryManager.setMemoryEnabled(!isMemoryEnabled.value)
    }

    fun toggleServerMemory() {
        chatManager.setServerMemoryEnabled(!isServerMemoryEnabled.value)
    }

    fun refreshMemoryManagement(query: String = "name", topK: Int = 20) {
        viewModelScope.launch(Dispatchers.IO) {
            _memoryManageLoading.value = true
            try {
                _localMemoryCount.value = memoryManager.getMessageCount()
                _localMemoryItems.value = memoryManager.getRecentMessages(100)

                val snapshot = runCatching {
                    chatManager.fetchServerMemorySnapshot(query = query, topK = topK)
                }.getOrNull()
                _serverSummary.value = snapshot?.summary
                _serverProfile.value = snapshot?.profile
                _serverHits.value = snapshot?.hits ?: emptyList()
                _memoryManageMessage.value = null
            } catch (e: Exception) {
                _memoryManageMessage.value = e.message ?: "메모리 조회 실패"
            } finally {
                _memoryManageLoading.value = false
            }
        }
    }

    fun clearLocalMemory() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                memoryManager.clearAllMessages()
                _localMemoryCount.value = 0
                _localMemoryItems.value = emptyList()
                _memoryManageMessage.value = "로컬 메모리 삭제 완료"
            }.onFailure {
                _memoryManageMessage.value = "로컬 메모리 삭제 실패: ${it.message}"
            }
        }
    }

    fun clearServerMemory() {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = runCatching { chatManager.clearServerMemory() }.getOrDefault(false)
            _memoryManageMessage.value = if (ok) {
                _serverSummary.value = null
                _serverProfile.value = null
                _serverHits.value = emptyList()
                "서버 메모리 삭제 요청 성공"
            } else {
                "서버 메모리 삭제 실패(서버 미지원 가능)"
            }
        }
    }

    fun clearMessages() {
        _messages.value = emptyList()
    }

    fun unloadModel() {
        viewModelScope.launch {
            try {
                chatManager.unloadModel()
                // 메시지 초기화
                clearMessages()
            } catch (e: Exception) {
                e.printStackTrace()
                // TODO: Show error message
            }
        }
    }

    fun stopGeneration() {
        viewModelScope.launch {
            try {
                chatManager.stopGeneration()
                _isResponding.value = false
            } catch (e: Exception) {
                e.printStackTrace()
                // TODO: Show error message
            }
        }
    }

    // Inference Config Functions
    fun updateInferenceConfig(config: InferenceConfig) {
        chatManager.updateInferenceConfig(config)
    }

    fun applyPreset(preset: InferenceConfig) {
        chatManager.applyPreset(preset)
    }

    fun resetConfig() {
        chatManager.resetConfig()
    }

    // RAG Functions
    fun toggleRag() {
        ragManager.setRagEnabled(!isRagEnabled.value)
    }

    fun indexDocument(pdfUri: Uri) {
        viewModelScope.launch {
            try {
                _ragError.value = null
                ragManager.indexDocument(pdfUri)
            } catch (e: Exception) {
                e.printStackTrace()
                _ragError.value = e.message ?: "문서 인덱싱 실패"
            }
        }
    }

    fun deleteDocument(documentName: String) {
        viewModelScope.launch {
            try {
                _ragError.value = null
                ragManager.deleteDocument(documentName)
            } catch (e: Exception) {
                e.printStackTrace()
                _ragError.value = e.message ?: "문서 삭제 실패"
            }
        }
    }

    fun clearRagError() {
        _ragError.value = null
    }

    fun deleteAllDocuments() {
        viewModelScope.launch {
            try {
                ragManager.deleteAllDocuments()
            } catch (e: Exception) {
                e.printStackTrace()
                // TODO: Show error message
            }
        }
    }

    fun resetRagDataForDev() {
        viewModelScope.launch {
            try {
                _ragError.value = null
                ragManager.resetRagDataForDev()
            } catch (e: Exception) {
                e.printStackTrace()
                _ragError.value = e.message ?: "RAG 초기화 실패"
            }
        }
    }

    // AI Model Predictions
    fun predictSteps(stepsWindow: FloatArray, startHour: Int, startDow: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                Log.d("MainViewModel", "Predicting steps with window size: ${stepsWindow.size}")
                val prediction = stepsModel.predictNext(stepsWindow, startHour, startDow)
                _stepsPrediction.value = prediction
                Log.d("MainViewModel", "Steps prediction result: $prediction")
            } catch (e: Exception) {
                Log.e("MainViewModel", "Error predicting steps", e)
                _stepsPrediction.value = null
            }
        }
    }

    fun predictWeight(dates: FloatArray, weights: FloatArray, bmis: FloatArray) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                Log.d("MainViewModel", "Predicting weight with ${dates.size} days of data")
                val prediction = weightsModel.predictFromRawData(dates, weights, bmis)
                _weightPrediction.value = prediction
                Log.d("MainViewModel", "Weight prediction result: $prediction")
            } catch (e: Exception) {
                Log.e("MainViewModel", "Error predicting weight", e)
                _weightPrediction.value = null
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        // 리소스 정리
        chatManager.destroy()
        deviceAgents.close()

        // ONNX 모델 정리 (lazy 프로퍼티는 항상 안전하게 접근 가능)
        try {
            // Lazy delegates는 isInitialized를 지원하지 않으므로 try-catch로 처리
            runCatching { stepsModel.close() }
            runCatching { weightsModel.close() }
        } catch (e: Exception) {
            Log.e("MainViewModel", "Error closing ONNX models", e)
        }
    }
}
