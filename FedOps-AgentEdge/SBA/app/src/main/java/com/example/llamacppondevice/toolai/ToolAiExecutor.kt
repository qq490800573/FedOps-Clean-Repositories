package com.example.llamacppondevice.toolai

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

class ToolAiInputException(
    message: String,
    cause: Throwable? = null
) : IllegalArgumentException(message, cause)

class ToolAiExecutor(
    private val catalog: ToolAiCatalogStore,
    private val runWeight: suspend (ToolModel, JSONObject) -> Float,
    private val runSteps: suspend (ToolModel, JSONObject) -> Float,
    private val genericRunner: GenericOnnxToolRunner
) {
    suspend fun execute(toolId: String, inputJson: String): ToolAiExecutionResult {
        val definition = catalog.definitions().firstOrNull { it.id == toolId }
            ?: throw IllegalArgumentException("Unknown Tool AI: $toolId")
        val state = catalog.state(toolId)
        check(state.enabled) { "Tool AI is disabled: $toolId" }
        val models = catalog.models()
        val model = models.firstOrNull { candidate ->
            candidate.toolId == toolId && candidate.id == state.selectedModelId
        } ?: throw IllegalStateException("Selected Tool AI model does not exist: ${state.selectedModelId}")
        check(model.available) {
            model.reason.ifBlank { "Selected Tool AI model is not executable: ${model.id}" }
        }

        val input = try {
            JSONObject(inputJson)
        } catch (e: JSONException) {
            throw ToolAiInputException(e.message ?: "Invalid Tool AI JSON", e)
        }
        return executeCompactManifest(definition, model, input)
    }

    private suspend fun executeCompactManifest(
        definition: ToolDefinition,
        model: ToolModel,
        input: JSONObject
    ): ToolAiExecutionResult {
        val executionInput = parseManifestInput(normalizeCompactInput(definition, input))
        if (!model.source.startsWith(FEDERATED_SOURCE_PREFIX)) {
            return runGeneric(definition, model, executionInput)
        }
        val features = executionInput.tensors.singleOrNull { it.name == FEATURES_TENSOR_NAME }
            ?: throw ToolAiInputException("Compact manifest requires one features tensor")
        if (features.dataType != DATA_TYPE_FLOAT32 || features.values.any { !it.isFinite() }) {
            throw ToolAiInputException("Compact features tensor must contain finite float32 values")
        }
        val rows = features.shape.getOrNull(1)?.toInt()
            ?: throw ToolAiInputException("Compact features tensor must have [1, rows, columns] shape")
        val columns = features.shape.getOrNull(2)?.toInt()
            ?: throw ToolAiInputException("Compact features tensor must have [1, rows, columns] shape")
        if (features.shape.size != 3 || features.shape[0] != 1L || rows <= 0 || columns <= 0) {
            throw ToolAiInputException("Compact features tensor must have [1, rows, columns] shape")
        }
        if (features.values.size != rows * columns) {
            throw ToolAiInputException("Compact features tensor shape does not match its values")
        }

        return when (definition.id) {
            TOOL_WEIGHT -> {
                requireFeatureShape(features, rows = 5, columns = 3)
                val legacyInput = JSONObject()
                    .put("dates", featureColumn(features, rows, columns, 0))
                    .put("weights", featureColumn(features, rows, columns, 1))
                    .put("bmis", featureColumn(features, rows, columns, 2))
                scalarResult(definition, runWeight(model, legacyInput))
            }
            TOOL_STEPS -> {
                requireFeatureShape(features, rows = 48, columns = 7)
                val hour = cyclicIndex(features.values[1], features.values[2], 24)
                val dayOfWeek = cyclicIndex(features.values[3], features.values[4], 7)
                val legacyInput = JSONObject()
                    .put("stepsWindow", featureColumn(features, rows, columns, 0))
                    .put("startHour", hour)
                    .put("startDow", dayOfWeek)
                scalarResult(definition, runSteps(model, legacyInput))
            }
            else -> throw ToolAiInputException(
                "Federated parameter execution is unsupported for Tool AI: ${definition.id}"
            )
        }
    }

    /**
     * The public AIDL still exposes the original weight/steps argument methods.
     * Convert those boundary payloads to the same manifest tensor contract used
     * by registry Tools so every model continues through one execution path.
     */
    private fun normalizeCompactInput(definition: ToolDefinition, input: JSONObject): JSONObject {
        if (input.has("tensors")) return input
        return when (definition.id) {
            TOOL_WEIGHT -> legacyWeightInputAsManifest(definition, input)
            TOOL_STEPS -> legacyStepsInputAsManifest(definition, input)
            else -> input
        }
    }

    private fun legacyWeightInputAsManifest(definition: ToolDefinition, input: JSONObject): JSONObject {
        val dates = input.getJSONArray("dates").floatValues()
        val weights = input.getJSONArray("weights").floatValues()
        val bmis = input.getJSONArray("bmis").floatValues()
        if (dates.size != 5 || weights.size != 5 || bmis.size != 5) {
            throw ToolAiInputException("Weight prediction requires five dates, weights, and BMI values")
        }
        val values = buildList(15) {
            repeat(5) { index ->
                add(dates[index])
                add(weights[index])
                add(bmis[index])
            }
        }
        return compactExecutionInput(definition, rows = 5, columns = 3, values = values)
    }

    private fun legacyStepsInputAsManifest(definition: ToolDefinition, input: JSONObject): JSONObject {
        val steps = input.getJSONArray("stepsWindow").floatValues()
        if (steps.size != 48) {
            throw ToolAiInputException("Steps prediction requires 48 hourly step values")
        }
        val startHour = input.getInt("startHour").coerceIn(0, 23)
        val startDow = input.getInt("startDow").coerceIn(0, 6)
        val values = buildList(48 * 7) {
            repeat(48) { index ->
                val hourOffset = startHour + index
                val hour = hourOffset.mod(24)
                val dayOfWeek = (startDow + hourOffset / 24).mod(7)
                val hourAngle = 2.0 * PI * hour / 24.0
                val weekAngle = 2.0 * PI * dayOfWeek / 7.0
                val slice = steps.subList((index - 5).coerceAtLeast(0), index + 1)
                val mean = slice.map(Float::toDouble).average()
                val standardDeviation = sqrt(
                    slice.sumOf { value ->
                        val delta = value.toDouble() - mean
                        delta * delta
                    } / slice.size
                )
                add(steps[index])
                add(sin(hourAngle).toFloat())
                add(cos(hourAngle).toFloat())
                add(sin(weekAngle).toFloat())
                add(cos(weekAngle).toFloat())
                add(mean.toFloat())
                add(standardDeviation.toFloat())
            }
        }
        return compactExecutionInput(definition, rows = 48, columns = 7, values = values)
    }

    private fun compactExecutionInput(
        definition: ToolDefinition,
        rows: Int,
        columns: Int,
        values: List<Float>
    ): JSONObject = JSONObject()
        .apply {
            runCatching { JSONObject(definition.inputSpecJson) }
                .getOrNull()
                ?.optJSONObject("output")
                ?.optString("transform")
                ?.takeIf(String::isNotBlank)
                ?.let { put("outputTransform", it) }
        }
        .put(
            "tensors",
            JSONArray().put(
                JSONObject()
                    .put("name", FEATURES_TENSOR_NAME)
                    .put("dataType", DATA_TYPE_FLOAT32)
                    .put("shape", JSONArray().put(1).put(rows).put(columns))
                .put("values", JSONArray(values))
            )
        )

    private fun JSONArray.floatValues(): List<Float> = List(length()) { index ->
        getDouble(index).toFloat()
    }

    private fun requireFeatureShape(features: ToolAiTensor, rows: Int, columns: Int) {
        if (features.shape != listOf(1L, rows.toLong(), columns.toLong())) {
            throw ToolAiInputException(
                "Unexpected compact features shape: ${features.shape}; need [1, $rows, $columns]"
            )
        }
    }

    private fun featureColumn(
        features: ToolAiTensor,
        rows: Int,
        columns: Int,
        column: Int
    ): JSONArray = JSONArray().also { result ->
        repeat(rows) { row -> result.put(features.values[row * columns + column]) }
    }

    private fun cyclicIndex(sine: Float, cosine: Float, period: Int): Int {
        val normalized = atan2(sine.toDouble(), cosine.toDouble()) / (2.0 * PI)
        return (normalized * period).roundToInt().mod(period)
    }

    private fun scalarResult(definition: ToolDefinition, value: Float): ToolAiExecutionResult {
        check(value.isFinite()) { "Tool AI output is not finite: ${definition.id}" }
        return ToolAiExecutionResult(
            toolId = definition.id,
            outputs = listOf(
                ToolAiTensor(
                    name = definition.outputName,
                    dataType = DATA_TYPE_FLOAT32,
                    shape = listOf(1L),
                    values = listOf(value)
                )
            )
        )
    }

    private fun runGeneric(
        definition: ToolDefinition,
        model: ToolModel,
        input: ToolAiExecutionInput
    ): ToolAiExecutionResult {
        val result = genericRunner.run(model, input)
        check(result.outputs.size == 1) {
            "Tool AI must return exactly one output: ${definition.id}"
        }
        return result.copy(
            outputs = listOf(result.outputs.single().copy(name = definition.outputName))
        )
    }

    private fun parseManifestInput(input: JSONObject): ToolAiExecutionInput = try {
        ToolAiExecutionInput.fromJson(input)
    } catch (e: ToolAiInputException) {
        throw e
    } catch (e: JSONException) {
        throw ToolAiInputException(e.message ?: "Invalid manifest Tool AI input", e)
    } catch (e: IllegalArgumentException) {
        throw ToolAiInputException(e.message ?: "Invalid manifest Tool AI input", e)
    }

    private companion object {
        const val FEATURES_TENSOR_NAME = "features"
        const val FEDERATED_SOURCE_PREFIX = "federated_"
        const val DATA_TYPE_FLOAT32 = "float32"
    }
}
