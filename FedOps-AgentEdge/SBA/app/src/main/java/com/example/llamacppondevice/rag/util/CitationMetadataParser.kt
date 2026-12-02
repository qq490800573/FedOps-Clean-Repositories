package com.example.llamacppondevice.rag.util

import com.example.llamacppondevice.rag.data.CitationInfo
import org.json.JSONObject

object CitationMetadataParser {

    data class ParseResult(
        val groupKey: String?,
        val citationInfo: CitationInfo?,
        val retrievalText: String?,
        val evidenceText: String?,
        val displayBodyText: String?,
    )

    fun parse(
        source: String,
        chunkId: String,
        metaJson: String?,
    ): ParseResult {
        val obj = metaJson
            ?.takeIf { it.isNotBlank() }
            ?.let {
                runCatching { JSONObject(it) }.getOrNull()
            }

        val normalizedSource = source.trim().lowercase()
        val displayTitle = firstNonBlank(
            obj,
            "display_title"
        )
        val citationLabel = firstNonBlank(
            obj,
            "citation_label"
        )
        val retrievalText = firstNonBlank(
            obj,
            "retrieval_text"
        )
        val evidenceText = firstNonBlank(
            obj,
            "evidence_text"
        )
        val title = firstNonBlank(
            obj,
            "title", "document_title", "doc_title", "article_title", "paper_title",
            "guideline_title", "documentName", "name"
        )
        val displayDocId = firstNonBlank(
            obj,
            "doc_id", "docId", "document_id", "documentId", "pmid", "PMID"
        )
        val section = firstNonBlank(
            obj,
            "section", "section_title", "chapter", "heading", "subtitle", "category"
        )
        val qaId = firstNonBlank(
            obj,
            "qa_id", "qid", "question_id", "questionId", "qaId"
        )
        val year = firstInt(
            obj,
            "year", "publication_year", "pub_year", "published_year"
        )
        val pageStart = firstInt(
            obj,
            "page_start", "pageStart", "start_page", "startPage"
        )
        val pageEnd = firstInt(
            obj,
            "page_end", "pageEnd", "end_page", "endPage"
        )

        val internalGroupId = firstNonBlank(
            obj,
            "id", "source_id", "guid", "uuid", "group_id", "chunk_group"
        )

        val citationInfo = when (normalizedSource) {
            "mfds", "nutrition", "national_health_checkup" -> {
                val label = citationLabel ?: displayTitle ?: title ?: displayDocId ?: source
                val sub = joinNonBlank(
                    section,
                    displayDocId?.takeUnless { it == label },
                    year?.toString(),
                    pageRange(pageStart, pageEnd)
                )
                CitationInfo(
                    source = source,
                    chunkId = chunkId,
                    title = title,
                    docId = displayDocId,
                    section = section,
                    qaId = qaId,
                    year = year,
                    pageStart = pageStart,
                    pageEnd = pageEnd,
                    displayLabel = label,
                    displaySubLabel = sub,
                )
            }

            "pubmedqa" -> {
                val pmid = displayDocId
                val label = citationLabel ?: displayTitle ?: title ?: pmid?.let { "PMID $it" } ?: source
                val sub = joinNonBlank(
                    if (title != null) pmid?.let { "PMID $it" } else null,
                    year?.toString(),
                    section
                )
                CitationInfo(
                    source = source,
                    chunkId = chunkId,
                    title = title,
                    docId = displayDocId,
                    section = section,
                    qaId = qaId,
                    year = year,
                    pageStart = pageStart,
                    pageEnd = pageEnd,
                    displayLabel = label,
                    displaySubLabel = sub,
                )
            }

            "aihub" -> {
                val label = citationLabel ?: displayTitle ?: qaId?.let { "AIHub QA #$it" }
                ?: "AIHub QA ${compactChunkId(chunkId)}"
                val sub = joinNonBlank(
                    title,
                    section,
                    qaId?.let { "QA $it" } ?: null
                )
                CitationInfo(
                    source = source,
                    chunkId = chunkId,
                    title = title,
                    docId = displayDocId,
                    section = section,
                    qaId = qaId,
                    year = year,
                    pageStart = pageStart,
                    pageEnd = pageEnd,
                    displayLabel = label,
                    displaySubLabel = sub,
                )
            }

            else -> {
                val label = citationLabel ?: displayTitle ?: title ?: displayDocId ?: source
                val sub = joinNonBlank(
                    section,
                    qaId?.let { "QA $it" },
                    year?.toString(),
                    if (title == null && displayDocId == null) compactChunkId(chunkId) else null
                )
                CitationInfo(
                    source = source,
                    chunkId = chunkId,
                    title = title,
                    docId = displayDocId,
                    section = section,
                    qaId = qaId,
                    year = year,
                    pageStart = pageStart,
                    pageEnd = pageEnd,
                    displayLabel = label,
                    displaySubLabel = sub,
                )
            }
        }

        val groupKey = qaId
            ?: displayDocId
            ?: internalGroupId
            ?: fallbackGroupKey(chunkId)

        return ParseResult(
            groupKey = groupKey,
            citationInfo = citationInfo,
            retrievalText = retrievalText,
            evidenceText = evidenceText,
            displayBodyText = evidenceText ?: retrievalText
        )
    }

    private fun firstNonBlank(obj: JSONObject?, vararg keys: String): String? {
        if (obj == null) return null
        for (key in keys) {
            if (!obj.has(key)) continue
            val value = obj.optString(key, "").trim()
            if (value.isNotEmpty() && !value.equals("null", ignoreCase = true)) {
                return value
            }
        }
        return null
    }

    private fun firstInt(obj: JSONObject?, vararg keys: String): Int? {
        if (obj == null) return null
        for (key in keys) {
            if (!obj.has(key)) continue
            val any = obj.opt(key) ?: continue
            val value = when (any) {
                is Number -> any.toInt()
                is String -> any.trim().toIntOrNull()
                else -> null
            }
            if (value != null) return value
        }
        return null
    }

    private fun joinNonBlank(vararg values: String?): String? {
        val items = values.mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }
        return items.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    private fun pageRange(start: Int?, end: Int?): String? {
        return when {
            start != null && end != null && start == end -> "p. $start"
            start != null && end != null -> "pp. $start-$end"
            start != null -> "p. $start"
            else -> null
        }
    }

    private fun compactChunkId(chunkId: String): String {
        return chunkId.takeLast(24)
    }

    private fun fallbackGroupKey(chunkId: String): String? {
        val parts = chunkId.split(":")
        return if (parts.size >= 2) "${parts[0]}:${parts[1]}" else null
    }
}
