package com.example.llamacppondevice.manager

import android.content.Context
import android.util.Log
import com.example.llamacppondevice.data.InferenceConfig
import com.example.llamacppondevice.data.ModelInfo
import com.example.llamacppondevice.llama.AiChat
import com.example.llamacppondevice.llama.InferenceEngine
import com.example.llamacppondevice.llama.isModelLoaded
import com.example.llamacppondevice.llama.gguf.GgufMetadataReader
import com.example.llamacppondevice.memory.MemoryManager
import com.example.llamacppondevice.memory.server.HttpServerMemoryClient
import com.example.llamacppondevice.memory.server.ServerMemoryClient
import com.example.llamacppondevice.memory.server.ServerMemoryConfig
import com.example.llamacppondevice.memory.server.ServerMemorySnapshot
import com.example.llamacppondevice.memory.server.UserIdProvider
import com.example.llamacppondevice.rag.manager.RagManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * 채팅 매니저
 * InferenceEngine을 래핑하여 AIDL 연동 대비 및 쉬운 사용성 제공
 */
class ChatManager(context: Context) {

    private val appContext = context.applicationContext

    private val inferenceEngine: InferenceEngine = AiChat.getInferenceEngine(appContext)
    private val configManager: InferenceConfigManager = InferenceConfigManager(appContext)
    private val ragManager: RagManager = RagManager(appContext)
    private val memoryManager: MemoryManager = MemoryManager(appContext)
    private val _isServerMemoryEnabled = MutableStateFlow(false)
    val isServerMemoryEnabled: StateFlow<Boolean> = _isServerMemoryEnabled.asStateFlow()
    private val _isThinkingControlSupported = MutableStateFlow(false)
    val isThinkingControlSupported: StateFlow<Boolean> = _isThinkingControlSupported.asStateFlow()
    private val ggufMetadataReader = GgufMetadataReader.create(
        skipKeys = setOf(
            "tokenizer.ggml.scores",
            "tokenizer.ggml.tokens",
            "tokenizer.ggml.token_type"
        )
    )

    private val userIdProvider = UserIdProvider(appContext)
    private val serverMemoryUserId: String = userIdProvider.getOrCreateUserId()
    private val serverMemoryClient: ServerMemoryClient = HttpServerMemoryClient(
        context = appContext,
        baseUrl = ServerMemoryConfig.BASE_URL,
        userId = serverMemoryUserId
    )

    /**
     * 현재 엔진 상태
     */
    val engineState: StateFlow<InferenceEngine.State>
        get() = inferenceEngine.state

    /**
     * 모델이 로드되어 있는지 확인
     */
    val isModelLoaded: Boolean
        get() = inferenceEngine.state.value.isModelLoaded

    fun isModelLoading(): Boolean = inferenceEngine.isModelLoading()

    fun getModelLoadProgress(): Int = inferenceEngine.getModelLoadProgress()

    /**
     * 현재 추론 설정
     */
    val inferenceConfig: StateFlow<InferenceConfig>
        get() = configManager.config

    /**
     * RAG 관리자 접근
     */
    fun getRagManager(): RagManager = ragManager
    fun getMemoryManager(): MemoryManager = memoryManager

    fun getServerMemoryUserId(): String = serverMemoryUserId

    fun setServerMemoryEnabled(enabled: Boolean) {
        _isServerMemoryEnabled.value = enabled
        Log.i("ChatManager", "ServerMemory ${if (enabled) "enabled" else "disabled"}")
    }

    suspend fun fetchServerMemorySnapshot(query: String, topK: Int = 10): ServerMemorySnapshot {
        return serverMemoryClient.fetchSnapshot(query = query, topK = topK)
    }

    suspend fun clearServerMemory(): Boolean {
        return serverMemoryClient.clearAll()
    }

