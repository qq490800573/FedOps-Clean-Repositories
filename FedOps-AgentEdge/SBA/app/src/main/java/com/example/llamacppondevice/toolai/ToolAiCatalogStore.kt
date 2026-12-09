package com.example.llamacppondevice.toolai

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import java.io.File

class ToolAiCatalogStore(
    context: Context,
    private val modelSupplier: () -> List<ToolModel>,
    private val availabilitySupplier: (ToolModel) -> Boolean,
    private val modelSelectionHandler: (toolId: String, modelId: String) -> Boolean,
    private val activeModelIdResolver: (toolId: String, persistedModelId: String) -> String
) {
    private val appContext = context.applicationContext
    private val preferences: SharedPreferences = appContext.getSharedPreferences(
        PREFERENCES_FILE,
        Context.MODE_PRIVATE
    )

    fun definitions(): List<ToolDefinition> = mockRegistryDefinitions()

    private fun mockRegistryDefinitions(): List<ToolDefinition> =
        mockRegistryBundleIds()
            .sorted()
            .mapNotNull { bundleId ->
                val rawManifest = readBundleText(bundleId, TOOL_MANIFEST_FILE)
                    ?: return@mapNotNull null

                val manifest = JSONObject(rawManifest)
                val tool = manifest.getJSONObject("tool")
                val output = manifest.getJSONObject("output")

                ToolDefinition(
                    id = tool.getString("id"),
                    name = tool.getString("name"),
                    description = tool.getString("description"),
                    inputSpecJson = rawManifest,
                    taskSpecJson = readBundleText(bundleId, TASK_MANIFEST_FILE),
                    agentDescription = tool.getString("agentDescription"),
                    outputName = output.getString("name"),
                    outputUnit = output.getString("unit"),
                    outputFormat = output.getString("format")
                )
            }

    private fun readBundleText(bundleId: String, fileName: String): String? {
        val assetDirectory = "$MOCK_REGISTRY_ROOT/$bundleId"
        if (fileName in appContext.assets.list(assetDirectory).orEmpty()) {
            return appContext.assets.open("$assetDirectory/$fileName")
                .bufferedReader()
                .use { it.readText() }
        }
        val installed = File(
            appContext.filesDir,
            "tool_ai/$MOCK_REGISTRY_ROOT/$bundleId/$fileName"
        )
        if (installed.isFile) return installed.readText()
        return null
    }

    private fun mockRegistryBundleIds(): Set<String> {
        val assetBundles = appContext.assets.list(MOCK_REGISTRY_ROOT).orEmpty().toSet()
        val installedBundles = File(appContext.filesDir, "tool_ai/$MOCK_REGISTRY_ROOT")
            .listFiles { file -> file.isDirectory }
            .orEmpty()
            .map(File::getName)
            .toSet()
        return assetBundles + installedBundles
    }

    fun models(): List<ToolModel> {
        return modelSupplier()
            .distinctBy(ToolModel::id)
            .filter { model -> definitions().any { it.id == model.toolId } }
            .map { model ->
                val available = availabilitySupplier(model)
                model.copy(
                    available = available,
                    reason = if (available) "" else model.reason.ifBlank {
                        "모델을 실행할 수 없습니다"
                    }
                )
            }
    }

    fun state(toolId: String): ToolState {
        require(definitions().any { it.id == toolId }) { "Unknown Tool AI: $toolId" }
        val defaultModelId = defaultModelId(toolId)
        val persistedModelId = preferences.getString(
            selectedModelPreferenceKey(toolId),
            defaultModelId
        ) ?: defaultModelId
        return ToolState(
            toolId = toolId,
            enabled = preferences.getBoolean(enabledPreferenceKey(toolId), true),
            selectedModelId = activeModelIdResolver(toolId, persistedModelId)
        )
    }

    fun setEnabled(toolId: String, enabled: Boolean): Boolean {
        if (definitions().none { it.id == toolId }) return false
        if (enabled && !hasExecutableSelectedModel(toolId)) return false
        preferences.edit().putBoolean(enabledPreferenceKey(toolId), enabled).apply()
        return true
    }

    fun selectModel(toolId: String, modelId: String): Boolean {
        if (definitions().none { it.id == toolId }) return false
        val model = models().firstOrNull { it.toolId == toolId && it.id == modelId }
            ?: return false
        if (!model.available || !modelSelectionHandler(toolId, modelId)) return false
        preferences.edit()
            .putString(selectedModelPreferenceKey(toolId), modelId)
            .apply()
        return true
    }

    fun removeState(toolId: String) {
        preferences.edit()
            .remove(enabledPreferenceKey(toolId))
            .remove(selectedModelPreferenceKey(toolId))
            .apply()
    }

    fun enabledDefinitions(): List<ToolDefinition> = definitions().filter { definition ->
        state(definition.id).enabled && hasExecutableSelectedModel(definition.id)
    }

    fun snapshot(): ToolAiCatalogSnapshot = ToolAiCatalogSnapshot(
        definitions = definitions(),
        models = models(),
        states = definitions().map { state(it.id) }
    )

    fun snapshotJson(registryCatalogJson: String): String = snapshot()
        .copy(registry = ToolAiRegistryMetadata.fromCatalogJson(registryCatalogJson))
        .toJson()
        .toString()

    private fun hasExecutableSelectedModel(toolId: String): Boolean {
        val selectedModelId = state(toolId).selectedModelId
        return models().any { model ->
            model.toolId == toolId && model.id == selectedModelId && model.available
        }
    }

    private fun enabledPreferenceKey(toolId: String): String = "enabled_$toolId"

    private fun selectedModelPreferenceKey(toolId: String): String =
        "selected_${toolId}_tool_model"

    private fun defaultModelId(toolId: String): String =
        models().firstOrNull { it.toolId == toolId }?.id.orEmpty()

    private companion object {
        private const val PREFERENCES_FILE = "tool_ai_models"
        private const val MOCK_REGISTRY_ROOT = "mock_registry"
        private const val TOOL_MANIFEST_FILE = "tool.json"
        private const val TASK_MANIFEST_FILE = "task.json"
    }
}
