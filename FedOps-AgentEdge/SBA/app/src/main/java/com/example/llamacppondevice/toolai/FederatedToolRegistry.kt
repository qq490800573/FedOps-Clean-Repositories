package com.example.llamacppondevice.toolai

import android.content.Context
import org.json.JSONObject
import java.io.File

data class FederatedToolSpec(
    val toolId: String,
    val bundleId: String,
    val taskId: String,
    val runtime: String,
    val label: String,
    val labelTransform: String?,
    val featureInputName: String,
    val labelInputName: String,
    val predictionOutputName: String,
    val labelShape: LongArray,
    val loss: String,
    val optimizer: String,
    val learningRate: Float,
    val epochs: Int,
    val trainingModelFile: String,
    val evaluationModelFile: String?,
    val optimizerModelFile: String,
    val checkpointPath: String
)

/** Resolves federated-learning configuration from Tool Bundle manifests. */
class FederatedToolRegistry(context: Context) {
    private val appContext = context.applicationContext

    fun enabledSpecs(): List<FederatedToolSpec> = bundleIds()
        .sorted()
        .mapNotNull(::readSpec)

    fun findByTaskId(
        taskId: String
    ): FederatedToolSpec? {
        val resolvedTaskId =
            taskId.trim()

        if (
            resolvedTaskId.isBlank()
        ) {
            return null
        }

        val specs =
            enabledSpecs()

        /*
         * Keep exact matching first for existing Weight/Steps Tasks.
         * For cross-device Tasks whose concrete FedOps taskId is generated
         * per release/campaign, allow a simple '*' wildcard in task.json.
         *
         * Example:
         *   taskId = "local-dev-ecgtoolai-*"
         *
         * matches:
         *   local-dev-ecgtoolai-7ad45e
         */
        return specs.firstOrNull {
            it.taskId == resolvedTaskId
        } ?: specs.firstOrNull {
            taskIdMatches(
                pattern = it.taskId,
                actual = resolvedTaskId
            )
        }
    }

    fun findByToolId(toolId: String): FederatedToolSpec? =
        enabledSpecs().firstOrNull { it.toolId == toolId.trim() }

    fun bundleDirectory(spec: FederatedToolSpec): File =
        File(appContext.filesDir, "$INSTALLED_REGISTRY_ROOT/${spec.bundleId}").also(File::mkdirs)

    fun materializeBundle(spec: FederatedToolSpec): File {
        val directory = bundleDirectory(spec)
        val entries = listOf(
            TOOL_MANIFEST_FILE,
            TASK_MANIFEST_FILE,
            MODEL_FILE,
            SCALER_FILE
        )
        entries.forEach { relativePath ->
            val target = File(directory, relativePath)
            if (!target.exists()) {
                copyAssetTree(
                    "$ASSET_REGISTRY_ROOT/${spec.bundleId}/$relativePath",
                    target
                )
            }
        }
        return directory
    }

    private fun readSpec(bundleId: String): FederatedToolSpec? = runCatching {
        val manifest = readManifest(bundleId)
        val task = readTask(bundleId) ?: return null
        task.requireExactKeys(
            "task.json",
            "taskVersion", "enabled", "taskId", "runtime", "label", "training", "artifacts"
        )
        require(task.getInt("taskVersion") == 1) { "Unsupported taskVersion" }
        if (!task.getBoolean("enabled")) return null
        val label = task.getJSONObject("label")
        label.requireExactKeys("task.json label", "expression", "transform")
        val artifacts = task.getJSONObject("artifacts")
        val training = task.getJSONObject("training")
        training.requireExactKeys(
            "task.json training",
            "featureInput", "labelInput", "predictionOutput", "labelShape",
            "loss", "optimizer", "learningRate", "epochs"
        )
        artifacts.requireExactKeys(
            "task.json artifacts",
            "trainingModel", "evaluationModel", "optimizerModel", "checkpoint"
        )
        FederatedToolSpec(
            toolId = manifest.getJSONObject("tool").getString("id"),
            bundleId = bundleId,
            taskId = task.getString("taskId"),
            runtime = task.getString("runtime"),
            label = label.getString("expression"),
            labelTransform = label.getString("transform").takeUnless { it == "identity" },
            featureInputName = training.getString("featureInput"),
            labelInputName = training.getString("labelInput"),
            predictionOutputName = training.getString("predictionOutput"),
            labelShape = training.getJSONArray("labelShape").let { shape ->
                LongArray(shape.length()) { index -> shape.getLong(index) }
            },
            loss = training.getString("loss"),
            optimizer = training.getString("optimizer"),
            learningRate = training.getDouble("learningRate").toFloat(),
            epochs = training.getInt("epochs"),
            trainingModelFile = artifacts.getString("trainingModel"),
            evaluationModelFile = artifacts.optString("evaluationModel").takeIf(String::isNotBlank),
            optimizerModelFile = artifacts.getString("optimizerModel"),
            checkpointPath = artifacts.getString("checkpoint")
        ).also { spec ->
            require(spec.toolId.isNotBlank()) { "federatedLearning Tool ID is blank" }
            require(spec.taskId.isNotBlank()) { "federatedLearning taskId is blank" }
            require(spec.runtime == ONNX_RUNTIME_TRAINING) {
                "Unsupported federatedLearning runtime: ${spec.runtime}"
            }
            require(spec.labelShape.all { it > 0L }) { "training.labelShape must be positive" }
            require(
                spec.loss in setOf(
                    "mse",
                    "cross_entropy"
                )
            ) {
                "Unsupported federated loss: ${spec.loss}"
            }
            require(spec.optimizer in setOf("adamw", "sgd")) {
                "Unsupported federated optimizer: ${spec.optimizer}"
            }
            require(spec.learningRate.isFinite() && spec.learningRate > 0f) {
                "training.learningRate must be positive"
            }
            require(spec.epochs > 0) { "training.epochs must be positive" }
        }
    }.getOrNull()

