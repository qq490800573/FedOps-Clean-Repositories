package com.example.llamacppondevice.data

/**
 * LLM 추론 설정
 */
data class InferenceConfig(
    /**
     * 시스템 프롬프트
     * 모델의 역할과 행동 방식을 정의
     */
    val systemPrompt: String = DEFAULT_SYSTEM_PROMPT,

    /**
     * 최대 생성 토큰 수
     * 응답의 최대 길이를 제한
     */
    val maxTokens: Int = DEFAULT_MAX_TOKENS,

    /**
     * Qwen 계열 reasoning/thinking 출력 사용 여부
     * 템플릿이 지원하는 모델에서만 적용됨
     */
    val thinkingEnabled: Boolean = DEFAULT_THINKING_ENABLED,

    /**
     * Temperature (0.0 ~ 2.0)
     * 낮을수록 결정적, 높을수록 창의적
     * 현재 llama.cpp JNI에서 미지원 (향후 확장용)
     */
    val temperature: Float = DEFAULT_TEMPERATURE,

    /**
     * Top-P (0.0 ~ 1.0)
     * Nucleus sampling - 상위 확률의 토큰만 고려
     * 현재 llama.cpp JNI에서 미지원 (향후 확장용)
     */
    val topP: Float = DEFAULT_TOP_P,

    /**
     * Top-K
     * 상위 K개의 토큰만 고려
     * 현재 llama.cpp JNI에서 미지원 (향후 확장용)
     */
    val topK: Int = DEFAULT_TOP_K,

    /**
     * Repeat Penalty (1.0 ~ 2.0)
     * 반복을 억제하는 패널티
     * 현재 llama.cpp JNI에서 미지원 (향후 확장용)
     */
    val repeatPenalty: Float = DEFAULT_REPEAT_PENALTY
) {
    companion object {
        // 기본값들
        const val DEFAULT_SYSTEM_PROMPT = "You are a helpful AI assistant."
        const val DEFAULT_MAX_TOKENS = 1024
        const val DEFAULT_THINKING_ENABLED = false
        const val DEFAULT_TEMPERATURE = 0.7f
        const val DEFAULT_TOP_P = 0.9f
        const val DEFAULT_TOP_K = 40
        const val DEFAULT_REPEAT_PENALTY = 1.1f

        // 사전 정의된 프리셋
        val PRESET_ASSISTANT = InferenceConfig(
            systemPrompt = "You are a helpful AI assistant. Provide clear, accurate, and concise answers.",
            thinkingEnabled = false,
            temperature = 0.7f,
            maxTokens = 1024
        )

        val PRESET_CREATIVE = InferenceConfig(
            systemPrompt = "You are a creative AI assistant. Feel free to be imaginative and expressive.",
            thinkingEnabled = false,
            temperature = 1.2f,
            topP = 0.95f,
            maxTokens = 2048
        )

        val PRESET_PRECISE = InferenceConfig(
            systemPrompt = "You are a precise AI assistant. Provide factual, deterministic answers.",
            thinkingEnabled = false,
            temperature = 0.3f,
            topP = 0.8f,
            maxTokens = 512
        )

        val PRESET_CODING = InferenceConfig(
            systemPrompt = "You are an expert programming assistant. Provide clear code examples and explanations.",
            thinkingEnabled = false,
            temperature = 0.5f,
            maxTokens = 2048
        )

        val PRESET_CHAT = InferenceConfig(
            systemPrompt = "You are a friendly conversational AI. Be engaging and natural in your responses.",
            thinkingEnabled = false,
            temperature = 0.8f,
            maxTokens = 1024
        )

        /**
         * 사용 가능한 모든 프리셋
         */
        fun getAllPresets(): List<Pair<String, InferenceConfig>> = listOf(
            "기본 어시스턴트" to PRESET_ASSISTANT,
            "창의적" to PRESET_CREATIVE,
            "정확한" to PRESET_PRECISE,
            "코딩 도우미" to PRESET_CODING,
            "일상 대화" to PRESET_CHAT
        )
    }

    /**
     * 설정 유효성 검증
     */
    fun validate(): Result<Unit> {
        if (maxTokens < 1 || maxTokens > 8192) {
            return Result.failure(IllegalArgumentException("maxTokens must be between 1 and 8192"))
        }
        if (temperature < 0f || temperature > 2f) {
            return Result.failure(IllegalArgumentException("temperature must be between 0.0 and 2.0"))
        }
        if (topP < 0f || topP > 1f) {
            return Result.failure(IllegalArgumentException("topP must be between 0.0 and 1.0"))
        }
        if (topK < 1) {
            return Result.failure(IllegalArgumentException("topK must be at least 1"))
        }
        if (repeatPenalty < 1f || repeatPenalty > 2f) {
            return Result.failure(IllegalArgumentException("repeatPenalty must be between 1.0 and 2.0"))
        }
        return Result.success(Unit)
    }
}
