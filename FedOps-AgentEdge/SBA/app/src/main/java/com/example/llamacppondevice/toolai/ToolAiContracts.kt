package com.example.llamacppondevice.toolai

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger

const val TOOL_AI_SCHEMA_VERSION = 1
const val TOOL_WEIGHT = "predict_next_weight"
const val TOOL_STEPS = "predict_next_steps"

data class ToolDefinition(
    val id: String,
    val name: String,
    val description: String,
    val inputSpecJson: String,
    val taskSpecJson: String?,
    val agentDescription: String,
    val outputName: String,
    val outputUnit: String,
    val outputFormat: String
) {
    fun toJson(): JSONObject {
        val outputSpec = JSONObject()
            .put("name", outputName)
            .put("unit", outputUnit)
            .put("format", outputFormat)
        return JSONObject()
            .put("id", id)
            .put("name", name)
            .put("description", description)
            .put("inputSpec", JSONObject(inputSpecJson))
            .put("taskSpec", taskSpecJson?.let(::JSONObject) ?: JSONObject.NULL)
            .put("agentDescription", agentDescription)
            .put("outputSpec", outputSpec)
    }

    companion object {
        fun fromJson(json: JSONObject): ToolDefinition {
            val outputSpec = json.getJSONObject("outputSpec")
            return ToolDefinition(
                id = json.getString("id"),
                name = json.getString("name"),
                description = json.getString("description"),
                inputSpecJson = json.getJSONObject("inputSpec").toString(),
                taskSpecJson = json.optJSONObject("taskSpec")?.toString(),
                agentDescription = json.getString("agentDescription"),
                outputName = outputSpec.getString("name"),
                outputUnit = outputSpec.getString("unit"),
                outputFormat = outputSpec.getString("format")
            )
        }
    }
}

data class ToolAiRegistryMetadata(
    val status: String,
    val message: String
) {
    fun toJson(): JSONObject = JSONObject()
        .put("status", status)
        .put("message", message)

    companion object {
        fun fromCatalogJson(rawJson: String): ToolAiRegistryMetadata =
            fromJson(JSONObject(rawJson))

        fun fromJson(json: JSONObject): ToolAiRegistryMetadata {
            val status = json.get("status")
            require(status is String) { "Tool AI registry status must be a String" }
            require(status in SUPPORTED_STATUSES) {
                "Unsupported Tool AI registry status: $status"
            }
            val message = json.get("message")
            require(message is String) { "Tool AI registry message must be a String" }
            return ToolAiRegistryMetadata(status = status, message = message)
        }

        private val SUPPORTED_STATUSES = setOf("not_connected", "connected", "error")
    }
}

data class ToolModel(
    val id: String,
    val toolId: String,
    val name: String,
    val version: String,
    val source: String,
    val filePath: String,
    val available: Boolean,
    val reason: String
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("toolId", toolId)
        .put("name", name)
        .put("version", version)
        .put("source", source)
        .put("filePath", filePath)
        .put("available", available)
        .put("reason", reason)

    companion object {
        fun fromJson(json: JSONObject): ToolModel = ToolModel(
            id = json.getString("id"),
            toolId = json.getString("toolId"),
            name = json.getString("name"),
            version = json.getString("version"),
            source = json.getString("source"),
            filePath = json.getString("filePath"),
            available = json.getBoolean("available"),
            reason = json.getString("reason")
        )
    }
}

data class ToolState(
    val toolId: String,
    val enabled: Boolean,
    val selectedModelId: String
) {
    fun toJson(): JSONObject = JSONObject()
        .put("toolId", toolId)
        .put("enabled", enabled)
        .put("selectedModelId", selectedModelId)

    companion object {
        fun fromJson(json: JSONObject): ToolState = ToolState(
            toolId = json.getString("toolId"),
            enabled = json.getBoolean("enabled"),
            selectedModelId = json.getString("selectedModelId")
        )
    }
}