    private fun taskIdMatches(
        pattern: String,
        actual: String
    ): Boolean {
        val normalizedPattern =
            pattern.trim()

        if (
            normalizedPattern.isBlank() ||
            '*' !in normalizedPattern
        ) {
            return false
        }

        val regex =
            normalizedPattern
                .split('*')
                .joinToString(
                    separator = ".*",
                    prefix = "^",
                    postfix = "$"
                ) { part ->
                    Regex.escape(
                        part
                    )
                }
                .toRegex(
                    RegexOption.IGNORE_CASE
                )

        return regex.matches(
            actual
        )
    }

    private fun readManifest(bundleId: String): JSONObject {
        val installed = File(
            appContext.filesDir,
            "$INSTALLED_REGISTRY_ROOT/$bundleId/$TOOL_MANIFEST_FILE"
        )
        if (installed.isFile) return JSONObject(installed.readText())
        return appContext.assets.open("$ASSET_REGISTRY_ROOT/$bundleId/$TOOL_MANIFEST_FILE")
            .bufferedReader()
            .use { JSONObject(it.readText()) }
    }

    private fun readTask(bundleId: String): JSONObject? {
        val installed = File(
            appContext.filesDir,
            "$INSTALLED_REGISTRY_ROOT/$bundleId/$TASK_MANIFEST_FILE"
        )
        if (installed.isFile) return JSONObject(installed.readText())
        if (TASK_MANIFEST_FILE !in appContext.assets.list("$ASSET_REGISTRY_ROOT/$bundleId").orEmpty()) {
            return null
        }
        return appContext.assets.open("$ASSET_REGISTRY_ROOT/$bundleId/$TASK_MANIFEST_FILE")
            .bufferedReader()
            .use { JSONObject(it.readText()) }
    }

    private fun bundleIds(): Set<String> {
        val assets = appContext.assets.list(ASSET_REGISTRY_ROOT).orEmpty().toSet()
        val installed = File(appContext.filesDir, INSTALLED_REGISTRY_ROOT)
            .listFiles { file -> file.isDirectory }
            .orEmpty()
            .map(File::getName)
            .toSet()
        return assets + installed
    }

    private fun copyAssetTree(assetPath: String, target: File) {
        val children = appContext.assets.list(assetPath).orEmpty()
        if (children.isEmpty()) {
            target.parentFile?.mkdirs()
            appContext.assets.open(assetPath).use { input ->
                target.outputStream().use(input::copyTo)
            }
        } else {
            target.mkdirs()
            children.forEach { child ->
                copyAssetTree("$assetPath/$child", File(target, child))
            }
        }
    }

    private companion object {
        const val ASSET_REGISTRY_ROOT = "mock_registry"
        const val INSTALLED_REGISTRY_ROOT = "tool_ai/mock_registry"
        const val TOOL_MANIFEST_FILE = "tool.json"
        const val TASK_MANIFEST_FILE = "task.json"
        const val MODEL_FILE = "model.onnx"
        const val SCALER_FILE = "scaler.json"
        const val ONNX_RUNTIME_TRAINING = "onnxruntime_training"
    }
}

private fun JSONObject.requireExactKeys(label: String, vararg expected: String) {
    val actual = keys().asSequence().toSet()
    val required = expected.toSet()
    require(actual == required) {
        "$label keys must be exactly ${required.sorted()}; found ${actual.sorted()}"
    }
}
