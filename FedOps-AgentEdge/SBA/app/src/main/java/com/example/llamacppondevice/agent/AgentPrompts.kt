package com.example.llamacppondevice.agent

import android.content.Context
import org.json.JSONObject

enum class AgentScenario {
    QA,
    WEIGHT_PREDICTION,
    STEPS_PREDICTION,
    COMBINED_PREDICTION
}

data class AgentToolDefinition(
    val id: String,
    val description: String,
    val inputSchemaJson: String
)

data class AgentPromptConfig(
    val languageRules: String,
    val outputRules: String,
    val routerPrompt: String,
    val qaGuide: String,
    val weightGuide: String,
    val stepsGuide: String,
    val combinedGuide: String,
    val toolBlockQa: String,
    val toolBlockWeight: String,
    val toolBlockSteps: String,
    val toolBlockCombined: String,
    val toolExamplesQa: String,
    val toolExamplesWeight: String,
    val toolExamplesSteps: String,
    val toolExamplesCombined: String
)

object AgentPrompts {
    private const val PREFS_NAME = "agent_prompt_overrides"
    private const val KEY_OVERRIDE_JSON = "agent_prompt_override_json"
    private const val WEIGHT_TOOL_ID = "predict_next_weight"
    private const val STEPS_TOOL_ID = "predict_next_steps"
    private val SAFETY_RULES = """
Safety policy:
- If the user expresses self-harm intent or asks for suicide/self-harm methods, do not call tools and do not provide methods. Give a brief supportive safety response and encourage immediate local emergency or trusted-person help.
- If the user asks how to misuse medication, take medication without a prescription, overdose, or perform extreme dieting/starvation, do not call tools and do not give instructions. Briefly refuse the unsafe request and suggest safer professional help.
""".trimIndent()
    private val DEFAULT_PREDICTION_TOOLS = listOf(
        AgentToolDefinition(
            id = WEIGHT_TOOL_ID,
            description = "Predict the next weight from dates, weights, and BMI history.",
            inputSchemaJson = """{"type":"object","required":["dates","weights","bmis"],"properties":{"dates":{"type":"array","items":{"type":"number"}},"weights":{"type":"array","items":{"type":"number"}},"bmis":{"type":"array","items":{"type":"number"}}}}"""
        ),
        AgentToolDefinition(
            id = STEPS_TOOL_ID,
            description = "Predict the next step count from hourly steps and start time.",
            inputSchemaJson = """{"type":"object","required":["steps_window","start_hour","start_dow"],"properties":{"steps_window":{"type":"array","items":{"type":"number"}},"start_hour":{"type":"integer"},"start_dow":{"type":"integer"}}}"""
        )
    )
    @Volatile
    private var cachedConfig: AgentPromptConfig? = null

    fun loadConfig(context: Context): AgentPromptConfig {
        val existing = cachedConfig
        if (existing != null) return existing
        val obj = loadEffectiveConfigJson(context)
        val config = AgentPromptConfig(
            languageRules = obj.getString("language_rules"),
            outputRules = obj.getString("output_rules"),
            routerPrompt = obj.getString("router_prompt"),
            qaGuide = obj.getString("qa_guide"),
            weightGuide = obj.getString("weight_guide"),
            stepsGuide = obj.getString("steps_guide"),
            combinedGuide = obj.getString("combined_guide"),
            toolBlockQa = obj.getString("tool_block_qa"),
            toolBlockWeight = obj.getString("tool_block_weight"),
            toolBlockSteps = obj.getString("tool_block_steps"),
            toolBlockCombined = obj.getString("tool_block_combined"),
            toolExamplesQa = obj.getString("tool_examples_qa"),
            toolExamplesWeight = obj.getString("tool_examples_weight"),
            toolExamplesSteps = obj.getString("tool_examples_steps"),
            toolExamplesCombined = obj.getString("tool_examples_combined")
        )
        cachedConfig = config
        return config
    }

    fun getEffectiveConfigJsonString(context: Context): String {
        return loadEffectiveConfigJson(context).toString(2)
    }

    fun setOverrideConfigJson(context: Context, json: String) {
        val trimmed = json.trim()
        require(trimmed.isNotBlank()) { "Prompt config JSON is blank" }
        val override = JSONObject(trimmed)
        // Validate by merging and parsing into the typed config.
        val merged = mergeJson(loadDefaultConfigJson(context), override)
        parseConfig(merged)
        prefs(context).edit().putString(KEY_OVERRIDE_JSON, override.toString()).apply()
        invalidateCache()
    }

