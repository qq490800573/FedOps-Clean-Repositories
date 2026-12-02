package com.example.llamacppondevice.rag.data

data class SearchResult(
    val chunk: PackChunk,
    val similarity: Float,
    val citationInfo: CitationInfo? = null,
)