data class ToolAiCatalogSnapshot(
    val schemaVersion: Int = TOOL_AI_SCHEMA_VERSION,
    val definitions: List<ToolDefinition>,
    val models: List<ToolModel>,
    val states: List<ToolState>,
    val registry: ToolAiRegistryMetadata = ToolAiRegistryMetadata(
        status = "not_connected",
        message = ""
    )
) {
    fun toJson(): JSONObject {
        val modelsByTool = models.groupBy(ToolModel::toolId)
        val statesByTool = states.associateBy(ToolState::toolId)
        val tools = JSONArray()

        definitions.forEach { definition ->
            val toolModels = modelsByTool[definition.id].orEmpty()
            val state = statesByTool[definition.id]
                ?: ToolState(definition.id, enabled = false, selectedModelId = "")
            val selectedModel = toolModels.firstOrNull { it.id == state.selectedModelId }
            val executable = selectedModel?.available == true
            val reason = when {
                executable -> ""
                selectedModel == null -> "선택한 모델을 찾을 수 없습니다"
                else -> selectedModel.reason.ifBlank { "선택한 모델을 실행할 수 없습니다" }
            }
            val modelArray = JSONArray()
            toolModels.forEach { modelArray.put(it.toJson()) }

            tools.put(
                definition.toJson()
                    .put("enabled", state.enabled)
                    .put("installed", toolModels.isNotEmpty())
                    .put("executable", executable)
                    .put("reason", reason)
                    .put("selectedModelId", state.selectedModelId)
                    .put("models", modelArray)
            )
        }

        return JSONObject()
            .put("schemaVersion", schemaVersion)
            .put("registry", registry.toJson())
            .put("tools", tools)
    }

    companion object {
        fun fromJson(json: JSONObject): ToolAiCatalogSnapshot {
            val definitions = mutableListOf<ToolDefinition>()
            val models = mutableListOf<ToolModel>()
            val states = mutableListOf<ToolState>()
            val tools = json.getJSONArray("tools")

            for (index in 0 until tools.length()) {
                val tool = tools.getJSONObject(index)
                val definition = ToolDefinition.fromJson(tool)
                definitions += definition
                states += ToolState(
                    toolId = definition.id,
                    enabled = tool.getBoolean("enabled"),
                    selectedModelId = tool.getString("selectedModelId")
                )
                val toolModels = tool.getJSONArray("models")
                for (modelIndex in 0 until toolModels.length()) {
                    models += ToolModel.fromJson(toolModels.getJSONObject(modelIndex))
                }
            }

            return ToolAiCatalogSnapshot(
                schemaVersion = json.getInt("schemaVersion"),
                registry = ToolAiRegistryMetadata.fromJson(json.getJSONObject("registry")),
                definitions = definitions,
                models = models,
                states = states
            )
        }
    }
}

data class ToolAiTensor(
    val name: String,
    val dataType: String,
    val shape: List<Long>,
    val values: List<Float>
) {
    fun toJson(): JSONObject = JSONObject()
        .put("name", name)
        .put("dataType", dataType)
        .put("shape", shape.toLongJsonArray())
        .put("values", values.toFloatJsonArray())

    companion object {
        fun fromJson(json: JSONObject): ToolAiTensor = ToolAiTensor(
            name = json.getString("name"),
            dataType = json.getString("dataType"),
            shape = json.getJSONArray("shape").toLongList(),
            values = json.getJSONArray("values").toFloatList()
        )
    }
}

data class ToolAiExecutionInput(
    val tensors: List<ToolAiTensor>,
    val outputTransform: String? = null
) {
    fun toJson(): String = toJsonObject().toString()

    fun toJsonObject(): JSONObject = JSONObject()
        .apply { outputTransform?.let { put("outputTransform", it) } }
        .put("tensors", tensors.toJsonArray { it.toJson() })

    companion object {
        fun fromJson(json: JSONObject): ToolAiExecutionInput = ToolAiExecutionInput(
            tensors = json.getJSONArray("tensors").toObjectList(ToolAiTensor::fromJson),
            outputTransform = json.optString("outputTransform").takeIf(String::isNotBlank)
        )
    }
}

data class ToolAiExecutionResult(
    val toolId: String,
    val outputs: List<ToolAiTensor>
) {
    fun toJson(): String = toJsonObject().toString()

    fun toJsonObject(): JSONObject = JSONObject()
        .put("toolId", toolId)
        .put("outputs", outputs.toJsonArray { it.toJson() })

    companion object {
        fun fromJson(json: JSONObject): ToolAiExecutionResult = ToolAiExecutionResult(
            toolId = json.getString("toolId"),
            outputs = json.getJSONArray("outputs").toObjectList(ToolAiTensor::fromJson)
        )
    }
}

private fun List<Long>.toLongJsonArray(): JSONArray = JSONArray().also { array ->
    forEach(array::put)
}

private fun List<Float>.toFloatJsonArray(): JSONArray = JSONArray().also { array ->
    forEach(array::put)
}

private fun <T> List<T>.toJsonArray(toJson: (T) -> JSONObject): JSONArray =
    JSONArray().also { array -> forEach { array.put(toJson(it)) } }

private fun JSONArray.toLongList(): List<Long> =
    (0 until length()).map { index ->
        val value = get(index)
        require(value is Number) { "shape[$index] must be a JSON number" }
        value.toExactLong("shape[$index]")
    }

private fun JSONArray.toFloatList(): List<Float> =
    (0 until length()).map { index ->
        val value = get(index)
        require(value is Number) { "values[$index] must be a JSON number" }
        value.toFloat32("values[$index]")
    }

private fun Number.toExactLong(name: String): Long {
    return try {
        when (this) {
            is Byte -> toLong()
            is Short -> toLong()
            is Int -> toLong()
            is Long -> this
            is BigInteger -> longValueExact()
            is BigDecimal -> longValueExact()
            else -> throw IllegalArgumentException(
                "$name must use an integral JSON number type"
            )
        }
    } catch (_: ArithmeticException) {
        throw IllegalArgumentException("$name must be an exact integral Long")
    }
}

private fun Number.toFloat32(name: String): Float {
    val value = toDouble()
    require(value.isFinite()) { "$name must be finite" }
    require(value >= -Float.MAX_VALUE.toDouble() && value <= Float.MAX_VALUE.toDouble()) {
        "$name is outside float32 range"
    }
    return value.toFloat()
}

private fun <T> JSONArray.toObjectList(fromJson: (JSONObject) -> T): List<T> =
    (0 until length()).map { fromJson(getJSONObject(it)) }