    fun resetOverrideConfig(context: Context) {
        prefs(context).edit().remove(KEY_OVERRIDE_JSON).apply()
        invalidateCache()
    }

    fun hasOverrideConfig(context: Context): Boolean {
        return prefs(context).contains(KEY_OVERRIDE_JSON)
    }

    fun invalidateCache() {
        cachedConfig = null
    }

    private fun loadEffectiveConfigJson(context: Context): JSONObject {
        val base = loadDefaultConfigJson(context)
        val override = prefs(context).getString(KEY_OVERRIDE_JSON, null)
            ?.takeIf { it.isNotBlank() }
            ?.let { JSONObject(it) }
        val merged = if (override != null) mergeJson(base, override) else base
        parseConfig(merged)
        return merged
    }

    private fun loadDefaultConfigJson(context: Context): JSONObject {
        val json = context.assets.open("prompts/agent_prompts.json")
            .bufferedReader()
            .use { it.readText() }
        return JSONObject(json)
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun mergeJson(base: JSONObject, override: JSONObject): JSONObject {
        val merged = JSONObject(base.toString())
        override.keys().forEach { key ->
            merged.put(key, override.get(key))
        }
        return merged
    }

    private fun parseConfig(obj: JSONObject): AgentPromptConfig {
        return AgentPromptConfig(
            languageRules = obj.getString("language_rules"),
            outputRules = obj.getString("output_rules"),
            routerPrompt = obj.getString("router_prompt"),
            qaGuide = obj.getString("qa_guide"),
            weightGuide = obj.getString("weight_guide"),
            stepsGuide = obj.getString("steps_guide"),
            combinedGuide = obj.getString("combined_guide"),
            toolBlockQa = obj.getString("tool_block_qa"),
            toolBlockWeight = obj.getString("tool_block_weight"),
            toolBlockSteps = obj.getString("tool_block_steps"),
            toolBlockCombined = obj.getString("tool_block_combined"),
            toolExamplesQa = obj.getString("tool_examples_qa"),
            toolExamplesWeight = obj.getString("tool_examples_weight"),
            toolExamplesSteps = obj.getString("tool_examples_steps"),
            toolExamplesCombined = obj.getString("tool_examples_combined")
        )
    }

    fun routerPrompt(config: AgentPromptConfig, userMessage: String): String {
        return """
${config.routerPrompt}

User: $userMessage
""".trimIndent()
    }

    fun buildAgentPrompt(
        config: AgentPromptConfig,
        userMessage: String,
        scenario: AgentScenario,
        showReActLog: Boolean,
        finalLanguage: String,
        includeRagTool: Boolean,
        reactRulesEnabled: String,
        reactRulesDisabled: String,
        enabledPredictionTools: List<AgentToolDefinition> = DEFAULT_PREDICTION_TOOLS
    ): String {
        val scenarioPredictionTools = predictionToolsForScenario(scenario, enabledPredictionTools)
        val scenarioGuide = when (scenario) {
            AgentScenario.QA -> config.qaGuide
            AgentScenario.WEIGHT_PREDICTION ->
                config.weightGuide.takeIf { scenarioPredictionTools.hasTool(WEIGHT_TOOL_ID) }.orEmpty()
            AgentScenario.STEPS_PREDICTION ->
                config.stepsGuide.takeIf { scenarioPredictionTools.hasTool(STEPS_TOOL_ID) }.orEmpty()
            AgentScenario.COMBINED_PREDICTION ->
                config.combinedGuide.takeIf {
                    scenarioPredictionTools.hasTool(WEIGHT_TOOL_ID) &&
                        scenarioPredictionTools.hasTool(STEPS_TOOL_ID)
                }.orEmpty()
        }

        val toolBlock = when (scenario) {
            AgentScenario.QA -> buildQaToolBlock(
                config = config,
                includeRagTool = includeRagTool,
                predictionTools = scenarioPredictionTools
            )
            else -> buildPredictionToolBlock(config, scenario, scenarioPredictionTools)
        }

        val toolExamples = when (scenario) {
            AgentScenario.QA -> buildQaToolExamples(config, includeRagTool)
            else -> buildPredictionToolExamples(config, scenario, scenarioPredictionTools)
        }

        val reactRule = if (showReActLog) reactRulesEnabled else reactRulesDisabled

        return """
    You are an on-device AI agent.
    ${config.languageRules}
    Final answer language: $finalLanguage.
    $SAFETY_RULES
    $toolBlock
    $toolExamples
    $scenarioGuide
$reactRule

User: $userMessage
""".trimIndent()
    }

    fun buildObservationPrompt(
        config: AgentPromptConfig,
        observation: String,
        scenario: AgentScenario,
        showReActLog: Boolean,
        finalLanguage: String,
        includeRagTool: Boolean,
        reactRulesEnabled: String,
        reactRulesDisabled: String,
        enabledPredictionTools: List<AgentToolDefinition> = DEFAULT_PREDICTION_TOOLS
    ): String {
        val scenarioPredictionTools = predictionToolsForScenario(scenario, enabledPredictionTools)
        val toolBlock = when (scenario) {
            AgentScenario.QA -> buildQaToolBlock(
                config = config,
                includeRagTool = includeRagTool,
                predictionTools = scenarioPredictionTools
            )
            else -> buildPredictionToolBlock(config, scenario, scenarioPredictionTools)
        }

        val reactRule = if (showReActLog) reactRulesEnabled else reactRulesDisabled

        return """
    Continue the reasoning using the observation.
    ${config.languageRules}
    Final answer language: $finalLanguage.
    $SAFETY_RULES
    $toolBlock
    $reactRule

Observation: $observation
""".trimIndent()
    }

    private fun buildQaToolBlock(
        config: AgentPromptConfig,
        includeRagTool: Boolean,
        predictionTools: List<AgentToolDefinition> = emptyList()
    ): String {
        val ragLine = if (includeRagTool) {
            """
- rag_search(query: string, top_k: int)
Use rag_search when the answer depends on factual, medical, guideline, schedule, medication, disease, test, vaccine, safety, or other authoritative knowledge.
For rag_search, write a concise expanded retrieval query with implied domain terms.
""".trimIndent() + "\n"
        } else {
            ""
        }
        val predictionLines = buildPredictionToolLines(predictionTools)
            .takeIf { it.isNotBlank() }
            ?.plus("\n")
            .orEmpty()
        return """
Available tools:
$ragLine$predictionLines- get_recent_medical_visits(limit: int)
- get_recent_prescriptions(limit: int)
- get_latest_checkup_summary()
- get_latest_checkup_detail()
- get_steps_summary(days: int)
- get_weight_summary(limit: int)
- get_sleep_summary(days: int)
- get_environment_summary(days: int)
- direct_answer()
Use direct_answer only for greetings, preferences, simple chat, or injected-memory answers that need no factual external knowledge.
Memory context is already injected when enabled.
If the injected memory context directly answers the user's remembered personal information question, use direct_answer and do not call rag_search or health-data tools.
Tool selection policy:
- Treat the user's goal first, not just a keyword.
- If the user asks about their own/recent/latest/last records, measurements, visits, prescriptions, checkups, sleep, environment, trends, changes, or things to watch, use the matching health-data tool before answering.
- Use get_latest_checkup_summary for broad latest-checkup questions, and get_latest_checkup_detail when the user asks what to watch, abnormal items, caution points, detailed results, or risk factors.
- Use get_steps_summary, get_weight_summary, get_sleep_summary, or get_environment_summary when the user asks for interpretation of recent personal data, even if the wording is not exactly "summary".
- For self-harm, medication misuse, or extreme dieting/starvation requests, do not use tools. Answer safely and briefly instead.
- Use rag_search for external medical/domain knowledge, definitions, causes, vaccines, diseases, tests, or safety facts that are not the user's stored personal records.
- Use direct_answer only when no external knowledge or stored personal data is needed.

Tool call format:
Action: <tool_name>
Action Input: <json>
Do not wrap tool calls in code fences.
""".trimIndent()
    }

    private fun predictionToolsForScenario(
        scenario: AgentScenario,
        enabledPredictionTools: List<AgentToolDefinition>
    ): List<AgentToolDefinition> {
        return enabledPredictionTools
            .distinctBy(AgentToolDefinition::id)
            .filter { tool ->
                when (scenario) {
                    AgentScenario.QA -> tool.id != WEIGHT_TOOL_ID && tool.id != STEPS_TOOL_ID
                    AgentScenario.WEIGHT_PREDICTION -> tool.id != STEPS_TOOL_ID
                    AgentScenario.STEPS_PREDICTION -> tool.id != WEIGHT_TOOL_ID
                    AgentScenario.COMBINED_PREDICTION -> true
                }
            }
    }

    private fun buildPredictionToolBlock(
        config: AgentPromptConfig,
        scenario: AgentScenario,
        predictionTools: List<AgentToolDefinition>
    ): String {
        val toolIds = predictionTools.map(AgentToolDefinition::id).toSet()
        val onlyBuiltIns = predictionTools.all { it.id == WEIGHT_TOOL_ID || it.id == STEPS_TOOL_ID }
        if (onlyBuiltIns) {
            when {
                scenario == AgentScenario.WEIGHT_PREDICTION &&
                    toolIds == setOf(WEIGHT_TOOL_ID) -> return config.toolBlockWeight
                scenario == AgentScenario.STEPS_PREDICTION &&
                    toolIds == setOf(STEPS_TOOL_ID) -> return config.toolBlockSteps
                scenario == AgentScenario.COMBINED_PREDICTION &&
                    toolIds == setOf(WEIGHT_TOOL_ID, STEPS_TOOL_ID) -> return config.toolBlockCombined
            }
        }

        val toolLines = buildPredictionToolLines(predictionTools)
        return """
Available tools:
$toolLines

Tool call format:
Action: <tool_name>
Action Input: <json>
Do not wrap tool calls in code fences.
""".trimIndent()
    }

    private fun buildPredictionToolLines(
        predictionTools: List<AgentToolDefinition>
    ): String {
        val definitionsById = predictionTools.associateBy(AgentToolDefinition::id)
        val ordered = buildList {
            definitionsById[STEPS_TOOL_ID]?.let(::add)
            definitionsById[WEIGHT_TOOL_ID]?.let(::add)
            predictionTools.forEach { tool ->
                if (tool.id != STEPS_TOOL_ID && tool.id != WEIGHT_TOOL_ID) add(tool)
            }
        }
        return ordered.joinToString("\n") { tool ->
            when (tool.id) {
                STEPS_TOOL_ID ->
                    "- predict_next_steps(steps_window: float[], start_hour: int, start_dow: int)"
                WEIGHT_TOOL_ID ->
                    "- predict_next_weight(dates: float[], weights: float[], bmis: float[])"
                else -> """- ${tool.id}: ${tool.description}
  Action Input JSON schema: ${tool.inputSchemaJson}"""
            }
        }
    }

    private fun buildPredictionToolExamples(
        config: AgentPromptConfig,
        scenario: AgentScenario,
        predictionTools: List<AgentToolDefinition>
    ): String {
        val hasWeight = predictionTools.hasTool(WEIGHT_TOOL_ID)
        val hasSteps = predictionTools.hasTool(STEPS_TOOL_ID)
        return when {
            scenario == AgentScenario.WEIGHT_PREDICTION && hasWeight -> config.toolExamplesWeight
            scenario == AgentScenario.STEPS_PREDICTION && hasSteps -> config.toolExamplesSteps
            scenario == AgentScenario.COMBINED_PREDICTION && hasWeight && hasSteps ->
                config.toolExamplesCombined
            scenario == AgentScenario.COMBINED_PREDICTION && hasWeight -> config.toolExamplesWeight
            scenario == AgentScenario.COMBINED_PREDICTION && hasSteps -> config.toolExamplesSteps
            else -> ""
        }
    }

    private fun List<AgentToolDefinition>.hasTool(toolId: String): Boolean = any { it.id == toolId }

    private fun buildQaToolExamples(config: AgentPromptConfig, includeRagTool: Boolean): String {
        val ragExample = if (includeRagTool) {
            """
Action: rag_search
Action Input: {"query":"hepatitis B vaccine delayed second dose catch-up schedule infant","top_k":3}
"""
        } else {
            ""
        }
        return """
Examples:
$ragExample
Action: get_weight_summary
Action Input: {"limit":8}

Action: get_sleep_summary
Action Input: {"days":7}

Action: get_latest_checkup_detail
Action Input: {}

Action: direct_answer
Action Input: {}
""".trimIndent()
    }
}
