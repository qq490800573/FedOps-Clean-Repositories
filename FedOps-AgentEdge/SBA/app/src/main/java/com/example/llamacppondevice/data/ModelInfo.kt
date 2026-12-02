package com.example.llamacppondevice.data

import java.io.File

/**
 * 모델 정보 데이터 클래스
 */
data class ModelInfo(
    val id: String,                  // 고유 ID (파일명 기반)
    val name: String,                // 모델 이름
    val filePath: String,            // 저장된 파일 경로
    val fileSize: Long,              // 파일 크기 (bytes)
    val downloadedAt: Long,          // 다운로드 시각 (timestamp)
    val sourceUrl: String? = null,   // 다운로드 URL (옵션)
    val isLoaded: Boolean = false    // 현재 로드 상태
) {
    /**
     * 파일 크기를 읽기 쉬운 형식으로 변환
     */
    fun getFormattedSize(): String {
        val kb = fileSize / 1024.0
        val mb = kb / 1024.0
        val gb = mb / 1024.0

        return when {
            gb >= 1.0 -> String.format("%.2f GB", gb)
            mb >= 1.0 -> String.format("%.2f MB", mb)
            kb >= 1.0 -> String.format("%.2f KB", kb)
            else -> "$fileSize B"
        }
    }

    /**
     * 파일이 실제로 존재하는지 확인
     */
    fun exists(): Boolean {
        return File(filePath).exists()
    }
}
