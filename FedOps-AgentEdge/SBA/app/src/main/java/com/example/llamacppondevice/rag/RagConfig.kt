package com.example.llamacppondevice.rag

object RagConfig {
    const val CHUNK_TOKEN_SIZE = 384
    const val CHUNK_OVERLAP = 96

    const val DEFAULT_TOP_K = 3
    const val PROMPT_MAX_CHARS = 800

    const val EMBEDDING_MODEL_NAME = "Qwen3-Embedding-0.6B"
    const val EMBEDDING_MODEL_ID = "Qwen/Qwen3-Embedding-0.6B"
    const val EMBEDDING_MODEL_URL =
        "https://huggingface.co/Qwen/Qwen3-Embedding-0.6B-GGUF/resolve/main/Qwen3-Embedding-0.6B-Q8_0.gguf"
    const val EMBEDDING_MODEL_FILE = "qwen3-embedding-0.6b-q8_0.gguf"
    const val EMBEDDING_DIMENSION = 384

    const val EMBEDDING_MIN_FILE_SIZE_BYTES = 400_000_000L
    const val EMBEDDING_DIM = EMBEDDING_DIMENSION
    const val MIN_MODEL_BYTES = EMBEDDING_MIN_FILE_SIZE_BYTES
}
