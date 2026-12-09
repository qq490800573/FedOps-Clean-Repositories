package com.example.llamacppondevice.manager

import android.content.Context
import android.content.SharedPreferences
import com.example.llamacppondevice.data.ModelInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 모델 스토리지 및 메타데이터 관리
 * AIDL 서비스로 쉽게 전환 가능하도록 인터페이스 기반 설계
 */
class ModelStorageManager(private val context: Context) {

    companion object {
        private const val PREFS_NAME = "model_storage"
        private const val KEY_MODELS = "models"
        private const val KEY_CURRENT_MODEL = "current_model"
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val persistenceManager = ModelPersistenceManager(context)

    private val _models = MutableStateFlow<List<ModelInfo>>(emptyList())
    val models: StateFlow<List<ModelInfo>> = _models.asStateFlow()

    private val _currentModel = MutableStateFlow<ModelInfo?>(null)
    val currentModel: StateFlow<ModelInfo?> = _currentModel.asStateFlow()

    init {
        loadModelsFromPrefs()
        loadCurrentModelFromPrefs()
    }

    /**
     * 모델 추가
     */
    suspend fun addModel(modelInfo: ModelInfo) {
        withContext(Dispatchers.IO) {
            val currentList = _models.value.toMutableList()

            // 중복 체크 (같은 파일 경로)
            val existingIndex = currentList.indexOfFirst { it.filePath == modelInfo.filePath }
            if (existingIndex != -1) {
                currentList[existingIndex] = modelInfo
            } else {
                currentList.add(modelInfo)
            }

            _models.value = currentList
            saveModelsToPrefs(currentList)
        }
    }

    /**
     * 모델 삭제
     */
    suspend fun deleteModel(modelId: String): Boolean {
        return withContext(Dispatchers.IO) {
            val currentList = _models.value.toMutableList()
            val modelToDelete = currentList.find { it.id == modelId } ?: return@withContext false

            // 파일 삭제
            val file = File(modelToDelete.filePath)
            val fileDeleted = if (file.exists()) {
                file.delete()
            } else {
                true // 파일이 이미 없으면 성공으로 간주
            }
            val backupDeleted = persistenceManager.deleteLlmBackup(file.name)

            if (fileDeleted && backupDeleted) {
                currentList.removeIf { it.id == modelId }
                _models.value = currentList
                saveModelsToPrefs(currentList)

                // 현재 로드된 모델이 삭제된 경우
                if (_currentModel.value?.id == modelId) {
                    _currentModel.value = null
                    saveCurrentModelToPrefs(null)
                }
            }

            fileDeleted && backupDeleted
        }
    }

    /**
     * 현재 모델 설정
     */
    suspend fun setCurrentModel(modelId: String?) {
        withContext(Dispatchers.IO) {
            val model = if (modelId != null) {
                _models.value.find { it.id == modelId }
            } else {
                null
            }

            // 모든 모델의 isLoaded를 false로 변경
            val updatedList = _models.value.map { it.copy(isLoaded = false) }

            // 선택된 모델만 isLoaded = true
            val finalList = if (model != null) {
                updatedList.map {
                    if (it.id == modelId) it.copy(isLoaded = true) else it
                }
            } else {
                updatedList
            }

            _models.value = finalList
            _currentModel.value = model?.copy(isLoaded = true)

            saveModelsToPrefs(finalList)
            saveCurrentModelToPrefs(model?.copy(isLoaded = true))
        }
    }

    /**
     * 모델 ID로 모델 가져오기
     */
    fun getModelById(modelId: String): ModelInfo? {
        return _models.value.find { it.id == modelId }
    }

    /**
     * 모든 모델 새로고침 (파일 시스템과 동기화)
     */
    suspend fun refreshModels() {
        withContext(Dispatchers.IO) {
            val currentList = _models.value.toMutableList()
            val validModels = currentList.filter { it.exists() }

            if (validModels.size != currentList.size) {
                _models.value = validModels
                saveModelsToPrefs(validModels)

                // 현재 모델이 삭제되었는지 확인
                _currentModel.value?.let { current ->
                    if (!current.exists()) {
                        _currentModel.value = null
                        saveCurrentModelToPrefs(null)
                    }
                }
            }
        }
    }

    /**
     * 파일 시스템을 스캔해 모델 목록 복구
     */
    suspend fun scanModelsFromDisk() {
        withContext(Dispatchers.IO) {
            val modelsDir = File(context.filesDir, "models")
            persistenceManager.restoreLlmModelsInto(modelsDir)
            if (!modelsDir.exists()) {
                return@withContext
            }
            val modelFiles = modelsDir.listFiles()
                ?.filter { it.isFile && it.extension.lowercase() == "gguf" }
                .orEmpty()
            if (modelFiles.isEmpty()) {
                return@withContext
            }

            val currentList = _models.value.toMutableList()
            val knownPaths = currentList.map { it.filePath }.toMutableSet()
            var updated = false

            modelFiles.forEach { file ->
                if (knownPaths.contains(file.absolutePath)) {
                    return@forEach
                }
                currentList.add(modelInfoFromFile(file))
                knownPaths.add(file.absolutePath)
                updated = true
            }

            if (updated) {
                _models.value = currentList
                saveModelsToPrefs(currentList)
            }
        }
    }

    fun getModelStorageStateJson(embeddingFile: File): String {
        val llmFiles = _models.value
            .map { File(it.filePath) }
            .filter { it.exists() && it.isFile && it.extension.lowercase() == "gguf" }
        return persistenceManager.buildStorageStateJson(llmFiles, embeddingFile).toString()
    }

    /**
     * SharedPreferences에서 모델 목록 로드
     */
    private fun loadModelsFromPrefs() {
        try {
            val jsonString = prefs.getString(KEY_MODELS, null) ?: return
            val jsonArray = JSONArray(jsonString)
            val modelList = mutableListOf<ModelInfo>()

            for (i in 0 until jsonArray.length()) {
                val jsonObject = jsonArray.getJSONObject(i)
                val modelInfo = jsonToModelInfo(jsonObject)
                if (modelInfo.exists()) {
                    modelList.add(modelInfo)
                }
            }

            _models.value = modelList
        } catch (e: Exception) {
            e.printStackTrace()
            _models.value = emptyList()
        }
    }

    /**
     * SharedPreferences에 모델 목록 저장
     */
    private fun saveModelsToPrefs(models: List<ModelInfo>) {
        try {
            val jsonArray = JSONArray()
            models.forEach { model ->
                jsonArray.put(modelInfoToJson(model))
            }
            prefs.edit().putString(KEY_MODELS, jsonArray.toString()).apply()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    /**
     * SharedPreferences에서 현재 모델 로드
     */
    private fun loadCurrentModelFromPrefs() {
        try {
            val jsonString = prefs.getString(KEY_CURRENT_MODEL, null) ?: return
            val jsonObject = JSONObject(jsonString)
            val modelInfo = jsonToModelInfo(jsonObject)
            if (modelInfo.exists()) {
                _currentModel.value = modelInfo
            }
        } catch (e: Exception) {
            e.printStackTrace()
            _currentModel.value = null
        }
    }

    /**
     * SharedPreferences에 현재 모델 저장
     */
    private fun saveCurrentModelToPrefs(model: ModelInfo?) {
        try {
            if (model == null) {
                prefs.edit().remove(KEY_CURRENT_MODEL).apply()
            } else {
                val jsonObject = modelInfoToJson(model)
                prefs.edit().putString(KEY_CURRENT_MODEL, jsonObject.toString()).apply()
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun modelInfoFromFile(file: File): ModelInfo {
        return ModelInfo(
            id = file.name,
            name = file.name,
            filePath = file.absolutePath,
            fileSize = file.length(),
            downloadedAt = file.lastModified(),
            sourceUrl = ""
        )
    }

    /**
     * ModelInfo를 JSON으로 변환
     */
    private fun modelInfoToJson(model: ModelInfo): JSONObject {
        return JSONObject().apply {
            put("id", model.id)
            put("name", model.name)
            put("filePath", model.filePath)
            put("fileSize", model.fileSize)
            put("downloadedAt", model.downloadedAt)
            put("sourceUrl", model.sourceUrl ?: "")
            put("isLoaded", model.isLoaded)
        }
    }

    /**
     * JSON을 ModelInfo로 변환
     */
    private fun jsonToModelInfo(json: JSONObject): ModelInfo {
        return ModelInfo(
            id = json.getString("id"),
            name = json.getString("name"),
            filePath = json.getString("filePath"),
            fileSize = json.getLong("fileSize"),
            downloadedAt = json.getLong("downloadedAt"),
            sourceUrl = json.optString("sourceUrl").takeIf { it.isNotEmpty() },
            isLoaded = json.optBoolean("isLoaded", false)
        )
    }
}
