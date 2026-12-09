package com.example.llamacppondevice.data

/**
 * 다운로드 상태를 나타내는 sealed class
 */
sealed class DownloadState {
    object Idle : DownloadState()
    object Preparing : DownloadState()
    data class Downloading(
        val progress: Float,           // 0.0 ~ 1.0
        val downloadedBytes: Long,
        val totalBytes: Long,
        val speedBytesPerSec: Long = 0
    ) : DownloadState()
    data class Success(val modelInfo: ModelInfo) : DownloadState()
    data class Failed(val error: String) : DownloadState()
    object Cancelled : DownloadState()
}
