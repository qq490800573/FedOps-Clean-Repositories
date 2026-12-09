package com.example.llamacppondevice;

interface IToolAiRegistryCallback {
    void onProgress(
        String toolId,
        String version,
        String stage,
        int progress,
        String message
    );
    void onComplete(
        String toolId,
        String version,
        boolean success,
        String message
    );
}
