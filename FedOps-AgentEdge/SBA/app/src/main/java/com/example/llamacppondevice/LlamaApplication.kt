package com.example.llamacppondevice

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.llamacppondevice.data.DownloadState
import com.example.llamacppondevice.rag.manager.EmbeddingManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class LlamaApplication : Application() {

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    companion object {
        private const val TAG = "LlamaApplication"
        private const val CHANNEL_ID = "embedding_download"
        private const val NOTIFICATION_ID = 1001
    }

    override fun onCreate() {
        super.onCreate()

        Log.i(TAG, "Application started")

        // 알림 채널 생성 (Android 8.0+)
        createNotificationChannel()

        // 임베딩 모델 자동 다운로드는 MainViewModel에서 처리
        // (UI와 연동하기 위함)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            Log.w(TAG, "onTrimMemory(level=$level): request unload all embedding models")
            EmbeddingManager.requestUnloadAll("onTrimMemory:$level")
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        Log.w(TAG, "onLowMemory: request unload all embedding models")
        EmbeddingManager.requestUnloadAll("onLowMemory")
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val name = "임베딩 모델 다운로드"
            val descriptionText = "RAG 기능을 위한 임베딩 모델 다운로드 상태"
            val importance = NotificationManager.IMPORTANCE_LOW
            val channel = NotificationChannel(CHANNEL_ID, name, importance).apply {
                description = descriptionText
            }

            val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun downloadEmbeddingModelIfNeeded() {
        applicationScope.launch(Dispatchers.IO) {
            val embeddingManager = EmbeddingManager.getShared(this@LlamaApplication)

            if (!embeddingManager.isModelDownloaded()) {
                Log.i(TAG, "Embedding model not found, starting download...")

                embeddingManager.downloadEmbeddingModel()
                    .collect { state ->
                        when (state) {
                            is DownloadState.Downloading -> {
                                val progressPercent = (state.progress * 100).toInt()
                                Log.d(TAG, "Downloading embedding model: $progressPercent%")
                                showDownloadNotification(
                                    progress = progressPercent,
                                    message = "임베딩 모델 다운로드 중... $progressPercent%"
                                )
                            }

                            is DownloadState.Success -> {
                                Log.i(TAG, "Embedding model downloaded successfully")
                                showCompletionNotification("임베딩 모델 다운로드 완료")

                                // 모델 로드
                                val loaded = embeddingManager.loadModel()
                                if (loaded) {
                                    Log.i(TAG, "Embedding model loaded successfully")
                                } else {
                                    Log.e(TAG, "Failed to load embedding model")
                                }
                            }

                            is DownloadState.Failed -> {
                                Log.e(TAG, "Failed to download embedding model: ${state.error}")
                                showCompletionNotification("임베딩 모델 다운로드 실패: ${state.error}")
                            }

                            else -> {
                                // Idle, Preparing, Cancelled states - do nothing or log
                            }
                        }
                    }
            } else {
                Log.i(TAG, "Embedding model already exists, loading...")

                // 모델이 이미 있으면 로드만 수행
                val loaded = embeddingManager.loadModel()
                if (loaded) {
                    Log.i(TAG, "Embedding model loaded successfully")
                } else {
                    Log.e(TAG, "Failed to load embedding model")
                }
            }
        }
    }

    private fun showDownloadNotification(progress: Int, message: String) {
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("임베딩 모델 다운로드")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setProgress(100, progress, false)
            .setOngoing(true)  // 사용자가 스와이프로 제거할 수 없음
            .build()

        notificationManager.notify(NOTIFICATION_ID, notification)
    }

    private fun showCompletionNotification(message: String) {
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("임베딩 모델")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setAutoCancel(true)
            .build()

        notificationManager.notify(NOTIFICATION_ID, notification)
    }
}
