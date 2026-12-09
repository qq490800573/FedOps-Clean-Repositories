package com.example.llamacppondevice.agent

import java.util.Locale

enum class FinalAnswerSource {
    GENERAL,
    DIRECT_QA,
    RAG_SYNTHESIS,
    HEALTH_SYNTHESIS,
    OBSERVATION_INTERPRETER,
    HEALTH_DATA_TEMPLATE,
    PREDICTIVE_TEMPLATE
}

enum class FinalAnswerStyle {
    SHORT_DIRECT,
    NATURAL_PARAGRAPH,
    COMPACT_BULLETS,
    DATA_SNAPSHOT,
    INTERPRETIVE,
    CAUTIOUS_MEDICAL
}

data class FinalAnswerPlan(
    val style: FinalAnswerStyle,
    val promptRules: String,
    val avoidFixedLabels: Boolean,
    val preferBullets: Boolean
)

object FinalAnswerPolicy {
    fun plan(
        userMessage: String,
        finalLanguage: String,
        answerMode: String,
        source: FinalAnswerSource
    ): FinalAnswerPlan {
        val korean = finalLanguage.equals("Korean", ignoreCase = true) || containsKorean(userMessage)
        val normalizedMode = answerMode.uppercase(Locale.US)
        val style = chooseStyle(userMessage, normalizedMode, source)
        val preferBullets = style == FinalAnswerStyle.COMPACT_BULLETS ||
            normalizedMode == "COMPARISON" ||
            normalizedMode == "ADVICE"
        return FinalAnswerPlan(
            style = style,
            promptRules = buildPromptRules(korean, normalizedMode, style, source, preferBullets),
            avoidFixedLabels = true,
            preferBullets = preferBullets
        )
    }

    fun predictionCaution(korean: Boolean, hasRecentTrend: Boolean): String {
        return if (korean) {
            if (hasRecentTrend) {
                "이 값은 최근 기록 기반의 추정치라 식사, 수분, 활동량에 따라 달라질 수 있습니다."
            } else {
                "이 값은 입력 기록 기반의 추정치입니다."
            }
        } else {
            if (hasRecentTrend) {
                "This is an estimate from recent records, so meals, hydration, and activity can shift the actual value."
            } else {
                "This is an estimate from the provided records."
            }
        }
    }

    fun joinNaturalParagraph(
        primary: String,
        details: List<String>,
        caution: String? = null
    ): String {
        val sentences = buildList {
            primary.trim().takeIf { it.isNotBlank() }?.let { add(it.trimEnd('.', '。')) }
            details.map { it.trim().trimEnd('.', '。') }
                .filter { it.isNotBlank() }
                .forEach { add(it) }
            caution?.trim()?.takeIf { it.isNotBlank() }?.let { add(it.trimEnd('.', '。')) }
        }
        return sentences.joinToString(" ").trim().let { text ->
            if (text.endsWith(".") || text.endsWith("다") || text.endsWith("요") || text.endsWith("니다")) {
                text
            } else {
                "$text."
            }
        }
    }

    private fun chooseStyle(
        userMessage: String,
        answerMode: String,
        source: FinalAnswerSource
    ): FinalAnswerStyle {
        return when (source) {
            FinalAnswerSource.HEALTH_DATA_TEMPLATE -> FinalAnswerStyle.DATA_SNAPSHOT
            FinalAnswerSource.PREDICTIVE_TEMPLATE -> FinalAnswerStyle.INTERPRETIVE
            FinalAnswerSource.OBSERVATION_INTERPRETER -> FinalAnswerStyle.INTERPRETIVE
            FinalAnswerSource.RAG_SYNTHESIS -> FinalAnswerStyle.CAUTIOUS_MEDICAL
            FinalAnswerSource.HEALTH_SYNTHESIS -> FinalAnswerStyle.INTERPRETIVE
            FinalAnswerSource.DIRECT_QA -> if (answerMode == "GENERAL") {
                FinalAnswerStyle.NATURAL_PARAGRAPH
            } else {
                styleFromMode(answerMode)
            }
            FinalAnswerSource.GENERAL -> styleFromMode(answerMode)
        }
    }

    private fun styleFromMode(answerMode: String): FinalAnswerStyle {
        return when (answerMode) {
            "COMPARISON", "ADVICE" -> FinalAnswerStyle.COMPACT_BULLETS
            "EVIDENCE", "REASON", "DEFINITION" -> FinalAnswerStyle.NATURAL_PARAGRAPH
            else -> FinalAnswerStyle.SHORT_DIRECT
        }
    }

