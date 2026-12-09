package com.example.llamacppondevice.rag.data

data class CitationInfo(
    val source: String,
    val chunkId: String,
    val title: String? = null,
    val docId: String? = null,
    val section: String? = null,
    val qaId: String? = null,
    val year: Int? = null,
    val pageStart: Int? = null,
    val pageEnd: Int? = null,
    val displayLabel: String? = null,
    val displaySubLabel: String? = null,
)
