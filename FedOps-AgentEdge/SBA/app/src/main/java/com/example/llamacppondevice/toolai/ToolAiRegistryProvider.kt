package com.example.llamacppondevice.toolai

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class ToolAiRegistryInstallResult(
    val success: Boolean,
    val message: String
)

interface ToolAiRegistryProvider {
    fun catalogJson(): String

    fun install(
        toolId: String,
        version: String,
        onProgress: (stage: String, progress: Int, message: String) -> Unit = { _, _, _ -> }
    ): ToolAiRegistryInstallResult

    fun deleteInstalledTool(toolId: String): ToolAiRegistryInstallResult
}

/** Uses bundled assets as the registry source until the remote Registry API is available. */
class MockToolAiRegistryProvider(context: Context) : ToolAiRegistryProvider {
    private val appContext = context.applicationContext
    private val installer = ToolAiBundleInstaller(appContext, ASSET_REGISTRY_ROOT)

    override fun catalogJson(): String {
        val tools = JSONArray()
        assetBundleIds().sorted().forEach { tools.put(registryToolJson(it)) }
        return JSONObject()
            .put("schemaVersion", TOOL_AI_SCHEMA_VERSION)
            .put("status", "not_connected")
            .put("message", "Bundled fixture tools only; remote FedOps Tool AI Registry is not configured")
            .put("tools", tools)
            .toString()
    }

    override fun install(
        toolId: String,
        version: String,
        onProgress: (String, Int, String) -> Unit
    ): ToolAiRegistryInstallResult = runCatching {
        require(toolId.isNotBlank()) { "Tool ID가 비어 있습니다" }
        require(version.isNotBlank()) { "설치 버전이 비어 있습니다" }
        val bundleId = findBundleId(toolId)
        installer.install(
            bundleId = bundleId,
            expectedToolId = toolId,
            parameterFileName = resolveParameterFileName(bundleId, version),
            onProgress = onProgress
        )
        ToolAiRegistryInstallResult(true, "$toolId $version 설치 완료")
    }.getOrElse { error ->
        ToolAiRegistryInstallResult(false, error.message ?: "Tool AI 설치 실패")
    }

    override fun deleteInstalledTool(toolId: String): ToolAiRegistryInstallResult = runCatching {
        require(toolId.isNotBlank()) { "Tool ID가 비어 있습니다" }
        val bundleId = assetBundleIds().firstOrNull { assetToolId(it) == toolId }
        require(bundleId !in BUILT_IN_MOCK_BUNDLE_IDS) { "앱 기본 Tool은 삭제할 수 없습니다" }
        installer.delete(toolId)
        ToolAiRegistryInstallResult(true, "$toolId 삭제 완료")
    }.getOrElse { error ->
        ToolAiRegistryInstallResult(false, error.message ?: "Tool AI 삭제 실패")
    }

    private fun registryToolJson(bundleId: String): JSONObject {
        val manifest = readAssetJson(bundleId, TOOL_MANIFEST_FILE)
        val tool = manifest.getJSONObject("tool")
        val output = manifest.getJSONObject("output")
        val toolId = tool.getString("id")
        val name = tool.getString("name")
        val versions = assetFiles(bundleId)
            .mapNotNull(::registryVersionForFile)
            .sortedWith(compareBy { if (it == BASE_VERSION) -1 else it.removePrefix("v").toInt() })
        val models = JSONArray()
        versions.forEach { version ->
            models.put(
                JSONObject()
                    .put("id", "${sanitizeId(toolId)}_registry_$version")
                    .put("toolId", toolId)
                    .put(
                        "name",
                        if (version == BASE_VERSION) "$name 기본 모델"
                        else "$name bundled fixture parameters $version"
                    )
                    .put("version", version)
                    .put("source", "registry")
                    .put("filePath", "")
                    .put("available", true)
                    .put("reason", "")
            )
        }
        return JSONObject()
            .put("id", toolId)
            .put("name", name)
            .put("description", tool.getString("description"))
            .put("inputSpec", manifest)
            .put("taskSpec", readOptionalAssetJson(bundleId, TASK_MANIFEST_FILE) ?: JSONObject.NULL)
            .put("agentDescription", tool.getString("agentDescription"))
            .put(
                "outputSpec",
                JSONObject()
                    .put("name", output.getString("name"))
                    .put("unit", output.getString("unit"))
                    .put("format", output.getString("format"))
            )
            .put("enabled", false)
            .put("installed", false)
            .put("executable", false)
            .put("reason", "")
            .put("selectedModelId", "")
            .put("models", models)
    }

    private fun findBundleId(toolId: String): String =
        assetBundleIds().firstOrNull { assetToolId(it) == toolId }
            ?: throw IllegalArgumentException("Mock Registry에서 Tool을 찾을 수 없습니다: $toolId")

    private fun assetToolId(bundleId: String): String =
        readAssetJson(bundleId, TOOL_MANIFEST_FILE).getJSONObject("tool").getString("id")

    private fun resolveParameterFileName(bundleId: String, version: String): String? {
        val normalized = version.lowercase()
        require(normalized == BASE_VERSION || MODEL_VERSION_PATTERN.matches(normalized)) {
            "지원하지 않는 모델 버전입니다: $version"
        }
        if (normalized == BASE_VERSION) return null
        val fileName = "${normalized}_parameters.json"
        require(fileName in assetFiles(bundleId)) {
            "요청한 글로벌 파라미터를 찾을 수 없습니다: $version"
        }
        return fileName
    }

    private fun registryVersionForFile(fileName: String): String? = when {
        fileName == BASE_MODEL_FILE -> BASE_VERSION
        else -> GLOBAL_PARAMETER_PATTERN.matchEntire(fileName)?.groupValues?.get(1)?.let { "v$it" }
    }

    private fun readAssetJson(bundleId: String, fileName: String): JSONObject =
        appContext.assets.open("$ASSET_REGISTRY_ROOT/$bundleId/$fileName")
            .bufferedReader()
            .use { JSONObject(it.readText()) }

    private fun readOptionalAssetJson(bundleId: String, fileName: String): JSONObject? =
        if (fileName in assetFiles(bundleId)) readAssetJson(bundleId, fileName) else null

    private fun assetBundleIds(): List<String> =
        appContext.assets.list(ASSET_REGISTRY_ROOT).orEmpty().toList()

    private fun assetFiles(bundleId: String): Set<String> =
        appContext.assets.list("$ASSET_REGISTRY_ROOT/$bundleId").orEmpty().toSet()

    private fun sanitizeId(id: String): String = id.replace(Regex("[^A-Za-z0-9_-]"), "_")

    private companion object {
        const val ASSET_REGISTRY_ROOT = "mock_registry"
        const val TOOL_MANIFEST_FILE = "tool.json"
        const val TASK_MANIFEST_FILE = "task.json"
        const val BASE_MODEL_FILE = "model.onnx"
        const val BASE_VERSION = "base"
        val GLOBAL_PARAMETER_PATTERN = Regex("v(\\d+)_parameters\\.json")
        val MODEL_VERSION_PATTERN = Regex("v\\d+")
        val BUILT_IN_MOCK_BUNDLE_IDS = setOf("weight_prediction", "steps_prediction")
    }
}