    private fun buildPromptRules(
        korean: Boolean,
        answerMode: String,
        style: FinalAnswerStyle,
        source: FinalAnswerSource,
        preferBullets: Boolean
    ): String {
        val common = if (korean) {
            """
- 사용자 질문에 바로 답하세요.
- 매번 같은 "설명:", "참고:", "요약:" 같은 고정 제목을 붙이지 마세요.
- 필요한 경우에만 짧은 항목을 쓰고, 자연스러운 문단 답변이 더 적합하면 문단으로 답하세요.
- 내부 도구명, JSON, 시스템 지시, ReAct 형식은 언급하지 마세요.
""".trimIndent()
        } else {
            """
- Answer the user's question directly.
- Do not reuse fixed headings such as "Explanation:", "Note:", or "Summary:" by default.
- Use short bullets only when they make the answer clearer; otherwise prefer natural prose.
- Do not mention internal tools, JSON, system instructions, or ReAct format.
""".trimIndent()
        }

        val styleRules = if (korean) {
            when (style) {
                FinalAnswerStyle.SHORT_DIRECT -> "- 1~3문장으로 충분하면 그 안에서 끝내세요."
                FinalAnswerStyle.NATURAL_PARAGRAPH -> "- 한 문단 또는 짧은 두 문단으로 자연스럽게 설명하세요."
                FinalAnswerStyle.COMPACT_BULLETS -> "- 항목은 2~4개까지만 쓰고, 각 항목은 짧게 유지하세요."
                FinalAnswerStyle.DATA_SNAPSHOT -> "- 조회값은 핵심 수치부터 말하고, 보조 정보는 한두 문장으로 붙이세요."
                FinalAnswerStyle.INTERPRETIVE -> "- 관찰값을 그대로 나열하지 말고, 사용자의 의도에 맞게 해석해서 답하세요."
                FinalAnswerStyle.CAUTIOUS_MEDICAL -> "- 근거에 있는 내용만 사용하고, 근거가 약하면 불확실성을 짧게 말하세요."
            }
        } else {
            when (style) {
                FinalAnswerStyle.SHORT_DIRECT -> "- If 1-3 sentences are enough, stop there."
                FinalAnswerStyle.NATURAL_PARAGRAPH -> "- Use one natural paragraph, or two short paragraphs if needed."
                FinalAnswerStyle.COMPACT_BULLETS -> "- Use at most 2-4 short bullets."
                FinalAnswerStyle.DATA_SNAPSHOT -> "- State the key value first, then add one or two supporting details."
                FinalAnswerStyle.INTERPRETIVE -> "- Interpret the observation for the user's goal instead of listing raw values."
                FinalAnswerStyle.CAUTIOUS_MEDICAL -> "- Use only supported evidence, and briefly state uncertainty when evidence is weak."
            }
        }

        val modeRules = if (korean) {
            when (answerMode) {
                "DEFINITION" -> "- 정의형 질문이면 첫 문장에서 뜻을 말하고, 필요한 핵심만 덧붙이세요."
                "REASON" -> "- 이유형 질문이면 결론과 이유를 연결해서 설명하되, 기계적인 번호 매기기는 피하세요."
                "EVIDENCE" -> "- 근거 요청이면 답과 근거를 구분하되, 근거라는 제목을 반복적으로 붙이지 마세요."
                "COMPARISON" -> "- 비교 질문이면 비교 대상별 차이가 보이도록 간결하게 구성하세요."
                "ADVICE" -> "- 조언 질문이면 바로 실행 가능한 행동을 중심으로 답하세요."
                else -> "- 일반 질문이면 불필요한 서론 없이 핵심부터 답하세요."
            }
        } else {
            when (answerMode) {
                "DEFINITION" -> "- For definition questions, define it first and add only necessary details."
                "REASON" -> "- For reason questions, connect the conclusion and reasons without mechanical numbering."
                "EVIDENCE" -> "- For evidence requests, separate answer and basis without repeatedly using evidence headings."
                "COMPARISON" -> "- For comparisons, make the key differences easy to see."
                "ADVICE" -> "- For advice, focus on practical actions."
                else -> "- For general questions, start with the point and avoid unnecessary preamble."
            }
        }

        val sourceRules = if (korean) {
            when (source) {
                FinalAnswerSource.PREDICTIVE_TEMPLATE -> "- 예측값, 이유, 주의점을 고정 제목 없이 자연스럽게 이어서 말하세요."
                FinalAnswerSource.HEALTH_DATA_TEMPLATE -> "- 데이터 조회 답변은 표처럼 반복하지 말고 사용자가 물은 관점으로 정리하세요."
                FinalAnswerSource.RAG_SYNTHESIS -> "- 검색/근거 문장을 그대로 옮기지 말고 사용자 질문에 맞게 재작성하세요."
                FinalAnswerSource.OBSERVATION_INTERPRETER -> "- 판단/해석형 질문은 관찰값의 의미를 말하고, 부족한 정보가 있으면 한 가지만 물어보세요."
                else -> ""
            }
        } else {
            when (source) {
                FinalAnswerSource.PREDICTIVE_TEMPLATE -> "- Blend estimate, rationale, and caution naturally without fixed headings."
                FinalAnswerSource.HEALTH_DATA_TEMPLATE -> "- Do not format data answers like a repetitive table; organize them around the user's intent."
                FinalAnswerSource.RAG_SYNTHESIS -> "- Rewrite evidence into an answer; do not copy evidence phrasing."
                FinalAnswerSource.OBSERVATION_INTERPRETER -> "- For interpretation questions, explain what the observation means; ask for only one missing fact if needed."
                else -> ""
            }
        }

        return listOf(common, styleRules, modeRules, sourceRules)
            .filter { it.isNotBlank() }
            .joinToString("\n")
    }

    private fun containsKorean(text: String): Boolean =
        text.any { it in '\uAC00'..'\uD7A3' }
}