    suspend fun uploadServerMemoryTurn(text: String): Boolean {
        if (text.isBlank()) return false
        if (!_isServerMemoryEnabled.value) {
            Log.d("ChatManager", "Skip server memory upload: disabled")
            return false
        }
        val ok = withTimeoutOrNull(8_000L) {
            serverMemoryClient.uploadTurn(text)
        } ?: false
        if (!ok) {
            Log.w("ChatManager", "Server memory upload failed (len=${text.length})")
        }
        return ok
    }

    /**
     * 엔진 초기화 대기
     */
    private suspend fun waitForInitialization() {
        // Initialized 또는 그 이후 상태가 될 때까지 대기
        inferenceEngine.state.first { state ->
            state !is InferenceEngine.State.Uninitialized &&
            state !is InferenceEngine.State.Initializing
        }
    }

    /**
     * 모델 로드
     * @param modelInfo 로드할 모델 정보
     * @param applySystemPrompt 로드 후 자동으로 시스템 프롬프트 적용 여부 (기본: true)
     */
    suspend fun loadModel(modelInfo: ModelInfo, applySystemPrompt: Boolean = true) {
        waitForInitialization()
        val templateOverride = resolveChatTemplateOverride(modelInfo.filePath)
        val config = configManager.getCurrentConfig()
        applySamplingConfig(config)
        inferenceEngine.loadModel(modelInfo.filePath, templateOverride, config.thinkingEnabled)
        _isThinkingControlSupported.value = inferenceEngine.isThinkingControlSupported()

        if (applySystemPrompt) {
            inferenceEngine.setSystemPrompt(config.systemPrompt)
        }
    }

    /**
     * 모델 로드 (파일 경로로)
     * @param modelPath 모델 파일 경로
     * @param applySystemPrompt 로드 후 자동으로 시스템 프롬프트 적용 여부 (기본: true)
     */
    suspend fun loadModel(modelPath: String, applySystemPrompt: Boolean = true) {
        waitForInitialization()
        val templateOverride = resolveChatTemplateOverride(modelPath)
        val config = configManager.getCurrentConfig()
        applySamplingConfig(config)
        inferenceEngine.loadModel(modelPath, templateOverride, config.thinkingEnabled)
        _isThinkingControlSupported.value = inferenceEngine.isThinkingControlSupported()

        if (applySystemPrompt) {
            inferenceEngine.setSystemPrompt(config.systemPrompt)
        }
    }

    /**
     * 시스템 프롬프트 설정
     * @param systemPrompt 시스템 프롬프트 메시지
     */
    suspend fun setSystemPrompt(systemPrompt: String) {
        inferenceEngine.setSystemPrompt(systemPrompt)
    }

    /**
     * 설정된 시스템 프롬프트 적용
     */
    suspend fun applyConfiguredSystemPrompt() {
        val config = configManager.getCurrentConfig()
        inferenceEngine.setSystemPrompt(config.systemPrompt)
    }

    suspend fun setThinkingEnabled(enabled: Boolean) {
        configManager.updateThinkingEnabled(enabled)
        if (!inferenceEngine.state.value.isModelLoaded) {
            return
        }
        if (!_isThinkingControlSupported.value) {
            return
        }
        inferenceEngine.setThinkingEnabled(enabled)
        applyConfiguredSystemPrompt()
    }

    /**
     * 사용자 메시지 전송 및 응답 스트림 받기
     * RAG가 활성화되어 있으면 관련 문서를 검색하여 프롬프트에 추가
     * @param message 사용자 메시지
     * @param maxTokens 최대 생성 토큰 수 (null이면 설정값 사용)
     * @return Flow<String> 생성되는 토큰 스트림
     */
    fun sendMessage(message: String, maxTokens: Int? = null): Flow<String> = flow {
        val tokens = maxTokens ?: configManager.getCurrentConfig().maxTokens
        val memoryAugmentedPrompt = buildMemoryAugmentedPrompt(message)
        var prompt = memoryAugmentedPrompt

        if (ragManager.isRagEnabled.value) {
            val relevantChunks = ragManager.retrieveRelevantChunks(message)
            val additionalContext = extractAdditionalContext(
                originalMessage = message,
                augmentedPrompt = memoryAugmentedPrompt
            )
            prompt = ragManager.buildRagSynthesisPrompt(
                userMessage = message,
                relevantChunks = relevantChunks,
                additionalContext = additionalContext
            )
        }

        inferenceEngine.sendUserPrompt(prompt, tokens)
            .collect { token ->
                emit(token)
            }
    }

