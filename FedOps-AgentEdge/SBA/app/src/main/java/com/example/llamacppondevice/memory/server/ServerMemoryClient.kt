package com.example.llamacppondevice.memory.server

import android.util.Log

interface ServerMemoryClient {
    // ✅ 변경: 서버에 "프로필 업데이트 후보"만 업로드 (원문 대화 업로드 금지)
    suspend fun uploadTurn(text: String): Boolean

    // ✅ 변경: 서버에서 "프로필(KV)"만 조회해 prompt augment block으로 반환
    // query는 호환성 유지를 위해 시그니처 유지(서버는 queryEmbedding 사용 안 함)
    suspend fun buildServerAugmentBlock(query: String, topK: Int = 3): String

    suspend fun fetchSnapshot(query: String = "", topK: Int = 10): ServerMemorySnapshot
    suspend fun clearAll(): Boolean
}

data class ServerMemoryHit(
    val memoryId: String,
    val type: String,
    val text: String,
    val tags: List<String>,
    val tsMs: Long,
    val score: Double
)

data class ServerMemorySnapshot(
    val summary: String?,
    val profile: String?,
    val hits: List<ServerMemoryHit>
)

class NoopServerMemoryClient : ServerMemoryClient {
    override suspend fun uploadTurn(text: String): Boolean {
        Log.i("ServerMemory", "NoopServerMemoryClient.uploadTurn called (textLen=${text.length})")
        return false
    }

    override suspend fun buildServerAugmentBlock(query: String, topK: Int): String {
        Log.i("ServerMemory", "NoopServerMemoryClient.buildServerAugmentBlock called (queryLen=${query.length}, topK=$topK)")
        return ""
    }

    override suspend fun fetchSnapshot(query: String, topK: Int): ServerMemorySnapshot {
        return ServerMemorySnapshot(summary = null, profile = null, hits = emptyList())
    }

    override suspend fun clearAll(): Boolean = false
}
