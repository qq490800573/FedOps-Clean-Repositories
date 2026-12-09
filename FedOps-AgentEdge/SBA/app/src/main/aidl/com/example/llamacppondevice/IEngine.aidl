package com.example.llamacppondevice;

import com.example.llamacppondevice.IEngineCallback;
import com.example.llamacppondevice.IEngineLogCallback;
import com.example.llamacppondevice.IToolAiRegistryCallback;

interface IEngine {
    boolean isRunning();
    void start();
    void stop();
    void registerEngineLogCallback(IEngineLogCallback cb);
    void unregisterEngineLogCallback(IEngineLogCallback cb);
    void askAsync(String q, IEngineCallback cb);
    void stopGeneration();
    boolean isGenerating();
    String getCompatibilityVersion();
    boolean setRuntimeConfigJson(String json);
    String getRuntimeConfigJson();
    void setAgentMode(boolean enabled);
    void setReActLogEnabled(boolean enabled);
    void setLocalMemoryEnabled(boolean enabled);
    void setServerMemoryEnabled(boolean enabled);
    String getLocalMemorySnapshot(int limit);
    String getServerMemorySnapshot(String query, int topK);
    boolean clearConversation();
    boolean clearLocalMemory();
    boolean clearServerMemory();

    // 걸음수 예측
    void predictNextSteps(in float[] stepsWindow, int startHour, int startDow, IEngineCallback cb);

    // 체중 예측
    void predictNextWeight(in float[] dates, in float[] weights, in float[] bmis, IEngineCallback cb);

    // Tool AI 모델 관리
    String getToolAiModelStateJson();
    boolean selectToolAiModel(String modelId);
    String getFederatedGlobalModelCatalogJson(String taskId);
    boolean downloadFederatedGlobalModel(String taskId, String fileName);
    boolean deleteFederatedGlobalModel(String modelId);

    // 모델 관리
    boolean isModelDownloaded();
    boolean isModelLoaded();
    boolean isModelLoading();
    int getModelLoadingProgress();
    String getModelLoadStateJson();
    String getModelStorageStateJson();
    String getModelBackupStateJson(String treeUriString);
    boolean backupModelArtifactsToUri(String treeUriString, String artifactType);
    boolean restoreModelArtifactsFromUri(String treeUriString, String artifactType);
    boolean isModelBackupTaskRunning();
    int getModelBackupTaskProgress();
    String getModelBackupTaskStatus();
    boolean refreshModels();
    boolean isEmbeddingModelDownloaded();
    boolean downloadDefaultModel();
    boolean downloadEmbeddingModel();
    boolean deleteDefaultModel();
    boolean deleteEmbeddingModel();
    boolean isModelDownloading();
    int getModelDownloadProgress();
    boolean isEmbeddingDownloading();
    int getEmbeddingDownloadProgress();
    long getModelFileSize();
    long getEmbeddingModelFileSize();
    void provideHealthData(int requestId, String payloadJson);
    void provideWeightInput(int requestId, in float[] dates, in float[] weights, in float[] bmis);
    void provideStepsInput(int requestId, in float[] stepsWindow, int startHour, int startDow);

    // RAG 관리
    void setRagEnabled(boolean enabled);
    void indexRagDocument(String uriString, IEngineCallback cb);
    void deleteRagDocument(String documentName, IEngineCallback cb);
    String[] getRagDocumentNames();

    // Agent prompt management
    String getAgentPromptConfigJson();
    boolean setAgentPromptConfigJson(String json);
    void resetAgentPromptConfig();

    void startWeightTraining(String taskId, String payloadUri, IEngineCallback cb);

    // Local ECG dataset validation / training entry
    void startEcgTraining(String taskId, String payloadUri, IEngineCallback cb);

    void startWeightFederatedTraining(
        String localTaskId,
        String fedopsTaskId,
        String serverUrl,
        String payloadUri,
        IEngineCallback cb
    );

    void startStepsFederatedTraining(
        String localTaskId,
        String fedopsTaskId,
        String serverUrl,
        String payloadUri,
        IEngineCallback cb
    );

    void startToolFederatedTraining(
        String toolId,
        String localTaskId,
        String serverUrl,
        String payloadUri,
        IEngineCallback cb
    );

    String getToolAiCatalogJson();
    boolean setToolAiEnabled(String toolId, boolean enabled);
    boolean selectToolAiModelForTool(String toolId, String modelId);
    String getToolAiRegistryCatalogJson();
    boolean installToolAiFromRegistry(String toolId, String version);
    void installToolAiFromRegistryAsync(
        String toolId,
        String version,
        IToolAiRegistryCallback cb
    );
    boolean deleteInstalledToolAi(String toolId);
    void runToolAi(String toolId, String inputJson, IEngineCallback cb);
}
