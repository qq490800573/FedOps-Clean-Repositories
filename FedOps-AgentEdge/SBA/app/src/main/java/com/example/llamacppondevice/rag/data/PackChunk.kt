package com.example.llamacppondevice.rag.data

/**
 * A single chunk row from the seed RAG SQLite pack.
 *
 * Matches columns in `document_chunks` table.
 */
data class PackChunk(
    val chunkId: String,
    val source: String,
    val text: String,
    val metaJson: String? = null,
    val createdAt: Long? = null,
)