    suspend fun buildMemoryAugmentedPrompt(message: String): String {
        val localEnabled = memoryManager.isMemoryEnabled.value
        val serverEnabled = isServerMemoryEnabled.value
        if (!localEnabled && !serverEnabled) return message

        val localPrompt = if (localEnabled) memoryManager.buildAugmentedQuery(message) else message
        val serverBlock = if (serverEnabled) {
            val facts = extractProfileFacts(message)
            for (fact in facts.take(3)) {
                withTimeoutOrNull(5_000L) {
                    val ok = serverMemoryClient.uploadTurn(fact)
                    if (!ok) {
                        Log.w("ChatManager", "Profile fact upload failed: $fact")
                    }
                }
            }
            withTimeoutOrNull(8_000L) {
                serverMemoryClient.buildServerAugmentBlock(query = message, topK = 8)
            } ?: ""
        } else {
            ""
        }

        if (serverBlock.isBlank()) return localPrompt
        return buildString {
            append(localPrompt)
            append("\n\n")
            append(serverBlock)
        }
    }

    private fun extractAdditionalContext(originalMessage: String, augmentedPrompt: String): String {
        val original = originalMessage.trim()
        val augmented = augmentedPrompt.trim()
        if (original.isEmpty() || augmented.isEmpty() || augmented == original) {
            return ""
        }

        val qMarker = "\nQ: "
        val qIndex = augmented.lastIndexOf(qMarker)
        if (qIndex >= 0) {
            val beforeQuestion = augmented.substring(0, qIndex).trim()
            val afterQuestion = augmented.substring(qIndex + qMarker.length).trim()
            if (afterQuestion == original) {
                return beforeQuestion
            }
            if (afterQuestion.startsWith(original)) {
                val trailing = afterQuestion.removePrefix(original).trim()
                return listOfNotNull(
                    beforeQuestion.takeIf { it.isNotBlank() },
                    trailing.takeIf { it.isNotBlank() }
                ).joinToString("\n\n")
            }
        }

        if (augmented.startsWith(original)) {
            return augmented.removePrefix(original).trim()
        }

        return ""
    }

    private fun extractProfileFacts(message: String): List<String> {
        val facts = mutableListOf<String>()
        val msg = message.trim()
        if (msg.isEmpty()) return emptyList()

        Regex("""(?i)\bmy\s+name\s+is\s+([a-z][a-z\s'-]{1,40})\b""").find(msg)?.let { m ->
            val name = m.groupValues[1].trim().replace(Regex("\\s+"), " ")
            if (name.isNotEmpty()) facts.add("name $name")
        }

        Regex("""(?:내\s*)?이름(?:은|이|:)?\s*([가-힣A-Za-z0-9 _-]{2,30}?)(?:이야|야|입니다|라고|임|$|[.?!,])""").find(msg)?.let { m ->
            val name = normalizeProfileValue(m.groupValues[1])
            if (name.isNotEmpty() && !isQuestionLikeProfileValue(name)) facts.add("name $name")
        }

        extractKoreanSelfIntroName(msg)?.let { name ->
            facts.add("name $name")
        }

        Regex("""키(?:는|가|:)?\s*(\d{2,3})(?:\s*cm)?""", RegexOption.IGNORE_CASE).find(msg)?.let { m ->
            facts.add("키 ${m.groupValues[1]}cm")
        }

        Regex("""(몸무게|체중)(?:는|이|:)?\s*(\d{2,3})(?:\s*kg)?""", RegexOption.IGNORE_CASE).find(msg)?.let { m ->
            facts.add("체중 ${m.groupValues[2]}kg")
        }

        extractExerciseConstraintFact(msg)?.let { fact ->
            facts.add(fact)
        }

        return facts.distinct()
    }

