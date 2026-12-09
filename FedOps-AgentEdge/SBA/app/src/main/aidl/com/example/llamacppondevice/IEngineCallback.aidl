package com.example.llamacppondevice;

interface IEngineCallback {
    void onToken(String token);
    void onComplete(String text);
    void onStepsResult(float predSteps);
    void onWeightResult(float predWeight);
    void onRagIndexComplete(String documentName, int chunkCount);
    void onRagIndexProgress(String documentName, int currentChunk, int totalChunks);
    void onRagDocumentDeleted(String documentName);
    void onRequestWeightInput(int requestId);
    void onRequestStepsInput(int requestId);
    void onRequestHealthData(int requestId, String toolName, String paramsJson);
    void onError(int code, String message);
    void onTrainingStatus(String taskId, String status);
    void onTrainingComplete(String taskId, boolean success, String message);
    void onToolAiResult(String toolId, String resultJson);
}
