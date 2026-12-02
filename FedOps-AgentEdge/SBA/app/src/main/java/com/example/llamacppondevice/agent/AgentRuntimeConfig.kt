package com.example.llamacppondevice.agent

import android.content.Context
import org.json.JSONObject

data class AgentRuntimeConfig(
    val routerMaxTokens: Int,
    val maxToolIterations: Int,
    val ragTopK: Int,
    val ragDecisionMaxTokens: Int,
    val inputRequestTimeoutMs: Long,
    val reactRulesEnabled: String,
    val reactRulesDisabled: String
)

object AgentRuntimeConfigLoader {
    @Volatile
    private var cachedConfig: AgentRuntimeConfig? = null

    fun loadConfig(context: Context): AgentRuntimeConfig {
        val existing = cachedConfig
        if (existing != null) return existing

        val json = context.assets.open("prompts/agent_config.json")
            .bufferedReader()
            .use { it.readText() }
        val obj = JSONObject(json)

        val config = AgentRuntimeConfig(
            routerMaxTokens = obj.optInt("router_max_tokens", 24),
            maxToolIterations = obj.optInt("max_tool_iterations", 3),
            ragTopK = obj.optInt("rag_top_k", 3),
            ragDecisionMaxTokens = obj.optInt("rag_decision_max_tokens", 8),
            inputRequestTimeoutMs = obj.optLong("input_request_timeout_ms", 3000L),
            reactRulesEnabled = obj.optString(
                "react_rules_enabled",
                "Use ReAct with Thought/Action/Action Input/Observation/Final only."
            ),
            reactRulesDisabled = obj.optString(
                "react_rules_disabled",
                "Do not output Thought. Only Action/Action Input/Observation/Final."
            )
        )
        cachedConfig = config
        return config
    }
}
