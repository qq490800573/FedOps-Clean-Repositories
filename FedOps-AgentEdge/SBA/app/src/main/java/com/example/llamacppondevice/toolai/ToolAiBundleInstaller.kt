package com.example.llamacppondevice.toolai

import android.content.Context
import org.json.JSONObject
import java.io.File

internal class ToolAiBundleInstaller(
    context: Context,
    private val assetRegistryRoot: String
) {
    private val appContext = context.applicationContext
    private val installRoot = File(appContext.filesDir, "tool_ai/mock_registry")
    private val stagingRoot = File(appContext.filesDir, "tool_ai/.installing")
    private val validator = ToolAiBundleValidator()

    @Synchronized
    fun install(
        bundleId: String,
        expectedToolId: String,
        parameterFileName: String?,
        onProgress: (String, Int, String) -> Unit
    ) {
        var staging: File? = null
        try {
            onProgress("PREPARING", 10, "설치 공간 준비 중")
            installRoot.mkdirs()
            stagingRoot.mkdirs()
            stagingRoot.listFiles().orEmpty().forEach { it.deleteRecursively() }

            val target = File(installRoot, bundleId)
            staging = File(stagingRoot, "$bundleId-${System.nanoTime()}")
            if (target.isDirectory) target.copyRecursively(staging, overwrite = true)
            else staging.mkdirs()

            onProgress("COPYING", 35, "Tool Bundle 복사 중")
            copyAsset(bundleId, TOOL_MANIFEST_FILE, File(staging, TOOL_MANIFEST_FILE))
            copyOptionalTask(bundleId, staging)
            copyAsset(bundleId, SCALER_FILE, File(staging, SCALER_FILE))
            copyAsset(bundleId, BASE_MODEL_FILE, File(staging, BASE_MODEL_FILE))
            parameterFileName?.let { copyAsset(bundleId, it, File(staging, it)) }

            onProgress("VALIDATING", 70, "Tool Bundle 확인 중")
            validator.validate(staging, expectedToolId, parameterFileName)

            onProgress("INSTALLING", 90, "Tool Bundle 적용 중")
            commit(staging, target)
            staging = null
            onProgress("COMPLETE", 100, "Tool AI 설치 완료")
        } finally {
            staging?.takeIf(File::exists)?.deleteRecursively()
        }
    }

    @Synchronized
    fun delete(toolId: String) {
        val directory = installRoot.listFiles { file -> file.isDirectory }
            .orEmpty()
            .firstOrNull { directory ->
                runCatching {
                    JSONObject(File(directory, TOOL_MANIFEST_FILE).readText())
                        .getJSONObject("tool")
                        .getString("id") == toolId
                }.getOrDefault(false)
            }
            ?: throw IllegalArgumentException("설치된 Tool을 찾을 수 없습니다: $toolId")
        require(directory.deleteRecursively()) { "Tool 파일을 삭제하지 못했습니다" }
    }

    private fun copyOptionalTask(bundleId: String, staging: File) {
        val target = File(staging, TASK_MANIFEST_FILE)
        if (TASK_MANIFEST_FILE in assetFiles(bundleId)) copyAsset(bundleId, TASK_MANIFEST_FILE, target)
        else if (target.exists()) target.delete()
    }

    private fun copyAsset(bundleId: String, fileName: String, target: File) {
        target.parentFile?.mkdirs()
        appContext.assets.open("$assetRegistryRoot/$bundleId/$fileName").use { input ->
            target.outputStream().use(input::copyTo)
        }
    }

    private fun assetFiles(bundleId: String): Set<String> =
        appContext.assets.list("$assetRegistryRoot/$bundleId").orEmpty().toSet()

    private fun commit(staging: File, target: File) {
        val backup = File(target.parentFile, "${target.name}.backup-${System.nanoTime()}")
        val hadTarget = target.exists()
        if (hadTarget) require(target.renameTo(backup)) { "기존 Tool 백업 생성 실패" }
        if (!staging.renameTo(target)) {
            if (hadTarget) backup.renameTo(target)
            throw IllegalStateException("Tool Bundle 적용 실패")
        }
        if (backup.exists()) backup.deleteRecursively()
    }

    private companion object {
        const val TOOL_MANIFEST_FILE = "tool.json"
        const val TASK_MANIFEST_FILE = "task.json"
        const val BASE_MODEL_FILE = "model.onnx"
        const val SCALER_FILE = "scaler.json"
    }
}