    private fun extractExerciseConstraintFact(message: String): String? {
        val msg = message.lowercase()
        val kneeConstraint = msg.contains("무릎") &&
            listOf("부담", "아프", "통증", "불편").any { msg.contains(it) }
        val longExerciseHard = listOf(
            "오래 하기 힘들", "오래하기 힘들", "오래 못", "장시간 운동", "격한 운동"
        ).any { msg.contains(it) }
        return when {
            kneeConstraint && longExerciseHard -> "운동 제약: 무릎 부담으로 장시간 운동 어려움"
            kneeConstraint -> "운동 제약: 무릎 부담"
            longExerciseHard -> "운동 제약: 장시간 운동 어려움"
            else -> null
        }
    }

    private fun extractKoreanSelfIntroName(message: String): String? {
        val text = message
            .trim()
            .replace(Regex("""\s+"""), " ")
        if (text.isBlank()) return null
        val patterns = listOf(
            Regex("""^(?:나는|저는|난|전)\s+([가-힣A-Za-z][가-힣A-Za-z0-9_-]{1,19}?)\s*(?:이야|야|입니다|임|라고\s*해|라고\s*합니다)[.!?~\s]*$"""),
            Regex("""^(?:나|저)\s*=\s*([가-힣A-Za-z][가-힣A-Za-z0-9_-]{1,19})[.!?~\s]*$""")
        )
        val name = patterns
            .asSequence()
            .mapNotNull { pattern -> pattern.find(text)?.groupValues?.getOrNull(1) }
            .map { normalizeProfileValue(it) }
            .firstOrNull { it.isNotEmpty() } ?: return null
        if (isLikelyNonNameSelfIntroValue(name)) return null
        return name
    }

    private fun isLikelyNonNameSelfIntroValue(value: String): Boolean {
        val normalized = value.trim().lowercase()
        if (normalized.length !in 2..20) return true
        if (normalized.any { it.isWhitespace() }) return true
        val nonNameValues = setOf(
            "의사", "학생", "남자", "여자", "사람", "환자", "직장인", "개발자", "간호사",
            "선생님", "엄마", "아빠", "부모", "보호자", "성인", "미성년자", "한국인"
        )
        return normalized in nonNameValues
    }

    private fun normalizeProfileValue(raw: String): String {
        return raw
            .trim()
            .replace(Regex("\\s+"), " ")
            .removeSuffix("이야")
            .removeSuffix("야")
            .removeSuffix("입니다")
            .removeSuffix("라고")
            .removeSuffix("임")
            .trim()
    }

    private fun isQuestionLikeProfileValue(value: String): Boolean {
        val lowered = value.lowercase()
        return value in setOf("뭐", "뭐야", "무엇", "누구") ||
            lowered in setOf("what", "who", "which") ||
            lowered.contains("what ") ||
            lowered.contains("who ")
    }

    /**
     * 프롬프트를 그대로 전송하고 전체 응답 텍스트를 반환
     */
    suspend fun generateCompletion(message: String, maxTokens: Int? = null): String {
        val tokens = maxTokens ?: configManager.getCurrentConfig().maxTokens
        val responseBuilder = StringBuilder()
        inferenceEngine.sendUserPrompt(message, tokens)
            .collect { token ->
                responseBuilder.append(token)
            }
        return responseBuilder.toString()
    }

    /**
     * 프롬프트를 그대로 전송하고 토큰 스트림을 반환
     */
    fun streamCompletion(message: String, maxTokens: Int? = null): Flow<String> {
        val tokens = maxTokens ?: configManager.getCurrentConfig().maxTokens
        return inferenceEngine.sendUserPrompt(message, tokens)
    }

    /**
     * 벤치마크 실행
     * @param pp Prompt processing tokens
     * @param tg Text generation tokens
     * @param pl Parallel processing level
     * @param nr Number of runs
     * @return 벤치마크 결과 문자열
     */
    suspend fun runBenchmark(pp: Int = 512, tg: Int = 128, pl: Int = 1, nr: Int = 1): String {
        return inferenceEngine.bench(pp, tg, pl, nr)
    }

