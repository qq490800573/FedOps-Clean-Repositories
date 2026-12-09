package com.example.llamacppondevice.manager

import android.content.Context
import com.example.llamacppondevice.data.InferenceConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 추론 설정 관리자
 * SharedPreferences를 사용하여 설정을 영구 저장
 */
class InferenceConfigManager(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _config = MutableStateFlow(loadConfig())
    val config: StateFlow<InferenceConfig> = _config.asStateFlow()

    /**
     * 현재 설정 가져오기
     */
    fun getCurrentConfig(): InferenceConfig = _config.value

    /**
     * 설정 업데이트
     */
    fun updateConfig(newConfig: InferenceConfig) {
        // 유효성 검증
        newConfig.validate().getOrElse {
            throw it
        }

        _config.value = newConfig
        saveConfig(newConfig)
    }

    /**
     * 시스템 프롬프트만 업데이트
     */
    fun updateSystemPrompt(systemPrompt: String) {
        updateConfig(_config.value.copy(systemPrompt = systemPrompt))
    }

    /**
     * 최대 토큰 수만 업데이트
     */
    fun updateMaxTokens(maxTokens: Int) {
        updateConfig(_config.value.copy(maxTokens = maxTokens))
    }

    fun updateThinkingEnabled(thinkingEnabled: Boolean) {
        updateConfig(_config.value.copy(thinkingEnabled = thinkingEnabled))
    }

    /**
     * Temperature만 업데이트
     */
    fun updateTemperature(temperature: Float) {
        updateConfig(_config.value.copy(temperature = temperature))
    }

    /**
     * Top-P만 업데이트
     */
    fun updateTopP(topP: Float) {
        updateConfig(_config.value.copy(topP = topP))
    }

    /**
     * Top-K만 업데이트
     */
    fun updateTopK(topK: Int) {
        updateConfig(_config.value.copy(topK = topK))
    }

    /**
     * Repeat Penalty만 업데이트
     */
    fun updateRepeatPenalty(repeatPenalty: Float) {
        updateConfig(_config.value.copy(repeatPenalty = repeatPenalty))
    }

    /**
     * 프리셋 적용
     */
    fun applyPreset(preset: InferenceConfig) {
        updateConfig(preset)
    }

    /**
     * 기본값으로 리셋
     */
    fun resetToDefault() {
        updateConfig(InferenceConfig())
    }

    /**
     * SharedPreferences에서 설정 로드
     */
    private fun loadConfig(): InferenceConfig {
        return InferenceConfig(
            systemPrompt = prefs.getString(
                KEY_SYSTEM_PROMPT,
                InferenceConfig.DEFAULT_SYSTEM_PROMPT
            ) ?: InferenceConfig.DEFAULT_SYSTEM_PROMPT,
            maxTokens = prefs.getInt(
                KEY_MAX_TOKENS,
                InferenceConfig.DEFAULT_MAX_TOKENS
            ),
            thinkingEnabled = prefs.getBoolean(
                KEY_THINKING_ENABLED,
                InferenceConfig.DEFAULT_THINKING_ENABLED
            ),
            temperature = prefs.getFloat(
                KEY_TEMPERATURE,
                InferenceConfig.DEFAULT_TEMPERATURE
            ),
            topP = prefs.getFloat(
                KEY_TOP_P,
                InferenceConfig.DEFAULT_TOP_P
            ),
            topK = prefs.getInt(
                KEY_TOP_K,
                InferenceConfig.DEFAULT_TOP_K
            ),
            repeatPenalty = prefs.getFloat(
                KEY_REPEAT_PENALTY,
                InferenceConfig.DEFAULT_REPEAT_PENALTY
            )
        )
    }

    /**
     * SharedPreferences에 설정 저장
     */
    private fun saveConfig(config: InferenceConfig) {
        prefs.edit().apply {
            putString(KEY_SYSTEM_PROMPT, config.systemPrompt)
            putInt(KEY_MAX_TOKENS, config.maxTokens)
            putBoolean(KEY_THINKING_ENABLED, config.thinkingEnabled)
            putFloat(KEY_TEMPERATURE, config.temperature)
            putFloat(KEY_TOP_P, config.topP)
            putInt(KEY_TOP_K, config.topK)
            putFloat(KEY_REPEAT_PENALTY, config.repeatPenalty)
            apply()
        }
    }

    companion object {
        private const val PREFS_NAME = "inference_config"
        private const val KEY_SYSTEM_PROMPT = "system_prompt"
        private const val KEY_MAX_TOKENS = "max_tokens"
        private const val KEY_THINKING_ENABLED = "thinking_enabled"
        private const val KEY_TEMPERATURE = "temperature"
        private const val KEY_TOP_P = "top_p"
        private const val KEY_TOP_K = "top_k"
        private const val KEY_REPEAT_PENALTY = "repeat_penalty"
    }
}
