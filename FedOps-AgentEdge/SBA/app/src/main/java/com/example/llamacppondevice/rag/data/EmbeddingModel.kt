 package com.example.llamacppondevice.rag.data

import com.example.llamacppondevice.rag.RagConfig

/**
 * 임베딩 모델 정보
 */
data class EmbeddingModel(
    val name: String,
    val downloadUrl: String,
    val fileName: String,
    val embeddingDimension: Int
) {
    companion object {
        val QWEN3_EMBEDDING_0_6B = EmbeddingModel(
            name = RagConfig.EMBEDDING_MODEL_NAME,
            downloadUrl = RagConfig.EMBEDDING_MODEL_URL,
            fileName = RagConfig.EMBEDDING_MODEL_FILE,
            embeddingDimension = RagConfig.EMBEDDING_DIMENSION
        )

        val ALL_MINILM_L6_V2 = QWEN3_EMBEDDING_0_6B
    }
}