    /**
     * 현재 로드된 모델 언로드
     */
    fun unloadModel() {
        inferenceEngine.cleanUp()
        _isThinkingControlSupported.value = false
    }

    /**
     * 현재 로드된 모델은 유지하고 대화 세션만 초기화
     */
    fun clearConversation() {
        inferenceEngine.resetConversation()
    }

    /**
     * 현재 진행 중인 추론 중지
     */
    fun stopGeneration() {
        inferenceEngine.stopGeneration()
    }

    /**
     * 엔진 리소스 완전 해제
     * (앱 종료 시 호출)
     */
    fun destroy() {
        inferenceEngine.destroy()
        ragManager.destroy()
    }

    /**
     * 추론 설정 업데이트
     */
    fun updateInferenceConfig(config: InferenceConfig) {
        configManager.updateConfig(config)
        applySamplingConfig(config)
    }

    /**
     * 프리셋 적용
     */
    fun applyPreset(preset: InferenceConfig) {
        configManager.applyPreset(preset)
        applySamplingConfig(preset)
    }

    /**
     * 설정 초기화
     */
    fun resetConfig() {
        configManager.resetToDefault()
        applySamplingConfig(configManager.getCurrentConfig())
    }

    fun applyGroundedAgentSampling() {
        inferenceEngine.updateSamplingConfig(
            temperature = 0.15f,
            topP = 0.75f,
            topK = 20,
            repeatPenalty = 1.05f
        )
    }

    fun restoreConfiguredSampling() {
        applySamplingConfig(configManager.getCurrentConfig())
    }

    private fun applySamplingConfig(config: InferenceConfig) {
        inferenceEngine.updateSamplingConfig(
            temperature = config.temperature,
            topP = config.topP,
            topK = config.topK,
            repeatPenalty = config.repeatPenalty
        )
    }

    private suspend fun resolveChatTemplateOverride(modelPath: String): String? {
        val modelFile = File(modelPath)
        if (!modelFile.exists()) {
            Log.w("ChatManager", "Model file missing while resolving chat template, using bundled Qwen template")
            return loadBundledQwenTemplate()
        }

        val embeddedTemplate = runCatching {
            modelFile.inputStream().buffered().use { input ->
                val metadata = ggufMetadataReader.readStructuredMetadata(input)
                metadata.tokenizer?.chatTemplate
            }
        }.onFailure { t ->
            Log.w("ChatManager", "Failed to inspect GGUF metadata for chat template: ${t.message}")
        }.getOrNull()?.takeUnless { it.isBlank() }

        if (embeddedTemplate != null) {
            Log.i("ChatManager", "Using embedded GGUF chat template for ${modelFile.name}")
            return null
        }

        Log.i("ChatManager", "GGUF chat template missing for ${modelFile.name}; using bundled Qwen template")
        return loadBundledQwenTemplate()
    }

    private fun loadBundledQwenTemplate(): String {
        return appContext.assets
            .open("chat_templates/qwen3_instruct_chat_template.jinja")
            .bufferedReader()
            .use { it.readText() }
    }

    /**
     * AIDL 연동을 위한 인터페이스 정의
     */
    interface IChatService {
        /**
         * 모델 로드
         */
        suspend fun loadModel(modelPath: String): Boolean

        /**
         * 시스템 프롬프트 설정
         */
        suspend fun setSystemPrompt(prompt: String): Boolean

        /**
         * 메시지 전송 (동기)
         * @return 생성된 전체 응답 텍스트
         */
        suspend fun sendMessageSync(message: String, maxTokens: Int): String

        /**
         * 메시지 전송 (스트리밍)
         * @return Flow<String> 토큰 스트림
         */
        fun sendMessageStream(message: String, maxTokens: Int): Flow<String>

        /**
         * 모델 언로드
         */
        fun unloadModel(): Boolean

        /**
         * 모델 로드 상태 확인
         */
        fun isModelLoaded(): Boolean
    }
}
