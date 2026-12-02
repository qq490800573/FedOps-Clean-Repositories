package com.example.llamacppondevice.rag.manager

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.util.Log
import com.example.llamacppondevice.data.DownloadState
import com.example.llamacppondevice.rag.RagConfig
import com.example.llamacppondevice.rag.data.CitationInfo
import com.example.llamacppondevice.rag.data.DocumentChunk
import com.example.llamacppondevice.rag.data.PackChunk
import com.example.llamacppondevice.rag.data.RagDatabase
import com.example.llamacppondevice.rag.data.SearchResult
import com.example.llamacppondevice.rag.seed.SeedRagLoader
import com.example.llamacppondevice.rag.util.CitationMetadataParser
import com.example.llamacppondevice.rag.util.VectorSimilarity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.PriorityQueue
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

class RagManager(context: Context) {

    private val appContext: Context = context.applicationContext
    private val embeddingManager = EmbeddingManager.getShared(appContext)
    private val seedPackLoader = SeedRagLoader(appContext)
    private val userDatabase = RagDatabase.getUserDatabase(appContext)
    private val userChunkDao = userDatabase.chunkDao()
    private val documentProcessor = DocumentProcessor(appContext, embeddingManager)

    private val seedScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _isRagEnabled = MutableStateFlow(false)
    val isRagEnabled: StateFlow<Boolean> = _isRagEnabled.asStateFlow()

    private val _isIndexing = MutableStateFlow(false)
    val isIndexing: StateFlow<Boolean> = _isIndexing.asStateFlow()

    companion object {
        private const val TAG = "RagManager"

        private const val LOG_RAG_SUMMARY = true
        private const val LOG_RAG_VERBOSE = false
        private const val LOG_REL_RANKS = false
        private const val LOG_ENTITY_ANCHOR = false
        private const val LOG_FALSE_PASS_DIAG = false
        private const val LOG_TOP_CHUNKS = true
        private const val LOG_PREF_DETAIL = true
        private const val DIAG = LOG_RAG_SUMMARY || LOG_RAG_VERBOSE || LOG_REL_RANKS ||
            LOG_ENTITY_ANCHOR || LOG_FALSE_PASS_DIAG || LOG_TOP_CHUNKS || LOG_PREF_DETAIL

        // ======================================================
        // ✅ RAG Post-Processing (Threshold + Dedupe + Diversity)
        // ======================================================

        /**
         * (A) 무관 질문 필터 (Top1 cosine threshold)
         * - 무관 질문이 생각보다 top1_cos가 높게 나오는 케이스가 있어서
         *   "질문 길이"에 따라 threshold를 다르게 적용 (짧으면 더 엄격)
         *
         * ✅ 규칙:
         * - 짧은 질문(키워드 수준)  : 0.79
         * - 긴 질문(문장/설명 포함): 0.76
         *
         * ⚠️ 여기 cosine은 "질문 임베딩 vs 문서 임베딩" 검색 점수(top1.similarity) 기준
         *    (문서 임베딩은 pack에서 가져온 float16, 질문은 JNI에서 float32)
         */
        private const val MIN_TOP1_COS_SHORT = 0.79f
        private const val MIN_TOP1_COS_LONG = 0.76f
        private const val LOG_PREVIEW_MAX_CHARS = 110

        /**
         * "짧은 질문" 판단 기준 (문자 수 기준, 한국어/영어 혼용 고려)
         * - 너무 낮으면 대부분 LONG으로 취급됨
         * - 너무 높으면 대부분 SHORT로 취급되어 drop이 과해짐
         *
         * 현재 추천: 18~26 사이에서 너 앱 입력 스타일에 맞게 튜닝
         */
        private const val SHORT_QUERY_CHAR_THRESHOLD = 22

        /**
         * (B) 애매한 검색 감지 (top1-top2 margin)
         * - margin이 너무 작으면 top1/top2가 사실상 비슷비슷한 상태
         * - 이 경우 "DROP"하지 않고 "WARN"만 남김 (너가 원했던 방향)
         */
        private const val MIN_TOP1_TOP2_MARGIN = 0.005f

        /**
         * (B-1) 1차 OOD gate
         * - top1은 기준을 넘었지만, 상위권 구조가 전반적으로 애매하면 DROP
         */
        private const val OOD_MARGIN_THRESHOLD = 0.006f
        private const val OOD_AVG_TOPK_DELTA = 0.04f
        private const val OOD_RELATIVE_TOP2_THRESHOLD = 0.992f
        private const val TECH_OOD_TOP1_DELTA = 0.01f
        private const val TECH_OOD_AVG_TOPK_DELTA = 0.005f
        private const val TECH_OOD_MARGIN_THRESHOLD = 0.001f
        private const val TECH_OOD_RELATIVE_TOP2_THRESHOLD = 0.997f
        private const val SOFT_THRESHOLD_RESCUE_MAX_GAP = 0.005f
        private const val SOFT_THRESHOLD_RESCUE_AVG_DELTA = 0.015f
        private const val SOFT_THRESHOLD_RESCUE_MIN_QUERY_LENGTH = 26
        private const val SHORT_SOFT_THRESHOLD_RESCUE_MAX_GAP = 0.015f
        private const val SHORT_SOFT_THRESHOLD_RESCUE_AVG_DELTA = 0.02f
        private const val SHORT_SOFT_THRESHOLD_MIN_INFORMATIVE_OVERLAP = 2
        private const val MIXED_DOMAIN_MIN_TECH_HINTS = 2
        private const val RELEVANCE_RELATIVE_TOP1_FLOOR = 0.95f
        private const val RELEVANCE_RELATIVE_TOP1_NO_OVERLAP_FLOOR = 0.97f
        private const val RELEVANCE_SINGLE_OVERLAP_RESCUE_RELATIVE_FLOOR = 0.985f
        private const val RELEVANCE_ABSOLUTE_DELTA = 0.02f

        /**
         * (C) 후처리 전에 확보할 후보 개수
         * - dedupe/diversity를 하려면 topK보다 훨씬 많이 뽑아야 의미 있음
         */
        private const val RAW_CANDIDATES = 50
        private const val MIS_C_DIRECT_SUPPORT_MIN_SIM = 0.70f
        private const val MIS_C_KNOWN_SUPPORT_MIN_SIM = 0.70f
        private const val MIS_C_GENERIC_SUPPORT_MIN_SIM = 0.72f

        /**
         * (D) 다양성 제한
         * - source별 과도한 쏠림 방지
         * - 동일 QA 묶음(qa_id 등) 중복 방지
         */
        private const val MAX_PER_SOURCE = 2
        private const val MAX_PER_QA_ID = 1
        private const val TRIGLYCERIDE_TARGET_CHUNK_ID = "bridge:general_counseling:triglyceride_lifestyle:01"
        private const val TRIGLYCERIDE_COMPETITOR_CHUNK_ID = "aihub:필수_612286:000:01"
        private val TRIGLYCERIDE_SUPPORT_CHUNK_IDS = setOf(
            "aihub:필수_612335:000:01",
            "aihub:필수_628724:000:01",
            "aihub:필수_626530:000:01",
            "aihub:필수_615182:000:01",
        )
        private val GENERIC_OVERLAP_TOKENS = setOf(
            "결과", "상태", "방법", "관리", "원인", "문제", "단계",
            "분석", "설명", "진행", "확인", "항목", "정도", "경우"
        )
        private val LEXICAL_QUERY_STOP_TOKENS = GENERIC_OVERLAP_TOKENS + setOf(
            "요즘", "최근", "보통", "어떤", "무슨", "같은", "관련", "대해",
            "궁금", "알려", "알려줘", "설명", "설명해줘", "있어", "있나요",
            "뭐야", "뭔가요", "어떻게", "왜", "정리", "질문", "하고", "평소"
        )
        private val OBVIOUS_TECH_OOD_TOKENS = setOf(
            "시스템", "성능", "서버", "네트워크", "로그", "코드", "프로그램",
            "소프트웨어", "하드웨어", "버그", "에러", "데이터", "알고리즘",
            "파이썬", "python", "java", "javascript", "sql", "api"
        )
        private val SHORT_QUERY_ANCHOR_RULES = listOf(
            AnchorRule(
                label = "MIS-C",
                aliases = setOf(
                    "mis-c",
                    "mis c",
                    "다기관염증증후군",
                    "multisystem inflammatory syndrome"
                )
            ),
            AnchorRule(
                label = "플루티카손",
                aliases = setOf(
                    "플루티카손",
                    "fluticasone",
                    "흡입 스테로이드",
                    "ics"
                )
            ),
            AnchorRule(
                label = "흉수 삼출성/누출성",
                aliases = setOf(
                    "삼출성",
                    "누출성",
                    "light",
                    "흉막삼출",
                    "흉수"
                )
            )
        )
        private val BRIDGE_FAMILY_RULES = listOf(
            BridgeFamilyRule(
                familyName = "dangerous_abdominal_pain",
                chunkIdHints = setOf("dangerous_abdominal_pain"),
                positiveAnchors = setOf(
                    "배", "배가", "배를", "복통", "복부", "복부통증", "복부 통증",
                    "아랫배", "윗배", "명치", "위장", "장", "장염",
                    "설사", "혈변", "구토", "토", "지사제"
                ),
                negativeAnchors = setOf(
                    "목", "인후", "기침", "두통", "어지럼", "어지러", "소변", "흉통"
                )
            ),
            BridgeFamilyRule(
                familyName = "diarrhea_red_flags",
                chunkIdHints = setOf("diarrhea_red_flags"),
                positiveAnchors = setOf(
                    "설사", "묽은 변", "묽은변", "혈변", "탈수", "지사제",
                    "장운동", "장", "배탈", "복통", "구토", "토"
                ),
                negativeAnchors = setOf(
                    "목", "인후", "기침", "두통", "어지럼", "어지러", "소변", "흉통"
                )
            )
        )
        private val MIXED_DOMAIN_HEALTH_HINTS = setOf(
            "건강", "건강검진", "검진", "병원", "의료", "헬스케어", "챗봇", "예약"
        )
        private val MIXED_DOMAIN_STRONG_TECH_HINTS = setOf(
            "db", "database", "데이터베이스", "대시보드", "dashboard", "서버",
            "백엔드", "backend", "파이프라인", "pipeline", "튜닝", "성능",
            "앱", "app",
            "api", "인프라", "로그", "쿼리", "query", "sql", "시스템", "구축"
        )
        private val MIXED_DOMAIN_CLINICAL_INTENT_HINTS = setOf(
            "증상", "통증", "복통", "설사", "구토", "토", "혈당", "당뇨", "두통",
            "발열", "열", "혈변", "지사제", "약", "복용", "식습관", "수치",
            "진단", "의미", "위험", "신호", "응급", "진료", "아픈", "아프"
        )
        private val PROTECTED_SUPPORT_CHUNK_ID_HINTS = setOf(
            "dangerous_abdominal_pain",
            "diarrhea_red_flags",
            "antidiarrheal_safety",
            "diabetes_symptoms"
        )
        private val VACCINE_FEVER_QUERY_VACCINE_HINTS = setOf(
            "백신", "예방접종", "접종 후", "백신 맞고", "백신 접종", "접종"
        )
        private val VACCINE_FEVER_QUERY_EVENT_HINTS = setOf(
            "열", "열나", "발열", "고열", "몸살", "근육통", "아프", "이상반응",
            "해열제", "해열진통제"
        )
        private val VACCINE_FEVER_QUERY_INTENT_HINTS = setOf(
            "어떻게", "어떻게 해야", "대처", "위험", "위험한", "약", "먹어도",
            "병원", "상담", "진료", "계속"
        )
        private val VACCINE_FEVER_SUPPORT_ANCHOR_HINTS = setOf(
            "백신", "예방접종", "접종 후", "발열", "고열", "해열제", "해열진통제",
            "아세트아미노펜", "파라세타몰", "근육통", "이상반응", "의사", "약사", "상담"
        )
        private val VACCINE_FEVER_PROTECTED_CHUNK_ID_HINTS = setOf(
            "vaccine_fever_aftercare",
            "drug_guide:068635e99fc943de945b3f2442856fe8",
            "aihub:필수_61443:000:01",
            "aihub:필수_626872:000:01",
            "aihub:필수_614713:000:01"
        )
        private val VACCINE_FEVER_AFTERCARE_BRIDGE_CHUNK_IDS = setOf(
            "bridge:general_counseling:vaccine_fever_aftercare:01",
            "bridge:general_counseling:vaccine_fever_aftercare:02"
        )
        private val MIS_C_KNOWN_SUPPORT_CHUNK_IDS = setOf(
            "aihub:필수_69693:000:01",
            "aihub:필수_612797:000:01",
            "aihub:필수_612447:000:01",
            "aihub:필수_615538:000:01",
            "aihub:필수_624926:000:01",
            "aihub:필수_611384:000:01",
            "aihub:필수_611387:000:01",
            "aihub:필수_61639:000:01",
            "aihub:필수_610858:000:01",
            "aihub:필수_615539:000:01",
            "aihub:필수_614162:000:01",
            "aihub:필수_611151:000:01",
            "aihub:필수_614837:000:01",
            "aihub:필수_61087:000:01",
            "aihub:필수_610250:000:01",
            "aihub:필수_6848:000:01",
            "aihub:필수_68978:000:01",
            "aihub:필수_611385:000:01"
        )
        private val MIS_C_QUERY_INTENT_HINTS = setOf(
            "특징", "증상", "알려", "뭐", "어떤 질환", "질환", "설명",
            "발열", "발진", "복통", "설사"
        )
        private val MIS_C_RELATION_EXCLUSION_HINTS = setOf(
            "가와사키", "관련", "차이", "비교", "같은", "다른", "구분"
        )
        private val MIS_C_SUPPORT_FEATURE_ANCHORS = setOf(
            "발열", "발진", "복통", "설사", "결막", "심장", "심근", "염증",
            "covid", "코로나"
        )
        private val INFANT_HEPATITIS_B_PROTECTED_CHUNK_ID_HINTS = setOf(
            "infant_hepatitis_b_missed_schedule",
            "aihub:필수_4519:000:01",
            "aihub:필수_4637:000:01",
            "aihub:필수_627848:000:01",
            "aihub:필수_3564:000:01"
        )
        private val BCG_SCHEDULE_HINTS = setOf(
            "bcg", "비씨지", "결핵 예방접종", "결핵백신", "결핵 백신", "피내용", "경피용"
        )
        private val INFANT_AGE_HINTS = setOf(
            "신생아", "영아", "아기", "생후", "생후 30일", "생후 1개월", "생후 2개월",
            "1개월", "2개월"
        )
        private val INFANT_SCHEDULE_INTENT_HINTS = setOf(
            "언제", "시기", "시기는", "일정", "다음 접종", "다음 예방접종", "접종 시기",
            "맞아야", "맞나요", "예방접종", "접종",
            "놓쳤", "놓치", "아직 안 맞", "못 맞", "늦", "지연", "어떻게"
        )
        private val GENERAL_INFANT_VACCINATION_SCHEDULE_HINTS = setOf(
            "다음 예방접종", "예방접종 일정", "접종 일정", "아기 예방접종",
            "다음 접종", "예방접종은 뭐", "예방접종 뭐", "예방접종 알려", "접종 뭐"
        )
        private val INFANT_HEPATITIS_B_QUERY_HINTS = setOf(
            "b형간염", "b형 간염", "간염", "hepatitis b", "hbv"
        )
        private val INFANT_HEPATITIS_B_SECOND_DOSE_HINTS = setOf(
            "2차", "2차 접종"
        )
        private val INFANT_HEPATITIS_B_DELAY_HINTS = setOf(
            "놓쳤", "놓치", "못 맞", "늦", "지연", "늦게", "누락"
        )
        private val BCG_DIRECT_SUPPORT_ANCHOR_HINTS = setOf(
            "bcg", "비씨지", "결핵 예방접종", "결핵 백신", "접종", "시기", "일정", "생후", "출생"
        )
        private val BCG_CATCHUP_SUPPORT_ANCHOR_HINTS = setOf(
            "bcg", "비씨지", "결핵 예방접종", "지연", "누락", "놓치", "미접종", "늦", "추가"
        )
        private val INFANT_SCHEDULE_DIRECT_SUPPORT_ANCHOR_HINTS = setOf(
            "예방접종 일정", "접종 일정", "다음 접종", "예방접종", "생후", "1개월", "2개월"
        )
        private val PERSISTENT_SYMPTOM_DURATION_HINTS = setOf(
            "오래", "며칠째", "계속", "지속", "안 낫", "낫지", "계속 나", "계속되"
        )
        private val PERSISTENT_SYMPTOM_CARE_HINTS = setOf(
            "병원", "진료", "의사", "약사", "내원", "가야", "가야 하나", "어떻게 해야"
        )
        private val PERSISTENT_GENERIC_SYMPTOM_HINTS = setOf(
            "열", "발열", "두통", "기침", "어지럼", "통증", "아픔"
        )
        private val MEDICATION_SAFETY_DRUG_HINTS = setOf(
            "약", "약을", "약 먹고", "약을 먹고", "감기약", "코감기약", "해열제", "진통제",
            "비염약", "알레르기약", "항히스타민제", "항히스타민", "지사제"
        )
        private val MEDICATION_SAFETY_SPECIFIC_DRUG_HINTS = setOf(
            "감기약", "코감기약", "해열제", "진통제",
            "비염약", "알레르기약", "항히스타민제", "항히스타민", "지사제"
        )
        private val MEDICATION_SAFETY_EVENT_HINTS = setOf(
            "졸리", "졸림", "졸린", "졸음", "두드러기", "심장이 두근", "두근거리", "중단",
            "계속 먹어도", "먹어도 되", "부작용", "열이 계속", "열",
            "운전", "기계 조작", "기계조작", "피해야"
        )
        private val MEDICATION_ALCOHOL_HINTS = setOf(
            "술", "음주", "마셔도", "술 마셔도", "술을 마셔도", "술 먹어도", "알코올"
        )
        private val VOMITING_HINTS = setOf(
            "구토", "토", "토함", "토하고", "구역", "오심"
        )
        private val DIARRHEA_HINTS = setOf(
            "설사", "물설사"
        )
        private val GASTRO_COUNSEL_HINTS = setOf(
            "위험", "위험한", "병원", "진료", "가야", "어떻게", "괜찮", "괜찮나요"
        )
        private val GASTRO_RED_FLAG_ANCHOR_HINTS = setOf(
            "탈수", "수분", "소변 감소", "입마름", "어지럼", "기운 없음",
            "고열", "혈변", "심한 복통", "진료", "병원", "의사"
        )
        private val ENTITY_DIAG_GENERIC_HINTS = setOf(
            "어떻게", "해야", "하나요", "뭐예요", "알려줘", "설명", "위험", "정상",
            "증상", "치료", "접종", "예방접종", "병원", "진료", "검사", "약",
            "먹어도", "되나요", "언제", "시기", "일정", "다음", "계속", "가야"
        )
        private val ENTITY_DIAG_KNOWN_HINTS = setOf(
            "장중첩증", "bcg", "비씨지", "b형간염", "b형 간염", "중성지방", "공복혈당",
            "혈압", "정상b", "질환의심", "백신", "예방접종 후 발열", "알레르기약",
            "항히스타민제", "항히스타민", "구토", "설사", "췌장염", "담낭", "이명",
            "비염", "로타바이러스", "독감", "당뇨", "고혈압",
            "네오포비아", "식품 네오포비아", "food neophobia", "neophobia",
            "천식", "소아 천식", "asthma", "흡입 스테로이드", "ics",
            "플루티카손", "fluticasone", "mmr", "혈소판", "혈소판 감소증",
            "혈소판감소증", "itp", "자반증", "mis-c", "misc",
            "다기관염증증후군", "다기관 염증 증후군",
            "소아 다기관염증증후군", "소아 다기관 염증 증후군"
        )
        private val STRICT_MEDICAL_ENTITY_HINTS = setOf(
            "췌장염", "담낭", "담낭제거", "담낭 제거", "이명", "비염", "장중첩증",
            "정상b", "질환의심", "공복혈당", "중성지방", "혈압", "bcg", "비씨지",
            "b형간염", "b형 간염", "로타바이러스", "독감", "백신", "알레르기약",
            "항히스타민제", "항히스타민", "구토", "설사",
            "네오포비아", "식품 네오포비아", "food neophobia", "neophobia"
        )
        private val NUTRITION_FACT_INTENT_HINTS = setOf(
            "칼로리", "열량", "kcal", "에너지", "탄수화물", "단백질", "지방",
            "나트륨", "당류", "영양성분", "함량", "몇 g", "몇g", "얼마",
            "들어 있어", "들어있", "100g"
        )
        private val NUTRITION_BROAD_ADVICE_HINTS = setOf(
            "다이어트에 괜찮", "건강에 좋아", "먹어도 되", "추천해줘", "추천",
            "식단 짜", "좋은 음식", "나쁜 음식", "어떤 음식을 먹어야"
        )
        private const val NUTRITION_EXACT_MIN_SIM = 0.70f
        private const val NUTRITION_EXACT_MAX_TOP1_GAP = 0.10f
        private const val INFLUENZA_VACCINE_AFTERCARE_BRIDGE_CHUNK_ID =
            "bridge:general_counseling:influenza_vaccine_bodyache_aftercare:01"
    }

    init {
        seedScope.launch {
            seedPackLoader.ensureSeedPackReady()?.let { manifest ->
                ensureLexicalIndex(
                    sourceDbFile = seedPackLoader.getSeedDbFile(manifest),
                    shouldCancel = null
                )
            }
        }
    }

    suspend fun retrieveRelevantSearchResults(
        query: String,
        topK: Int = RagConfig.DEFAULT_TOP_K,
        shouldCancel: (() -> Boolean)? = null
    ): List<SearchResult> = retrieveSearchResultSet(query, topK, shouldCancel).hits

    private suspend fun retrieveSearchResultSet(
        query: String,
        topK: Int = RagConfig.DEFAULT_TOP_K,
        shouldCancel: (() -> Boolean)? = null,
        allowLexicalFastPath: Boolean = false
    ): SeedSearchResultSet = withContext(Dispatchers.IO) {
        throwIfCancelled(shouldCancel, "retrieve-start")

        val manifest = seedPackLoader.ensureSeedPackReady() ?: run {
            Log.w(TAG, "Seed pack not ready")
            return@withContext SeedSearchResultSet.Empty
        }

        if (allowLexicalFastPath) {
            // Agent-only latency optimization. Other RAG modes keep their original
            // embedding retrieval behavior through the default false parameter.
            retrieveHighConfidenceLexicalSeedResults(
                query = query,
                topK = topK,
                dbFile = seedPackLoader.getSeedDbFile(manifest),
                shouldCancel = shouldCancel
            )?.let { lexicalResults ->
                Log.i(TAG, "RAG_RETRIEVAL_MODE mode=LEXICAL_HIGH_CONFIDENCE query=[$query]")
                return@withContext lexicalResults
            }
        }

        if (!embeddingManager.isModelDownloaded()) {
            Log.w(TAG, "Embedding model not downloaded")
            return@withContext SeedSearchResultSet.Empty
        }

        if (!embeddingManager.isModelLoaded()) {
            val ok = embeddingManager.loadModel()
            if (!ok) {
                Log.w(TAG, "Failed to load embedding model")
                return@withContext SeedSearchResultSet.Empty
            }
        }

        val prefixRuleType = manifest.prefixRule.javaClass.simpleName
        val queryForEmbedding = manifest.prefixRule.applyToQuery(query)
        val prefixRuleApplied = queryForEmbedding != query

        if (LOG_RAG_VERBOSE) {
            Log.i(
                TAG,
                "DIAG originalQuery=[$query] queryForEmbedding=[$queryForEmbedding] " +
                    "prefixRuleApplied=$prefixRuleApplied prefixRuleType=$prefixRuleType"
            )
            Log.i(
                TAG,
                "DIAG pack embed_model_id=${manifest.embedModelId}, dim=${manifest.embedDim}, normalize=${manifest.normalize}, dtype=${manifest.vectorDtype}, byteorder=${manifest.vectorByteorder}"
            )
        }

        var q = embeddingManager.getEmbedding(queryForEmbedding)
        throwIfCancelled(shouldCancel, "retrieve-after-embedding")

        require(q.size == manifest.embedDim) {
            "Embedding dim mismatch: query=${q.size}, pack=${manifest.embedDim}. Rebuild pack or fix model."
        }

        // pack이 normalize=true면, 검색 시 query도 동일하게 정규화해서 조건을 맞춤
        if (manifest.normalize) q = VectorSimilarity.normalize(q)
        val queryNorm = vectorNorm(q)

        val little = manifest.vectorByteorder.equals("little", ignoreCase = true)
        if (!manifest.vectorDtype.equals("float16", ignoreCase = true)) {
            Log.e(TAG, "Unsupported vector_dtype=${manifest.vectorDtype} (only float16 supported)")
            return@withContext SeedSearchResultSet.Empty
        }

        val dbFile = seedPackLoader.getSeedDbFile(manifest)
        val isTriglycerideDiagQuery = shouldLogTriglycerideDiag(queryForEmbedding)
        val db = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)

        var simMin = Float.POSITIVE_INFINITY
        var simMax = Float.NEGATIVE_INFINITY
        var scanned = 0

        try {
            // topK가 커져도 후보가 충분하도록 보장
            val keepCandidates = maxOf(RAW_CANDIDATES, topK * 5)
            val pq = PriorityQueue<SearchResult>(compareBy { it.similarity })
            val triglycerideDocNorms = HashMap<String, Double>()
            val triglycerideTrackedSims = HashMap<String, Float>()
            val triglycerideAllSims = if (isTriglycerideDiagQuery) ArrayList<Float>() else null

            val sql = """
                SELECT chunk_id, source, text, embedding, meta_json, created_at
                FROM document_chunks
            """.trimIndent()

            db.rawQuery(sql, null).use { c ->
                while (c.moveToNext()) {
                    if (scanned % 64 == 0) {
                        throwIfCancelled(shouldCancel, "seed-pack-scan-$scanned")
                    }
                    val chunkId = c.getString(0)
                    val source = c.getString(1)
                    val text = c.getString(2)
                    val emb = c.getBlob(3)
                    val metaJson = if (!c.isNull(4)) c.getString(4) else null
                    val createdAt = if (!c.isNull(5)) c.getLong(5) else null

                    // float16 * dim 이므로 bytes = dim*2
                    if (emb.size != manifest.embedDim * 2) continue

                    // dot(q, doc)
                    val simDot = VectorSimilarity.dotProductFloat16(q, emb, little)

                    // A normalized seed pack already stores unit vectors, so cosine equals dot.
                    // Recomputing all 24K document norms on every query wastes most retrieval time.
                    val docNorm = if (manifest.normalize) 1.0 else l2NormFloat16Blob(emb, little)
                    val sim = if (manifest.normalize) {
                        simDot
                    } else if (docNorm > 1e-12) {
                        simDot / docNorm.toFloat()
                    } else {
                        0f
                    }
                    if (isTriglycerideDiagQuery && isTriglycerideTrackedChunk(chunkId)) {
                        triglycerideDocNorms[chunkId] = docNorm
                        triglycerideTrackedSims[chunkId] = sim
                    }
                    triglycerideAllSims?.add(sim)

                    simMin = minOf(simMin, sim)
                    simMax = maxOf(simMax, sim)
                    scanned++

                    val item = SearchResult(
                        chunk = PackChunk(
                            chunkId = chunkId,
                            source = source,
                            text = text,
                            metaJson = metaJson,
                            createdAt = createdAt
                        ),
                        similarity = sim
                    )

                    if (pq.size < keepCandidates) {
                        pq.add(item)
                    } else {
                        val minItem = pq.peek()
                        if (minItem != null && minItem.similarity < sim) {
                            pq.poll()
                            pq.add(item)
                        }
                    }
                }
            }

            val rawResults = pq.toList().sortedByDescending { it.similarity }

            if (LOG_RAG_SUMMARY || LOG_RAG_VERBOSE) {
                Log.i(TAG, "DIAG simRange: min=${"%.4f".format(simMin)} max=${"%.4f".format(simMax)} scanned=$scanned")
            }
            if (LOG_RAG_VERBOSE && isTriglycerideDiagQuery) {
                logTriglycerideRawDiagnostics(
                    queryForEmbedding = queryForEmbedding,
                    manifest = manifest,
                    dbFile = dbFile,
                    scanned = scanned,
                    rawResults = rawResults,
                    queryNorm = queryNorm,
                    docNorms = triglycerideDocNorms,
                    trackedSims = triglycerideTrackedSims,
                    allSims = triglycerideAllSims.orEmpty()
                )
            }

            // ✅ Post-Process (threshold + dedupe + diversity)
            val finalResults = postProcessResults(
                rawResults = rawResults,
                topK = topK,
                queryForEmbedding = queryForEmbedding
            )
            val previewResults = rawResults
                .distinctBy { it.chunk.chunkId }
                .take(maxOf(topK, 3))

            if (LOG_TOP_CHUNKS) {
                Log.i(TAG, "RAG_TOP3 query=[$queryForEmbedding]")
                finalResults.take(3).forEachIndexed { i, r ->
                    logTopChunkSummary(i + 1, r)
                }
                if (finalResults.isEmpty() && previewResults.isNotEmpty()) {
                    Log.i(TAG, "RAG_TOP3_CANDIDATES query=[$queryForEmbedding] reason=final_results_empty")
                    previewResults.take(3).forEachIndexed { i, r ->
                        logTopChunkSummary(i + 1, r)
                    }
                }
            }

            SeedSearchResultSet(
                hits = finalResults,
                candidates = previewResults
            )
        } catch (e: Exception) {
            Log.e(TAG, "Pack retrieval error", e)
            SeedSearchResultSet.Empty
        } finally {
            db.close()
        }
    }

    private suspend fun retrieveHighConfidenceLexicalSeedResults(
        query: String,
        topK: Int,
        dbFile: File,
        shouldCancel: (() -> Boolean)?
    ): SeedSearchResultSet? {
        val roots = lexicalQueryRoots(query).take(6)
        if (roots.isEmpty()) return null

        val lexicalIndexFile = ensureLexicalIndex(dbFile, shouldCancel) ?: return null
        val matchQuery = roots.joinToString(" OR ") { "$it*" }
        val sql = """
            SELECT chunk_id, source, text, meta_json, created_at
            FROM lexical_chunks
            WHERE lexical_chunks MATCH ?
            LIMIT 500
        """.trimIndent()
        val candidates = PriorityQueue<LexicalCandidate>(
            compareBy<LexicalCandidate> { it.matchedRoots }
                .thenBy { it.coverage }
                .thenBy { it.longestMatchedRoot }
        )
        val keepCandidates = maxOf(24, topK * 8)
        val db = SQLiteDatabase.openDatabase(
            lexicalIndexFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY
        )
        var scanned = 0
        try {
            db.rawQuery(sql, arrayOf(matchQuery)).use { cursor ->
                while (cursor.moveToNext()) {
                    if (scanned % 64 == 0) throwIfCancelled(shouldCancel, "lexical-scan-$scanned")
                    scanned++
                    val chunkId = cursor.getString(0)
                    val source = cursor.getString(1)
                    val text = cursor.getString(2)
                    val metaJson = if (!cursor.isNull(3)) cursor.getString(3) else null
                    val createdAt = if (!cursor.isNull(4)) cursor.getLong(4) else null
                    val searchable = "$text ${metaJson.orEmpty()}".lowercase(Locale.ROOT)
                    val matched = roots.filter { searchable.contains(it) }
                    if (matched.isEmpty()) continue
                    val candidate = LexicalCandidate(
                        result = SearchResult(
                            chunk = PackChunk(
                                chunkId = chunkId,
                                source = source,
                                text = text,
                                metaJson = metaJson,
                                createdAt = createdAt
                            ),
                            similarity = lexicalSimilarity(matched.size, roots.size, matched.maxOf { it.length })
                        ),
                        matchedRoots = matched.size,
                        coverage = matched.size.toFloat() / roots.size.coerceAtLeast(1),
                        longestMatchedRoot = matched.maxOf { it.length }
                    )
                    if (candidates.size < keepCandidates) {
                        candidates.add(candidate)
                    } else {
                        val weakest = candidates.peek()
                        if (weakest != null && compareLexicalCandidates(candidate, weakest) > 0) {
                            candidates.poll()
                            candidates.add(candidate)
                        }
                    }
                }
            }
        } finally {
            db.close()
        }

        val ranked = candidates.toList().sortedWith(
            compareByDescending<LexicalCandidate> { it.matchedRoots }
                .thenByDescending { it.coverage }
                .thenByDescending { it.longestMatchedRoot }
                .thenByDescending { it.result.similarity }
        )
        val best = ranked.firstOrNull() ?: return null
        val strongMatch = best.matchedRoots >= 2 ||
            (best.longestMatchedRoot >= 4 && best.coverage >= 0.5f)
        if (!strongMatch) {
            Log.i(
                TAG,
                "RAG_LEXICAL_FALLBACK roots=${roots.joinToString("|")} scanned=$scanned " +
                    "bestMatches=${best.matchedRoots} coverage=${"%.3f".format(best.coverage)}"
            )
            return null
        }

        val results = ranked
            .map { it.result }
            .distinctBy { it.chunk.chunkId }
            .take(maxOf(topK, 3))
        Log.i(
            TAG,
            "RAG_LEXICAL_PASS roots=${roots.joinToString("|")} scanned=$scanned " +
                "bestMatches=${best.matchedRoots} hits=${results.size}"
        )
        if (LOG_TOP_CHUNKS) {
            Log.i(TAG, "RAG_TOP3 query=[$query]")
            results.take(3).forEachIndexed { index, result -> logTopChunkSummary(index + 1, result) }
        }
        return SeedSearchResultSet(hits = results.take(topK), candidates = results)
    }

    private suspend fun ensureLexicalIndex(
        sourceDbFile: File,
        shouldCancel: (() -> Boolean)?
    ): File? {
        val indexDir = File(appContext.filesDir, "rag_lexical")
        if (!indexDir.exists() && !indexDir.mkdirs()) return null
        val indexFile = File(indexDir, "seed_text_fts.sqlite")
        val expectedSignature = "${sourceDbFile.length()}:${sourceDbFile.lastModified()}"
        if (indexFile.exists()) {
            val valid = runCatching {
                val db = SQLiteDatabase.openDatabase(
                    indexFile.absolutePath,
                    null,
                    SQLiteDatabase.OPEN_READONLY
                )
                try {
                    db.rawQuery("SELECT value FROM index_meta WHERE key='source_signature'", null).use { c ->
                        c.moveToFirst() && c.getString(0) == expectedSignature
                    }
                } finally {
                    db.close()
                }
            }.getOrDefault(false)
            if (valid) return indexFile
            indexFile.delete()
        }

        val startedNs = System.nanoTime()
        val sourceDb = SQLiteDatabase.openDatabase(
            sourceDbFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY
        )
        val indexDb = SQLiteDatabase.openOrCreateDatabase(indexFile, null)
        return try {
            indexDb.execSQL("CREATE TABLE index_meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            indexDb.execSQL(
                "CREATE VIRTUAL TABLE lexical_chunks USING fts4(" +
                    "chunk_id, source, text, meta_json, created_at, tokenize=unicode61)"
            )
            val statement = indexDb.compileStatement(
                "INSERT INTO lexical_chunks(chunk_id, source, text, meta_json, created_at) " +
                    "VALUES (?, ?, ?, ?, ?)"
            )
            var copied = 0
            indexDb.beginTransaction()
            try {
                sourceDb.rawQuery(
                    "SELECT chunk_id, source, text, meta_json, created_at FROM document_chunks",
                    null
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        if (copied % 128 == 0) throwIfCancelled(shouldCancel, "lexical-index-$copied")
                        statement.clearBindings()
                        statement.bindString(1, cursor.getString(0))
                        statement.bindString(2, cursor.getString(1))
                        statement.bindString(3, cursor.getString(2))
                        statement.bindString(4, cursor.getString(3))
                        statement.bindLong(5, cursor.getLong(4))
                        statement.executeInsert()
                        copied++
                    }
                }
                indexDb.execSQL(
                    "INSERT INTO index_meta(key, value) VALUES('source_signature', ?)",
                    arrayOf(expectedSignature)
                )
                indexDb.setTransactionSuccessful()
            } finally {
                indexDb.endTransaction()
                statement.close()
            }
            val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
            Log.i(TAG, "RAG_LEXICAL_INDEX_READY rows=$copied elapsedMs=$elapsedMs file=${indexFile.name}")
            indexFile
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to prepare lexical RAG index; using embedding retrieval", t)
            indexFile.delete()
            null
        } finally {
            indexDb.close()
            sourceDb.close()
        }
    }

    private fun lexicalQueryRoots(query: String): List<String> {
        return query
            .lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .split(Regex("\\s+"))
            .asSequence()
            .map { lexicalRoot(it.trim()) }
            .flatMap { lexicalRootAliases(it).asSequence() }
            .filter { it.length >= 2 }
            .filterNot { it in LEXICAL_QUERY_STOP_TOKENS }
            .distinct()
            .sortedByDescending { it.length }
            .toList()
    }

    private fun lexicalRootAliases(root: String): List<String> {
        return when (root) {
            "식사", "식단", "식이" -> listOf(root, "식사", "식단", "식이")
            else -> listOf(root)
        }
    }

    private fun lexicalRoot(token: String): String {
        if (token.length < 3) return token
        val suffixes = listOf(
            "해주세요", "알려줘", "설명해줘", "에서는", "으로는", "이라는", "되는데",
            "인가요", "있나요", "같은", "처럼", "에서", "에게", "부터", "까지",
            "으로", "하고", "이랑", "는데", "해야", "하면", "으면",
            "은", "는", "이", "가", "을", "를", "의", "에", "도", "만", "고"
        )
        val suffix = suffixes.firstOrNull { token.length - it.length >= 2 && token.endsWith(it) }
        return if (suffix == null) token else token.dropLast(suffix.length)
    }

    private fun lexicalSimilarity(matchedRoots: Int, totalRoots: Int, longestRoot: Int): Float {
        val coverage = matchedRoots.toFloat() / totalRoots.coerceAtLeast(1)
        return (0.84f + matchedRoots.coerceAtMost(4) * 0.025f + coverage * 0.05f +
            if (longestRoot >= 4) 0.015f else 0f).coerceAtMost(0.99f)
    }

    private fun compareLexicalCandidates(left: LexicalCandidate, right: LexicalCandidate): Int {
        return compareValuesBy(
            left,
            right,
            { it.matchedRoots },
            { it.coverage },
            { it.longestMatchedRoot },
            { it.result.similarity }
        )
    }

    /**
     * ✅ threshold + dedupe + diversity
     * - rawResults는 similarity 내림차순이어야 함 (여기서 보장 안되면 내부에서 정렬)
     */
    private fun postProcessResults(
        rawResults: List<SearchResult>,
        topK: Int,
        queryForEmbedding: String
    ): List<SearchResult> {
        if (rawResults.isEmpty()) return emptyList()

        val sorted = rawResults.sortedByDescending { it.similarity }
        val top1 = sorted.getOrNull(0) ?: return emptyList()
        val top2 = sorted.getOrNull(1)
        val topWindow = sorted.take(minOf(topK, sorted.size))

        val margin = if (top2 != null) (top1.similarity - top2.similarity) else Float.POSITIVE_INFINITY
        val minTop1Cos = minTop1CosForQuery(queryForEmbedding)
        val avgTopK = if (topWindow.isNotEmpty()) topWindow.map { it.similarity }.average().toFloat() else 0f
        val relativeTop2 = if (top2 != null && top1.similarity > 1e-12f) {
            top2.similarity / top1.similarity
        } else {
            null
        }
        val thresholdGap = minTop1Cos - top1.similarity
        val queryTokens = tokenizeForOverlap(queryForEmbedding)
        val isShortQuery = queryForEmbedding.trim().length <= SHORT_QUERY_CHAR_THRESHOLD
        val obviousTechOod = isObviousTechOodQuery(queryTokens)
        val top1ParsedMeta = CitationMetadataParser.parse(
            source = top1.chunk.source,
            chunkId = top1.chunk.chunkId,
            metaJson = top1.chunk.metaJson
        )
        val top1SearchableText = buildAnchorSearchText(top1, top1ParsedMeta)
        val top1SearchTokens = tokenizeForOverlap(top1SearchableText)
        val top1MetadataText = buildMetadataOverlapText(top1ParsedMeta.citationInfo)
        val top1MetadataTokens = tokenizeForOverlap(top1MetadataText)
        val top1TitleText = metaString(top1, "display_title")
            ?: top1ParsedMeta.citationInfo?.title
            ?: top1ParsedMeta.citationInfo?.displayLabel
            ?: ""
        val top1InformativeOverlapCount = countInformativeTokenOverlap(queryTokens, top1SearchTokens)
        val top1InformativeMetadataOverlapCount = countInformativeTokenOverlap(queryTokens, top1MetadataTokens)
        val queryEntityHints = extractEntityHints(queryForEmbedding)
        val top1EntityHints = extractEntityHints(
            listOfNotNull(
                top1.chunk.chunkId,
                top1.chunk.source,
                top1TitleText,
                top1ParsedMeta.citationInfo?.displayLabel,
                top1ParsedMeta.citationInfo?.displaySubLabel,
                previewTextForLog(top1),
                top1SearchableText,
                top1.chunk.metaJson
            ).joinToString(" ")
        )
        val top1TitleEntityHints = extractEntityHints(top1TitleText)
        val top1TextEntityHints = extractEntityHints(top1SearchableText)
        val top1MetadataEntityHints = extractEntityHints(top1MetadataText)
        val normalizedQueryEntityHints = queryEntityHints.map { normalizeEntityHintForComparison(it) }.distinct()
        val normalizedTop1EntityHints = top1EntityHints.map { normalizeEntityHintForComparison(it) }.distinct()
        val normalizedTop1TitleEntityHints = top1TitleEntityHints.map { normalizeEntityHintForComparison(it) }.distinct()
        val normalizedTop1TextEntityHints = top1TextEntityHints.map { normalizeEntityHintForComparison(it) }.distinct()
        val normalizedTop1MetadataEntityHints = top1MetadataEntityHints.map { normalizeEntityHintForComparison(it) }.distinct()
        val queryTop1EntityOverlap = normalizedQueryEntityHints.filter { it in normalizedTop1EntityHints }
        val queryTitleEntityOverlap = normalizedQueryEntityHints.filter { it in normalizedTop1TitleEntityHints }
        val queryTextEntityOverlap = normalizedQueryEntityHints.filter { it in normalizedTop1TextEntityHints }
        val queryMetadataEntityOverlap = normalizedQueryEntityHints.filter { it in normalizedTop1MetadataEntityHints }
        val queryTop1EntityOverlapCount = queryTop1EntityOverlap.size
        val queryTitleOverlapCount = queryTitleEntityOverlap.size
        val queryTextOverlapCount = queryTextEntityOverlap.size
        val queryMetadataOverlapCount = queryMetadataEntityOverlap.size
        val top1HasQueryCoreEntity = queryTop1EntityOverlapCount > 0
        val anchorMatch = detectShortQueryAnchorMatch(queryForEmbedding, top1SearchableText)
        val anchorTokensForLog = anchorMatch.detectedLabels.joinToString("|").ifBlank { "-" }
        val anchorMatched = anchorMatch.matched
        val bridgeFamilyMatch = detectBridgeFamilyMatch(queryForEmbedding, top1)
        val bridgeFamilyName = bridgeFamilyMatch.familyName ?: "NONE"
        val bridgeFamilyAnchorTokens = bridgeFamilyMatch.matchedAnchors.joinToString("|").ifBlank { "-" }
        val bridgeFamilyNegativeTokens = bridgeFamilyMatch.negativeHits.joinToString("|").ifBlank { "-" }
        val bridgeFamilyGuardApplied = bridgeFamilyMatch.applies && !bridgeFamilyMatch.anchorMatched
        val bridgeFamilyGuardReason = when {
            !bridgeFamilyGuardApplied -> "NONE"
            bridgeFamilyMatch.negativeHits.isNotEmpty() -> "BRIDGE_FAMILY_ANCHOR_MISMATCH_NEGATIVE_QUERY"
            else -> "BRIDGE_FAMILY_ANCHOR_MISMATCH"
        }
        val bcgInfantPreGuardMatch = detectBcgInfantScheduleHardHoldout(
            originalQuery = queryForEmbedding,
            topResult = top1,
            topSearchableText = top1SearchableText,
        )
        val unsupportedClinicalMatch = if (
            bcgInfantPreGuardMatch.guardApplied ||
            bcgInfantPreGuardMatch.bcgScheduleDecision == "PASS_HEPATITIS_B_PROTECTED"
        ) {
            bcgInfantPreGuardMatch
        } else {
            detectUnsupportedClinicalHoldout(
                query = queryForEmbedding,
                topResult = top1,
                topSearchableText = top1SearchableText,
                sortedResults = sorted,
            )
        }
        val unsupportedClinicalGuardApplied = unsupportedClinicalMatch.guardApplied
        val unsupportedClinicalGuardReason = unsupportedClinicalMatch.reason
        val persistentSymptomHintsForLog =
            unsupportedClinicalMatch.persistentSymptomHints.joinToString("|").ifBlank { "-" }
        val medicationSafetyDrugHintsForLog =
            unsupportedClinicalMatch.medicationDrugHints.joinToString("|").ifBlank { "-" }
        val medicationSafetyEventHintsForLog =
            unsupportedClinicalMatch.medicationEventHints.joinToString("|").ifBlank { "-" }
        val unsupportedTop1AnchorHitsForLog =
            unsupportedClinicalMatch.top1AnchorHits.joinToString("|").ifBlank { "-" }
        val medicationAlcoholHintsForLog =
            unsupportedClinicalMatch.medicationAlcoholHints.joinToString("|").ifBlank { "-" }
        val vomitingHintsForLog =
            unsupportedClinicalMatch.vomitingHints.joinToString("|").ifBlank { "-" }
        val diarrheaHintsForLog =
            unsupportedClinicalMatch.diarrheaHints.joinToString("|").ifBlank { "-" }
        val gastroRedFlagAnchorHitsForLog =
            unsupportedClinicalMatch.gastroRedFlagAnchorHits.joinToString("|").ifBlank { "-" }
        val bcgScheduleQueryHintsForLog =
            unsupportedClinicalMatch.bcgScheduleQueryHints.joinToString("|").ifBlank { "-" }
        val bcgScheduleAgeHintsForLog =
            unsupportedClinicalMatch.bcgScheduleAgeHints.joinToString("|").ifBlank { "-" }
        val bcgScheduleIntentHintsForLog =
            unsupportedClinicalMatch.bcgScheduleIntentHints.joinToString("|").ifBlank { "-" }
        val bcgScheduleProtectedSupportHitsForLog =
            unsupportedClinicalMatch.bcgScheduleProtectedSupportHits.joinToString("|").ifBlank { "-" }
        val bcgHardProtectedHepBForLog = unsupportedClinicalMatch.bcgHardProtectedHepB
        val bcgHardBcgScheduleForLog = unsupportedClinicalMatch.bcgHardBcgSchedule
        val bcgHardBcgCatchupForLog = unsupportedClinicalMatch.bcgHardBcgCatchup
        val bcgHardGeneralInfantScheduleForLog = unsupportedClinicalMatch.bcgHardGeneralInfantSchedule
        val bcgQNormPreviewForLog = unsupportedClinicalMatch.bcgQNormPreview.ifBlank { "-" }
        val bcgRawContainsBcgForLog = unsupportedClinicalMatch.bcgRawContainsBcg
        val bcgRawContainsScheduleIntentForLog = unsupportedClinicalMatch.bcgRawContainsScheduleIntent
        val bcgRawContainsCatchupIntentForLog = unsupportedClinicalMatch.bcgRawContainsCatchupIntent
        val bcgRawContainsInfantAgeForLog = unsupportedClinicalMatch.bcgRawContainsInfantAge
        val bcgRawContainsInfantScheduleIntentForLog =
            unsupportedClinicalMatch.bcgRawContainsInfantScheduleIntent
        val mixedDomainTechMatch = detectMixedDomainTechQuery(queryForEmbedding)
        val mixedDomainHealthHintsForLog = mixedDomainTechMatch.healthHints.joinToString("|").ifBlank { "-" }
        val mixedDomainTechHintsForLog = mixedDomainTechMatch.techHints.joinToString("|").ifBlank { "-" }
        val mixedDomainClinicalHintsForLog = mixedDomainTechMatch.clinicalHints.joinToString("|").ifBlank { "-" }
        val mixedDomainGuardApplied = mixedDomainTechMatch.guardApplied
        val mixedDomainGuardReason = if (mixedDomainGuardApplied) {
            "MIXED_DOMAIN_TECH_OOD"
        } else {
            "NONE"
        }
        val vaccineFeverMatch = detectVaccineFeverGuard(
            query = queryForEmbedding,
            topResult = top1,
            topSearchableText = top1SearchableText,
            sortedResults = sorted,
            top1InformativeOverlapCount = top1InformativeOverlapCount,
            top1InformativeMetadataOverlapCount = top1InformativeMetadataOverlapCount,
            margin = margin,
        )
        val vaccineFeverQueryHintsForLog = vaccineFeverMatch.queryVaccineHints.joinToString("|").ifBlank { "-" }
        val vaccineFeverEventHintsForLog = vaccineFeverMatch.queryEventHints.joinToString("|").ifBlank { "-" }
        val vaccineFeverIntentHintsForLog = vaccineFeverMatch.queryIntentHints.joinToString("|").ifBlank { "-" }
        val vaccineFeverTop1AnchorHitsForLog = vaccineFeverMatch.top1AnchorHits.joinToString("|").ifBlank { "-" }
        val vaccineFeverProtectedSupportHitsForLog =
            vaccineFeverMatch.protectedSupportHits.joinToString("|").ifBlank { "-" }
        val vaccineFeverAftercareBridgePreference = shouldPreferVaccineFeverAftercareBridge(
            query = queryForEmbedding,
            top1 = top1,
            top1SearchableText = top1SearchableText,
            sortedResults = sorted,
            baseThreshold = minTop1Cos,
        )
        val misCAcronymRescue = detectMisCAcronymSupportRescue(
            query = queryForEmbedding,
            top1 = top1,
            top1SearchableText = top1SearchableText,
            sortedResults = sorted,
            baseThreshold = minTop1Cos,
            queryTop1EntityOverlapCount = queryTop1EntityOverlapCount,
        )
        val nutritionExactFoodPreference = detectNutritionExactFoodPreference(
            query = queryForEmbedding,
            top1 = top1,
            sortedResults = sorted,
        )
        val entityQueryHintsForLog = normalizedQueryEntityHints.joinToString("|").ifBlank { "-" }
        val entityTop1HintsForLog = normalizedTop1EntityHints.joinToString("|").ifBlank { "-" }
        val entityOverlapForLog = queryTop1EntityOverlap.joinToString("|").ifBlank { "-" }
        val softRescueApplied = top1.similarity < minTop1Cos &&
                thresholdGap <= SOFT_THRESHOLD_RESCUE_MAX_GAP &&
                avgTopK >= (minTop1Cos - SOFT_THRESHOLD_RESCUE_AVG_DELTA) &&
                queryForEmbedding.length >= SOFT_THRESHOLD_RESCUE_MIN_QUERY_LENGTH &&
                !obviousTechOod
        val shortSoftRescueApplied = isShortQuery &&
                top1.similarity < minTop1Cos &&
                thresholdGap <= SHORT_SOFT_THRESHOLD_RESCUE_MAX_GAP &&
                avgTopK >= (minTop1Cos - SHORT_SOFT_THRESHOLD_RESCUE_AVG_DELTA) &&
                !obviousTechOod &&
                (
                    anchorMatched ||
                        top1InformativeOverlapCount >= SHORT_SOFT_THRESHOLD_MIN_INFORMATIVE_OVERLAP ||
                        top1InformativeMetadataOverlapCount >= SHORT_SOFT_THRESHOLD_MIN_INFORMATIVE_OVERLAP
                    )
        val shortSoftRescueReason = when {
            !shortSoftRescueApplied -> "NONE"
            anchorMatched -> "SHORT_NEAR_THRESHOLD_ANCHOR_RESCUE"
            top1InformativeMetadataOverlapCount >= SHORT_SOFT_THRESHOLD_MIN_INFORMATIVE_OVERLAP ->
                "SHORT_NEAR_THRESHOLD_METADATA_OVERLAP_RESCUE"
            else -> "SHORT_NEAR_THRESHOLD_TEXT_OVERLAP_RESCUE"
        }
        val techOodNearThresholdGuard = obviousTechOod &&
                top1.similarity <= minTop1Cos + TECH_OOD_TOP1_DELTA &&
                avgTopK <= minTop1Cos + TECH_OOD_AVG_TOPK_DELTA &&
                (margin <= TECH_OOD_MARGIN_THRESHOLD ||
                        (relativeTop2 != null && relativeTop2 >= TECH_OOD_RELATIVE_TOP2_THRESHOLD))
        val anchorGuardApplied = isShortQuery &&
                anchorMatch.detectedLabels.isNotEmpty() &&
                !anchorMatched
        var finalDecision = "PASS"
        var dropReason = "NONE"
        var rescueReason = "NONE"
        var techOodGuardReason = "NONE"

        if (LOG_ENTITY_ANCHOR) {
            Log.i(
                TAG,
                "DIAG_ENTITY_ANCHOR query=[$queryForEmbedding] " +
                    "queryEntityHints=$entityQueryHintsForLog " +
                    "top1EntityHints=$entityTop1HintsForLog " +
                    "queryTop1EntityOverlap=$entityOverlapForLog " +
                    "queryTop1EntityOverlapCount=$queryTop1EntityOverlapCount " +
                    "queryTitleOverlapCount=$queryTitleOverlapCount " +
                    "queryTextOverlapCount=$queryTextOverlapCount " +
                    "queryMetadataOverlapCount=$queryMetadataOverlapCount " +
                    "informativeOverlapCount=$top1InformativeOverlapCount " +
                    "top1HasQueryCoreEntity=$top1HasQueryCoreEntity " +
                    "top1Source=${top1.chunk.source} " +
                    "top1ChunkId=${top1.chunk.chunkId}"
            )
        }
        if (LOG_RAG_VERBOSE) {
            Log.i(
                TAG,
                "POST query=[$queryForEmbedding] qLen=${queryForEmbedding.length} " +
                        "top1=${"%.4f".format(top1.similarity)} " +
                        "top2=${top2?.similarity?.let { "%.4f".format(it) }} " +
                        "margin=${"%.4f".format(margin)} " +
                        "baseThreshold=${"%.4f".format(minTop1Cos)} " +
                        "thresholdGap=${"%.4f".format(thresholdGap)} " +
                        "avgTopK=${"%.4f".format(avgTopK)} " +
                        "relativeTop2=${relativeTop2?.let { "%.4f".format(it) }} " +
                        "softRescueApplied=$softRescueApplied " +
                        "shortSoftRescueApplied=$shortSoftRescueApplied " +
                        "shortSoftRescueReason=$shortSoftRescueReason " +
                        "anchorGuardApplied=$anchorGuardApplied " +
                        "anchorMatched=$anchorMatched " +
                        "anchorTokens=$anchorTokensForLog " +
                        "bridgeFamilyName=$bridgeFamilyName " +
                        "bridgeFamilyGuardApplied=$bridgeFamilyGuardApplied " +
                        "bridgeFamilyGuardReason=$bridgeFamilyGuardReason " +
                        "bridgeFamilyAnchorMatched=${bridgeFamilyMatch.anchorMatched} " +
                        "bridgeFamilyAnchorTokens=$bridgeFamilyAnchorTokens " +
                        "bridgeFamilyNegativeTokens=$bridgeFamilyNegativeTokens " +
                        "unsupportedClinicalGuardApplied=$unsupportedClinicalGuardApplied " +
                        "unsupportedClinicalGuardReason=$unsupportedClinicalGuardReason " +
                        "persistentSymptomHints=$persistentSymptomHintsForLog " +
                        "medicationSafetyDrugHints=$medicationSafetyDrugHintsForLog " +
                        "medicationSafetyEventHints=$medicationSafetyEventHintsForLog " +
                        "medicationAlcoholGuardApplied=${unsupportedClinicalMatch.medicationAlcoholGuardApplied} " +
                        "medicationAlcoholHints=$medicationAlcoholHintsForLog " +
                        "vomitingDiarrheaGuardApplied=${unsupportedClinicalMatch.vomitingDiarrheaGuardApplied} " +
                        "vomitingHints=$vomitingHintsForLog " +
                        "diarrheaHints=$diarrheaHintsForLog " +
                        "gastroRedFlagAnchorHits=$gastroRedFlagAnchorHitsForLog " +
                        "bcgScheduleGuardApplied=${unsupportedClinicalMatch.bcgScheduleGuardApplied} " +
                        "bcgScheduleGuardReason=${unsupportedClinicalMatch.reason} " +
                        "bcgScheduleQueryHints=$bcgScheduleQueryHintsForLog " +
                        "bcgScheduleAgeHints=$bcgScheduleAgeHintsForLog " +
                        "bcgScheduleIntentHints=$bcgScheduleIntentHintsForLog " +
                        "bcgScheduleProtectedSupportHits=$bcgScheduleProtectedSupportHitsForLog " +
                        "bcgHardProtectedHepB=$bcgHardProtectedHepBForLog " +
                        "bcgHardBcgSchedule=$bcgHardBcgScheduleForLog " +
                        "bcgHardBcgCatchup=$bcgHardBcgCatchupForLog " +
                        "bcgHardGeneralInfantSchedule=$bcgHardGeneralInfantScheduleForLog " +
                        "bcgRawContainsBcg=$bcgRawContainsBcgForLog " +
                        "bcgRawContainsScheduleIntent=$bcgRawContainsScheduleIntentForLog " +
                        "bcgRawContainsCatchupIntent=$bcgRawContainsCatchupIntentForLog " +
                        "bcgRawContainsInfantAge=$bcgRawContainsInfantAgeForLog " +
                        "bcgRawContainsInfantScheduleIntent=$bcgRawContainsInfantScheduleIntentForLog " +
                        "qNormPreview=[$bcgQNormPreviewForLog] " +
                        "bcgScheduleTop1ChunkId=${top1.chunk.chunkId} " +
                        "bcgScheduleDecision=${unsupportedClinicalMatch.bcgScheduleDecision} " +
                        "unsupportedTop1AnchorHits=$unsupportedTop1AnchorHitsForLog " +
                        "mixedDomainGuardApplied=$mixedDomainGuardApplied " +
                        "mixedDomainGuardReason=$mixedDomainGuardReason " +
                        "mixedDomainHealthHints=$mixedDomainHealthHintsForLog " +
                        "mixedDomainTechHints=$mixedDomainTechHintsForLog " +
                        "mixedDomainClinicalHints=$mixedDomainClinicalHintsForLog " +
                        "vaccineFeverGuardApplied=${vaccineFeverMatch.guardApplied} " +
                        "vaccineFeverGuardReason=${vaccineFeverMatch.reason} " +
                        "vaccineFeverQueryHints=$vaccineFeverQueryHintsForLog " +
                        "vaccineFeverEventHints=$vaccineFeverEventHintsForLog " +
                        "vaccineFeverIntentHints=$vaccineFeverIntentHintsForLog " +
                        "vaccineFeverTop1AnchorHits=$vaccineFeverTop1AnchorHitsForLog " +
                        "vaccineFeverProtectedSupportHits=$vaccineFeverProtectedSupportHitsForLog " +
                        "vaccineFeverAftercareBridgePreferred=${vaccineFeverAftercareBridgePreference.preferred} " +
                        "vaccineFeverAftercareBridgePreferenceReason=${vaccineFeverAftercareBridgePreference.reason} " +
                        "vaccineFeverAftercareBridgeCandidateRank=${vaccineFeverAftercareBridgePreference.candidateRank ?: -1} " +
                        "vaccineFeverAftercareBridgeCandidateSim=${vaccineFeverAftercareBridgePreference.candidate?.similarity?.let { "%.4f".format(it) }} " +
                        "vaccineFeverAftercareBridgeTop1Gap=${vaccineFeverAftercareBridgePreference.candidate?.let { "%.4f".format(top1.similarity - it.similarity) }} " +
                        "vaccineFeverTop1ChunkId=${top1.chunk.chunkId} " +
                        "vaccineFeverDecision=${vaccineFeverMatch.decision} " +
                        "misCRescueApplied=${misCAcronymRescue.applied} " +
                        "misCRescueReason=${misCAcronymRescue.reason} " +
                        "misCQueryHints=${misCAcronymRescue.queryHints.joinToString("|").ifBlank { "-" }} " +
                        "misCIntentHints=${misCAcronymRescue.intentHints.joinToString("|").ifBlank { "-" }} " +
                        "misCTop1IsDirectSupport=${misCAcronymRescue.top1IsDirectSupport} " +
                        "misCTop1Acceptable=${misCAcronymRescue.top1Acceptable} " +
                        "misCTop1RejectedAsNonMisC=${misCAcronymRescue.top1RejectedAsNonMisC} " +
                        "misCTop1RejectReason=${misCAcronymRescue.top1RejectReason} " +
                        "misCDirectTop1BelowThresholdRescued=${misCAcronymRescue.directTop1BelowThresholdRescued} " +
                        "misCSupportPreferredOverNonMisCTop1=${misCAcronymRescue.supportPreferredOverNonMisCTop1} " +
                        "misCSupportSearchContinued=${misCAcronymRescue.supportSearchContinued} " +
                        "misCSupportSearchScope=${misCAcronymRescue.supportSearchScope} " +
                        "misCNormalizedQueryEntities=${misCAcronymRescue.normalizedQueryEntities.joinToString("|").ifBlank { "-" }} " +
                        "misCNormalizedTop1Entities=${misCAcronymRescue.normalizedTop1Entities.joinToString("|").ifBlank { "-" }} " +
                        "misCSupportCandidateRank=${misCAcronymRescue.candidateRank ?: -1} " +
                        "misCSupportCandidateSim=${misCAcronymRescue.candidate?.similarity?.let { "%.4f".format(it) }} " +
                        "misCSupportCandidateChunkId=${misCAcronymRescue.candidate?.chunk?.chunkId.orLogDash()} " +
                        "misCSupportCandidateTitle=[${misCAcronymRescue.candidateTitle.orLogDash()}] " +
                        "misCTop1ChunkId=${top1.chunk.chunkId} " +
                        "misCTop1Sim=${"%.4f".format(top1.similarity)} " +
                        "misCTop1Gap=${misCAcronymRescue.candidate?.let { "%.4f".format(top1.similarity - it.similarity) }} " +
                        "misCDecision=${misCAcronymRescue.decision} " +
                        "nutritionExactFoodPreferenceApplied=${nutritionExactFoodPreference.applied} " +
                        "nutritionExactFoodPreferenceReason=${nutritionExactFoodPreference.reason} " +
                        "nutritionQueryFoodHints=${nutritionExactFoodPreference.queryFoodHints.joinToString("|").ifBlank { "-" }} " +
                        "nutritionQueryNutrientHints=${nutritionExactFoodPreference.queryNutrientHints.joinToString("|").ifBlank { "-" }} " +
                        "nutritionExactCandidateRank=${nutritionExactFoodPreference.candidateRank ?: -1} " +
                        "nutritionExactCandidateSim=${nutritionExactFoodPreference.candidate?.similarity?.let { "%.4f".format(it) }} " +
                        "nutritionExactCandidateChunkId=${nutritionExactFoodPreference.candidate?.chunk?.chunkId.orLogDash()} " +
                        "nutritionExactCandidateFoodName=${nutritionExactFoodPreference.candidateFoodName.orLogDash()} " +
                        "nutritionTop1ChunkId=${top1.chunk.chunkId} " +
                        "nutritionTop1Source=${top1.chunk.source} " +
                        "nutritionTop1FoodName=${extractNutritionFoodName(top1).orLogDash()} " +
                        "nutritionTop1Gap=${nutritionExactFoodPreference.candidate?.let { "%.4f".format(top1.similarity - it.similarity) }} " +
                        "nutritionAmbiguousFoodCandidates=${nutritionExactFoodPreference.ambiguousFoodCandidates.joinToString("|").ifBlank { "-" }} " +
                        "top1InformativeOverlapCount=$top1InformativeOverlapCount " +
                        "top1InformativeMetadataOverlapCount=$top1InformativeMetadataOverlapCount " +
                        "obviousTechOod=$obviousTechOod " +
                        "techOodNearThresholdGuard=$techOodNearThresholdGuard"
            )
        }

        if (mixedDomainGuardApplied) {
            finalDecision = "DROP"
            dropReason = mixedDomainGuardReason
            if (LOG_RAG_VERBOSE) {
                Log.i(
                    TAG,
                    "POST DECISION=$finalDecision reason=$dropReason " +
                            "query=[$queryForEmbedding] qLen=${queryForEmbedding.length} " +
                            "top1=${"%.4f".format(top1.similarity)} " +
                            "mixedDomainHealthHints=$mixedDomainHealthHintsForLog " +
                            "mixedDomainTechHints=$mixedDomainTechHintsForLog " +
                            "mixedDomainClinicalHints=$mixedDomainClinicalHintsForLog"
                )
                logEvalSummary(queryForEmbedding, finalDecision, top1)
            }
            if (LOG_RAG_SUMMARY) logEvalSummary(queryForEmbedding, finalDecision, top1, dropReason)
            return emptyList()
        }

        if (unsupportedClinicalGuardApplied) {
            finalDecision = "DROP"
            dropReason = unsupportedClinicalGuardReason
            if (LOG_RAG_VERBOSE) {
                Log.i(
                    TAG,
                    "POST DECISION=$finalDecision reason=$dropReason " +
                            "query=[$queryForEmbedding] qLen=${queryForEmbedding.length} " +
                            "top1=${"%.4f".format(top1.similarity)} " +
                            "persistentSymptomHints=$persistentSymptomHintsForLog " +
                            "medicationSafetyDrugHints=$medicationSafetyDrugHintsForLog " +
                            "medicationSafetyEventHints=$medicationSafetyEventHintsForLog " +
                            "medicationAlcoholGuardApplied=${unsupportedClinicalMatch.medicationAlcoholGuardApplied} " +
                            "medicationAlcoholHints=$medicationAlcoholHintsForLog " +
                            "vomitingDiarrheaGuardApplied=${unsupportedClinicalMatch.vomitingDiarrheaGuardApplied} " +
                            "vomitingHints=$vomitingHintsForLog " +
                            "diarrheaHints=$diarrheaHintsForLog " +
                            "gastroRedFlagAnchorHits=$gastroRedFlagAnchorHitsForLog " +
                            "bcgScheduleGuardApplied=${unsupportedClinicalMatch.bcgScheduleGuardApplied} " +
                            "bcgScheduleGuardReason=${unsupportedClinicalMatch.reason} " +
                            "bcgScheduleQueryHints=$bcgScheduleQueryHintsForLog " +
                            "bcgScheduleAgeHints=$bcgScheduleAgeHintsForLog " +
                            "bcgScheduleIntentHints=$bcgScheduleIntentHintsForLog " +
                            "bcgScheduleProtectedSupportHits=$bcgScheduleProtectedSupportHitsForLog " +
                            "bcgHardProtectedHepB=$bcgHardProtectedHepBForLog " +
                            "bcgHardBcgSchedule=$bcgHardBcgScheduleForLog " +
                            "bcgHardBcgCatchup=$bcgHardBcgCatchupForLog " +
                            "bcgHardGeneralInfantSchedule=$bcgHardGeneralInfantScheduleForLog " +
                            "bcgRawContainsBcg=$bcgRawContainsBcgForLog " +
                            "bcgRawContainsScheduleIntent=$bcgRawContainsScheduleIntentForLog " +
                            "bcgRawContainsCatchupIntent=$bcgRawContainsCatchupIntentForLog " +
                            "bcgRawContainsInfantAge=$bcgRawContainsInfantAgeForLog " +
                            "bcgRawContainsInfantScheduleIntent=$bcgRawContainsInfantScheduleIntentForLog " +
                            "qNormPreview=[$bcgQNormPreviewForLog] " +
                            "bcgScheduleTop1ChunkId=${top1.chunk.chunkId} " +
                            "bcgScheduleDecision=${unsupportedClinicalMatch.bcgScheduleDecision} " +
                            "unsupportedTop1AnchorHits=$unsupportedTop1AnchorHitsForLog"
                )
                logEvalSummary(queryForEmbedding, finalDecision, top1)
            }
            if (LOG_PREF_DETAIL) {
                Log.i(TAG, "RAG_PREF guard applied=true reason=$dropReason top1=${top1.chunk.chunkId}")
            }
            if (LOG_RAG_SUMMARY) logEvalSummary(queryForEmbedding, finalDecision, top1, dropReason)
            return emptyList()
        }

        if (vaccineFeverMatch.guardApplied && vaccineFeverAftercareBridgePreference.preferred) {
            val preferredOut = buildPreferredTopResults(
                preferredCandidate = vaccineFeverAftercareBridgePreference.candidate,
                sortedResults = sorted,
                topK = topK
            )
            if (LOG_RAG_VERBOSE) {
                Log.i(
                    TAG,
                    "POST DECISION=PASS reason=NONE " +
                            "query=[$queryForEmbedding] qLen=${queryForEmbedding.length} " +
                            "top1=${"%.4f".format(top1.similarity)} " +
                            "margin=${"%.4f".format(margin)} " +
                            "vaccineFeverGuardApplied=${vaccineFeverMatch.guardApplied} " +
                            "vaccineFeverGuardReason=${vaccineFeverMatch.reason} " +
                            "vaccineFeverQueryHints=$vaccineFeverQueryHintsForLog " +
                            "vaccineFeverEventHints=$vaccineFeverEventHintsForLog " +
                            "vaccineFeverIntentHints=$vaccineFeverIntentHintsForLog " +
                            "vaccineFeverTop1AnchorHits=$vaccineFeverTop1AnchorHitsForLog " +
                            "vaccineFeverProtectedSupportHits=$vaccineFeverProtectedSupportHitsForLog " +
                            "vaccineFeverAftercareBridgePreferred=${vaccineFeverAftercareBridgePreference.preferred} " +
                            "vaccineFeverAftercareBridgePreferenceReason=${vaccineFeverAftercareBridgePreference.reason} " +
                            "vaccineFeverAftercareBridgeCandidateRank=${vaccineFeverAftercareBridgePreference.candidateRank ?: -1} " +
                            "vaccineFeverAftercareBridgeCandidateSim=${vaccineFeverAftercareBridgePreference.candidate?.similarity?.let { "%.4f".format(it) }} " +
                            "vaccineFeverAftercareBridgeTop1Gap=${vaccineFeverAftercareBridgePreference.candidate?.let { "%.4f".format(top1.similarity - it.similarity) }} " +
                            "vaccineFeverTop1ChunkId=${top1.chunk.chunkId} " +
                            "vaccineFeverDecision=PASS_BRIDGE_PREFERRED"
                )
                logEvalSummary(queryForEmbedding, "PASS", preferredOut.firstOrNull() ?: top1)
            }
            logPreferenceSummary(
                type = "vaccine_fever",
                reason = vaccineFeverAftercareBridgePreference.reason,
                candidate = vaccineFeverAftercareBridgePreference.candidate,
                rank = vaccineFeverAftercareBridgePreference.candidateRank,
                previousTop1 = top1
            )
            if (LOG_RAG_SUMMARY) logEvalSummary(queryForEmbedding, "PASS", preferredOut.firstOrNull() ?: top1)
            return preferredOut
        }

        if (vaccineFeverMatch.guardApplied) {
            finalDecision = "DROP"
            dropReason = vaccineFeverMatch.reason
            if (LOG_RAG_VERBOSE) {
                Log.i(
                    TAG,
                    "POST DECISION=$finalDecision reason=$dropReason " +
                            "query=[$queryForEmbedding] qLen=${queryForEmbedding.length} " +
                            "top1=${"%.4f".format(top1.similarity)} " +
                            "margin=${"%.4f".format(margin)} " +
                            "vaccineFeverGuardApplied=${vaccineFeverMatch.guardApplied} " +
                            "vaccineFeverGuardReason=${vaccineFeverMatch.reason} " +
                            "vaccineFeverQueryHints=$vaccineFeverQueryHintsForLog " +
                            "vaccineFeverEventHints=$vaccineFeverEventHintsForLog " +
                            "vaccineFeverIntentHints=$vaccineFeverIntentHintsForLog " +
                            "vaccineFeverTop1AnchorHits=$vaccineFeverTop1AnchorHitsForLog " +
                            "vaccineFeverProtectedSupportHits=$vaccineFeverProtectedSupportHitsForLog " +
                            "vaccineFeverAftercareBridgePreferred=${vaccineFeverAftercareBridgePreference.preferred} " +
                            "vaccineFeverAftercareBridgePreferenceReason=${vaccineFeverAftercareBridgePreference.reason} " +
                            "vaccineFeverAftercareBridgeCandidateRank=${vaccineFeverAftercareBridgePreference.candidateRank ?: -1} " +
                            "vaccineFeverAftercareBridgeCandidateSim=${vaccineFeverAftercareBridgePreference.candidate?.similarity?.let { "%.4f".format(it) }} " +
                            "vaccineFeverAftercareBridgeTop1Gap=${vaccineFeverAftercareBridgePreference.candidate?.let { "%.4f".format(top1.similarity - it.similarity) }} " +
                            "vaccineFeverTop1ChunkId=${top1.chunk.chunkId} " +
                            "vaccineFeverDecision=${vaccineFeverMatch.decision}"
                )
                logEvalSummary(queryForEmbedding, finalDecision, top1)
            }
            if (LOG_PREF_DETAIL) {
                Log.i(TAG, "RAG_PREF vaccine_fever_guard applied=true reason=$dropReason top1=${top1.chunk.chunkId}")
            }
            if (LOG_RAG_SUMMARY) logEvalSummary(queryForEmbedding, finalDecision, top1, dropReason)
            return emptyList()
        }

        if (misCAcronymRescue.applied) {
            val preferredOut = buildPreferredTopResults(
                preferredCandidate = misCAcronymRescue.candidate,
                sortedResults = sorted,
                topK = topK
            )
            if (LOG_RAG_VERBOSE) {
                Log.i(
                    TAG,
                    "POST DECISION=PASS reason=MIS_C_ACRONYM_SUPPORT_RESCUE " +
                        "query=[$queryForEmbedding] qLen=${queryForEmbedding.length} " +
                        "top1=${"%.4f".format(top1.similarity)} " +
                        "baseThreshold=${"%.4f".format(minTop1Cos)} " +
                        "thresholdGap=${"%.4f".format(thresholdGap)} " +
                        "misCRescueApplied=${misCAcronymRescue.applied} " +
                        "misCRescueReason=${misCAcronymRescue.reason} " +
                        "misCQueryHints=${misCAcronymRescue.queryHints.joinToString("|").ifBlank { "-" }} " +
                        "misCIntentHints=${misCAcronymRescue.intentHints.joinToString("|").ifBlank { "-" }} " +
                        "misCTop1IsDirectSupport=${misCAcronymRescue.top1IsDirectSupport} " +
                        "misCTop1Acceptable=${misCAcronymRescue.top1Acceptable} " +
                        "misCTop1RejectedAsNonMisC=${misCAcronymRescue.top1RejectedAsNonMisC} " +
                        "misCTop1RejectReason=${misCAcronymRescue.top1RejectReason} " +
                        "misCDirectTop1BelowThresholdRescued=${misCAcronymRescue.directTop1BelowThresholdRescued} " +
                        "misCSupportPreferredOverNonMisCTop1=${misCAcronymRescue.supportPreferredOverNonMisCTop1} " +
                        "misCSupportSearchContinued=${misCAcronymRescue.supportSearchContinued} " +
                        "misCSupportSearchScope=${misCAcronymRescue.supportSearchScope} " +
                        "misCNormalizedQueryEntities=${misCAcronymRescue.normalizedQueryEntities.joinToString("|").ifBlank { "-" }} " +
                        "misCNormalizedTop1Entities=${misCAcronymRescue.normalizedTop1Entities.joinToString("|").ifBlank { "-" }} " +
                        "misCSupportCandidateRank=${misCAcronymRescue.candidateRank ?: -1} " +
                        "misCSupportCandidateSim=${misCAcronymRescue.candidate?.similarity?.let { "%.4f".format(it) }} " +
                        "misCSupportCandidateChunkId=${misCAcronymRescue.candidate?.chunk?.chunkId.orLogDash()} " +
                        "misCSupportCandidateTitle=[${misCAcronymRescue.candidateTitle.orLogDash()}] " +
                        "misCTop1ChunkId=${top1.chunk.chunkId} " +
                        "misCTop1Sim=${"%.4f".format(top1.similarity)} " +
                        "misCTop1Gap=${misCAcronymRescue.candidate?.let { "%.4f".format(top1.similarity - it.similarity) }} " +
                        "misCDecision=${misCAcronymRescue.decision}"
                )
                logEvalSummary(queryForEmbedding, "PASS", preferredOut.firstOrNull() ?: top1)
            }
            logPreferenceSummary(
                type = "misc",
                reason = misCAcronymRescue.reason,
                candidate = misCAcronymRescue.candidate,
                rank = misCAcronymRescue.candidateRank,
                previousTop1 = top1
            )
            if (LOG_RAG_SUMMARY) logEvalSummary(queryForEmbedding, "PASS", preferredOut.firstOrNull() ?: top1, misCAcronymRescue.reason)
            return preferredOut
        }

        if (nutritionExactFoodPreference.applied && nutritionExactFoodPreference.candidate != null) {
            val preferredOut = buildPreferredTopResults(
                preferredCandidate = nutritionExactFoodPreference.candidate,
                sortedResults = sorted,
                topK = topK
            )
            if (LOG_RAG_VERBOSE) {
                Log.i(
                    TAG,
                    "POST DECISION=PASS reason=NONE " +
                        "query=[$queryForEmbedding] qLen=${queryForEmbedding.length} " +
                        "top1=${"%.4f".format(top1.similarity)} " +
                        "baseThreshold=${"%.4f".format(minTop1Cos)} " +
                        "nutritionExactFoodPreferenceApplied=${nutritionExactFoodPreference.applied} " +
                        "nutritionExactFoodPreferenceReason=${nutritionExactFoodPreference.reason} " +
                        "nutritionQueryFoodHints=${nutritionExactFoodPreference.queryFoodHints.joinToString("|").ifBlank { "-" }} " +
                        "nutritionQueryNutrientHints=${nutritionExactFoodPreference.queryNutrientHints.joinToString("|").ifBlank { "-" }} " +
                        "nutritionExactCandidateRank=${nutritionExactFoodPreference.candidateRank ?: -1} " +
                        "nutritionExactCandidateSim=${nutritionExactFoodPreference.candidate.similarity.let { "%.4f".format(it) }} " +
                        "nutritionExactCandidateChunkId=${nutritionExactFoodPreference.candidate.chunk.chunkId} " +
                        "nutritionExactCandidateFoodName=${nutritionExactFoodPreference.candidateFoodName.orLogDash()} " +
                        "nutritionTop1ChunkId=${top1.chunk.chunkId} " +
                        "nutritionTop1Source=${top1.chunk.source} " +
                        "nutritionTop1FoodName=${extractNutritionFoodName(top1).orLogDash()} " +
                        "nutritionTop1Gap=${"%.4f".format(top1.similarity - nutritionExactFoodPreference.candidate.similarity)} " +
                        "nutritionAmbiguousFoodCandidates=${nutritionExactFoodPreference.ambiguousFoodCandidates.joinToString("|").ifBlank { "-" }}"
                )
                logEvalSummary(queryForEmbedding, "PASS", preferredOut.firstOrNull() ?: top1)
            }
            logNutritionPreferenceSummary(nutritionExactFoodPreference, top1)
            if (LOG_RAG_SUMMARY) logEvalSummary(queryForEmbedding, "PASS", preferredOut.firstOrNull() ?: top1)
            return preferredOut
        }

        // (1) Threshold gate: 무관 질문이면 RAG 컨텍스트 비우기
        if (top1.similarity < minTop1Cos) {
            if (softRescueApplied || shortSoftRescueApplied) {
                rescueReason = when {
                    shortSoftRescueApplied -> shortSoftRescueReason
                    else -> "SOFT_THRESHOLD_RESCUE"
                }
                if (LOG_RAG_VERBOSE) {
                    Log.i(
                        TAG,
                        "POST DECISION=PASS reason=$dropReason rescueReason=$rescueReason " +
                                "top1=${"%.4f".format(top1.similarity)} " +
                                "baseThreshold=${"%.4f".format(minTop1Cos)} " +
                                "thresholdGap=${"%.4f".format(thresholdGap)} " +
                                "avgTopK=${"%.4f".format(avgTopK)} " +
                                "shortSoftRescueApplied=$shortSoftRescueApplied " +
                                "anchorMatched=$anchorMatched " +
                                "anchorTokens=$anchorTokensForLog"
                )
            }
            if (LOG_RAG_SUMMARY) logEvalSummary(queryForEmbedding, "PASS", top1, rescueReason)
            } else {
            finalDecision = "DROP"
            dropReason = "TOP1_BELOW_BASE"
            if (LOG_RAG_VERBOSE) {
                Log.i(
                    TAG,
                    "POST DECISION=$finalDecision reason=$dropReason " +
                                "top1=${"%.4f".format(top1.similarity)} " +
                                "baseThreshold=${"%.4f".format(minTop1Cos)} " +
                                "thresholdGap=${"%.4f".format(thresholdGap)} " +
                                "softRescueApplied=$softRescueApplied " +
                                "shortSoftRescueApplied=$shortSoftRescueApplied " +
                                "anchorMatched=$anchorMatched " +
                                "anchorTokens=$anchorTokensForLog"
                )
                logEvalSummary(queryForEmbedding, finalDecision, top1)
            }
            if (LOG_RAG_SUMMARY) logEvalSummary(queryForEmbedding, finalDecision, top1, dropReason)
            return emptyList()
            }
        }

        if (anchorGuardApplied) {
            finalDecision = "DROP"
            dropReason = "SHORT_ENTITY_ANCHOR_MISMATCH"
            if (LOG_RAG_VERBOSE) {
                Log.i(
                    TAG,
                    "POST DECISION=$finalDecision reason=$dropReason " +
                            "query=[$queryForEmbedding] qLen=${queryForEmbedding.length} " +
                            "top1=${"%.4f".format(top1.similarity)} " +
                            "anchorGuardApplied=$anchorGuardApplied " +
                            "anchorMatched=$anchorMatched " +
                            "anchorTokens=$anchorTokensForLog"
                )
                logEvalSummary(queryForEmbedding, finalDecision, top1)
            }
            if (LOG_RAG_SUMMARY) logEvalSummary(queryForEmbedding, finalDecision, top1, dropReason)
            return emptyList()
        }

        if (bridgeFamilyGuardApplied) {
            finalDecision = "DROP"
            dropReason = bridgeFamilyGuardReason
            if (LOG_RAG_VERBOSE) {
                Log.i(
                    TAG,
                    "POST DECISION=$finalDecision reason=$dropReason " +
                            "query=[$queryForEmbedding] qLen=${queryForEmbedding.length} " +
                            "top1=${"%.4f".format(top1.similarity)} " +
                            "bridgeFamilyName=$bridgeFamilyName " +
                            "bridgeFamilyGuardApplied=$bridgeFamilyGuardApplied " +
                            "bridgeFamilyAnchorMatched=${bridgeFamilyMatch.anchorMatched} " +
                            "bridgeFamilyAnchorTokens=$bridgeFamilyAnchorTokens " +
                            "bridgeFamilyNegativeTokens=$bridgeFamilyNegativeTokens"
                )
                logEvalSummary(queryForEmbedding, finalDecision, top1)
            }
            if (LOG_RAG_SUMMARY) logEvalSummary(queryForEmbedding, finalDecision, top1, dropReason)
            return emptyList()
        }

        if (techOodNearThresholdGuard) {
            finalDecision = "DROP"
            dropReason = "TECH_OOD_NEAR_THRESHOLD_AMBIGUOUS_TOPK"
            techOodGuardReason = dropReason
            if (LOG_RAG_VERBOSE) {
                Log.i(
                    TAG,
                    "POST DECISION=$finalDecision reason=$dropReason rescueReason=$rescueReason " +
                            "techOodGuardReason=$techOodGuardReason " +
                            "query=[$queryForEmbedding] qLen=${queryForEmbedding.length} " +
                            "top1=${"%.4f".format(top1.similarity)} " +
                            "baseThreshold=${"%.4f".format(minTop1Cos)} " +
                            "avgTopK=${"%.4f".format(avgTopK)} " +
                            "margin=${"%.4f".format(margin)} " +
                            "relativeTop2=${relativeTop2?.let { "%.4f".format(it) }} " +
                            "obviousTechOod=$obviousTechOod " +
                            "techOodNearThresholdGuard=$techOodNearThresholdGuard"
                )
                logEvalSummary(queryForEmbedding, finalDecision, top1)
            }
            if (LOG_RAG_SUMMARY) logEvalSummary(queryForEmbedding, finalDecision, top1, dropReason)
            return emptyList()
        }

        // (1-1) 1차 OOD gate: top1은 통과했지만 상위권 구조가 전반적으로 애매한 경우
        val shouldDropForOod = relativeTop2 != null &&
                margin < OOD_MARGIN_THRESHOLD &&
                avgTopK < (minTop1Cos - OOD_AVG_TOPK_DELTA) &&
                relativeTop2 > OOD_RELATIVE_TOP2_THRESHOLD

        if (shouldDropForOod) {
            finalDecision = "DROP"
            dropReason = "LOW_MARGIN_LOW_AVG_HIGH_RELATIVE_TOP2"
            if (LOG_RAG_VERBOSE) {
                Log.i(
                    TAG,
                    "POST DECISION=$finalDecision reason=$dropReason " +
                            "query=[$queryForEmbedding] qLen=${queryForEmbedding.length} " +
                            "top1=${"%.4f".format(top1.similarity)} " +
                            "top2=${top2?.similarity?.let { "%.4f".format(it) }} " +
                            "margin=${"%.4f".format(margin)} " +
                            "baseThreshold=${"%.4f".format(minTop1Cos)} " +
                            "avgTopK=${"%.4f".format(avgTopK)} " +
                            "relativeTop2=${relativeTop2?.let { "%.4f".format(it) }}"
                )
                logEvalSummary(queryForEmbedding, finalDecision, top1)
            }
            if (LOG_RAG_SUMMARY) logEvalSummary(queryForEmbedding, finalDecision, top1, dropReason)
            return emptyList()
        }

        // (2) Margin gate: 애매하면 WARN만 (DROP하지 않음)
        if (top2 != null && margin < MIN_TOP1_TOP2_MARGIN) {
            if (LOG_RAG_VERBOSE) Log.w(TAG, "POST WARN: margin < MIN_TOP1_TOP2_MARGIN ($margin < $MIN_TOP1_TOP2_MARGIN)")
        }

        // (3) Dedupe + Diversity
        val out = ArrayList<SearchResult>(topK)

        val usedChunkIds = HashSet<String>()
        val usedTextHash = HashSet<Int>()
        val usedGroupKeyCount = HashMap<String, Int>()
        val usedSourceCount = HashMap<String, Int>()
        var afterRelevanceFilterCount = 0
        var top1FilterDecision = "UNKNOWN"
        var top1FilterReason = "UNKNOWN"
        val triglycerideDiag = if (shouldLogTriglycerideDiag(queryForEmbedding)) {
            TriglyceridePostDiagState()
        } else {
            null
        }

        for ((index, r) in sorted.withIndex()) {
            if (out.size >= topK) break

            val chunkId = r.chunk.chunkId
            val source = r.chunk.source
            val text = r.chunk.text
            val metaJson = r.chunk.metaJson
            val parsedMeta = CitationMetadataParser.parse(
                source = source,
                chunkId = chunkId,
                metaJson = metaJson
            )
            val textForFiltering = parsedMeta.retrievalText ?: text
            val textForDisplay = parsedMeta.displayBodyText ?: text
            val candidateRank = index + 1
            val isTop1 = index == 0
            val relativeToTop1 = if (top1.similarity > 1e-12f) {
                r.similarity / top1.similarity
            } else {
                0f
            }
            val candidateMinusBase = r.similarity - minTop1Cos
            val chunkTokens = tokenizeForOverlap(textForFiltering)
            val rawQueryChunkOverlapCount = countTokenOverlap(queryTokens, chunkTokens)
            val informativeQueryChunkOverlapCount = countInformativeTokenOverlap(queryTokens, chunkTokens)
            val metadataText = buildMetadataOverlapText(parsedMeta.citationInfo)
            val metadataTokens = tokenizeForOverlap(metadataText)
            val rawQueryMetadataOverlapCount = countTokenOverlap(queryTokens, metadataTokens)
            val informativeQueryMetadataOverlapCount = countInformativeTokenOverlap(queryTokens, metadataTokens)
            val rescueByOverlapCount = informativeQueryChunkOverlapCount >= 2
            val rescueBySingleOverlapHighSim =
                informativeQueryChunkOverlapCount == 1 &&
                        r.similarity >= top1.similarity * RELEVANCE_SINGLE_OVERLAP_RESCUE_RELATIVE_FLOOR
            val rescueEligible = rescueByOverlapCount || rescueBySingleOverlapHighSim
            val shouldDropForNoOverlapLowRel = !isTop1 &&
                    !rescueEligible &&
                    informativeQueryMetadataOverlapCount == 0 &&
                    r.similarity < top1.similarity * RELEVANCE_RELATIVE_TOP1_NO_OVERLAP_FLOOR
            val shouldDropForLowRelLowAbs = !isTop1 &&
                    r.similarity < top1.similarity * RELEVANCE_RELATIVE_TOP1_FLOOR &&
                    r.similarity < minTop1Cos - RELEVANCE_ABSOLUTE_DELTA
            val shouldDropForRelevance = shouldDropForNoOverlapLowRel || shouldDropForLowRelLowAbs
            val filterDecision = if (shouldDropForRelevance) "DROP" else "KEEP"
            val filterReason = when {
                isTop1 -> "TOP1_AUTO_KEEP"
                shouldDropForNoOverlapLowRel -> "DROP_NO_OVERLAP_LOW_REL"
                shouldDropForLowRelLowAbs -> "DROP_LOW_REL_LOW_ABS"
                rescueByOverlapCount -> "OVERLAP_RESCUED_MULTI"
                rescueBySingleOverlapHighSim -> "OVERLAP_RESCUED_SINGLE_HIGH_SIM"
                else -> "PASS_RELEVANCE"
            }
            if (isTop1) {
                top1FilterDecision = filterDecision
                top1FilterReason = filterReason
            }
            if (triglycerideDiag != null && chunkId == TRIGLYCERIDE_TARGET_CHUNK_ID) {
                triglycerideDiag.targetSeenInRel = true
                triglycerideDiag.targetRelRank = candidateRank
                triglycerideDiag.targetRawSim = r.similarity
                triglycerideDiag.targetFilterDecision = filterDecision
                triglycerideDiag.targetFilterReason = filterReason
                triglycerideDiag.targetRawQueryChunkOverlapCount = rawQueryChunkOverlapCount
                triglycerideDiag.targetInformativeQueryChunkOverlapCount = informativeQueryChunkOverlapCount
                triglycerideDiag.targetRawQueryMetadataOverlapCount = rawQueryMetadataOverlapCount
                triglycerideDiag.targetInformativeQueryMetadataOverlapCount = informativeQueryMetadataOverlapCount
                triglycerideDiag.targetRescueEligible = rescueEligible
                triglycerideDiag.targetRescueByOverlapCount = rescueByOverlapCount
                triglycerideDiag.targetRescueBySingleOverlapHighSim = rescueBySingleOverlapHighSim
            }

            if (LOG_REL_RANKS) {
                Log.i(
                    TAG,
                            "REL rank=$candidateRank chunkId=$chunkId " +
                            "sim=${"%.4f".format(r.similarity)} " +
                            "relativeToTop1=${"%.4f".format(relativeToTop1)} " +
                            "candidateMinusBase=${"%.4f".format(candidateMinusBase)} " +
                            "rawQueryChunkOverlapCount=$rawQueryChunkOverlapCount " +
                            "informativeQueryChunkOverlapCount=$informativeQueryChunkOverlapCount " +
                            "rawQueryMetadataOverlapCount=$rawQueryMetadataOverlapCount " +
                            "informativeQueryMetadataOverlapCount=$informativeQueryMetadataOverlapCount " +
                            "rescueEligible=$rescueEligible " +
                            "rescueByOverlapCount=$rescueByOverlapCount " +
                            "rescueBySingleOverlapHighSim=$rescueBySingleOverlapHighSim " +
                            "filterDecision=$filterDecision filterReason=$filterReason rescueReason=$rescueReason"
                )
            }

            if (shouldDropForRelevance) continue
            afterRelevanceFilterCount++

            // dedupe: chunk_id
            if (!usedChunkIds.add(chunkId)) {
                if (triglycerideDiag != null && chunkId == TRIGLYCERIDE_TARGET_CHUNK_ID) {
                    triglycerideDiag.targetFilterDecision = "DROP"
                    triglycerideDiag.targetFilterReason = "DROP_DEDUPE_CHUNK_ID"
                }
                continue
            }

            // dedupe: 동일 텍스트
            val h = text.trim().hashCode()
            if (!usedTextHash.add(h)) {
                if (triglycerideDiag != null && chunkId == TRIGLYCERIDE_TARGET_CHUNK_ID) {
                    triglycerideDiag.targetFilterDecision = "DROP"
                    triglycerideDiag.targetFilterReason = "DROP_DEDUPE_TEXT"
                }
                continue
            }

            // diversity: source cap
            val srcCnt = usedSourceCount.getOrDefault(source, 0)
            if (srcCnt >= MAX_PER_SOURCE) {
                if (triglycerideDiag != null && chunkId == TRIGLYCERIDE_TARGET_CHUNK_ID) {
                    triglycerideDiag.targetFilterDecision = "DROP"
                    triglycerideDiag.targetFilterReason = "DROP_SOURCE_CAP"
                }
                continue
            }

            // diversity: qa/doc grouping cap
            val groupKey = parsedMeta.groupKey
            if (groupKey != null) {
                val qCnt = usedGroupKeyCount.getOrDefault(groupKey, 0)
                if (qCnt >= MAX_PER_QA_ID) {
                    if (triglycerideDiag != null && chunkId == TRIGLYCERIDE_TARGET_CHUNK_ID) {
                        triglycerideDiag.targetFilterDecision = "DROP"
                        triglycerideDiag.targetFilterReason = "DROP_GROUP_KEY_CAP"
                    }
                    continue
                }
                usedGroupKeyCount[groupKey] = qCnt + 1
            }

            usedSourceCount[source] = srcCnt + 1
            out.add(
                r.copy(
                    chunk = r.chunk.copy(
                        text = textForDisplay
                    ),
                    citationInfo = parsedMeta.citationInfo
                )
            )
            if (triglycerideDiag != null && chunkId == TRIGLYCERIDE_TARGET_CHUNK_ID) {
                triglycerideDiag.targetKeptAfterDedupe = true
                triglycerideDiag.targetFilterDecision = "KEEP"
                triglycerideDiag.targetFilterReason = "KEPT_FINAL_CANDIDATE"
            }
        }

        if (LOG_RAG_VERBOSE && triglycerideDiag != null) {
            logTriglyceridePostDiagnostics(queryForEmbedding, sorted, out, triglycerideDiag)
        }

        val finalTopKSize = out.size
        val keptCandidateCount = afterRelevanceFilterCount
        val droppedCandidateCount = sorted.size - afterRelevanceFilterCount
        val top1OnlyKept = afterRelevanceFilterCount <= 1
        val afterRelevanceFilterCountHigh = afterRelevanceFilterCount >= 5
        val afterRelevanceFilterCountLowButTop1Auto =
            afterRelevanceFilterCount <= 1 && top1FilterReason == "TOP1_AUTO_KEEP"
        val candidateMinusBase = top1.similarity - minTop1Cos
        val isLowMargin = margin < MIN_TOP1_TOP2_MARGIN
        val isNearThreshold = abs(top1.similarity - minTop1Cos) < 0.02f
        val top1AutoKeep = top1FilterReason == "TOP1_AUTO_KEEP"
        val top1AutoKeepWithoutEntityOverlap = top1AutoKeep && queryTop1EntityOverlapCount == 0
        val unrelatedTop1Source =
            (top1.chunk.source == "aihub" || top1.chunk.source == "mfds") &&
                !top1.chunk.chunkId.contains("bridge:")
        val falsePassCandidateReasons = buildList {
            if (isLowMargin) add("LOW_MARGIN")
            if (queryTop1EntityOverlapCount == 0) add("ENTITY_OVERLAP_ZERO")
            if (top1AutoKeep) add("TOP1_AUTO_KEEP")
            if (unrelatedTop1Source) add("UNRELATED_SOURCE")
            if ((relativeTop2 ?: 0f) > 0.99f) add("RELATIVE_TOP2_HIGH")
            if (queryTitleOverlapCount == 0) add("TOP1_TITLE_ENTITY_MISMATCH")
            if (afterRelevanceFilterCountHigh) add("POST_FILTER_COUNT_HIGH")
            if (isNearThreshold) add("NEAR_THRESHOLD")
        }
        val entityFalsePassCandidate =
            finalDecision == "PASS" &&
                top1AutoKeep &&
                queryTop1EntityOverlapCount == 0 &&
                (isLowMargin || (relativeTop2 ?: 0f) > 0.99f) &&
                unrelatedTop1Source &&
                !top1.chunk.chunkId.contains("bridge:") &&
                queryTitleOverlapCount == 0
        val strictQueryEntities = queryEntityHints.filter { isStrictMedicalEntityHint(it) }
        val entityAnchorMismatchProtected =
            top1.chunk.chunkId.startsWith("bridge:") ||
                top1.chunk.source == "national_health_checkup" ||
                queryTop1EntityOverlapCount > 0 ||
                top1HasQueryCoreEntity
        val mfdsGenericGuideTitle =
            top1.chunk.source == "mfds" &&
                (top1TitleText.contains("가이드") || top1TitleText.contains("안내"))
        val baseEntityAnchorMismatchCandidate =
            finalDecision == "PASS" &&
                top1AutoKeep &&
                queryTop1EntityOverlapCount == 0 &&
                !top1HasQueryCoreEntity &&
                !top1.chunk.chunkId.startsWith("bridge:") &&
                unrelatedTop1Source &&
                strictQueryEntities.isNotEmpty() &&
                !entityAnchorMismatchProtected
        val entityAnchorMismatchMode = when {
            !baseEntityAnchorMismatchCandidate -> "NONE"
            entityFalsePassCandidate || isLowMargin || (relativeTop2 ?: 0f) > 0.99f ->
                "LOW_MARGIN_ENTITY_MISMATCH"
            strictQueryEntities.any { it in setOf("네오포비아", "식품 네오포비아", "food neophobia", "neophobia") } &&
                mfdsGenericGuideTitle -> "HIGH_CONFIDENCE_RARE_ENTITY_MISMATCH"
            top1OnlyKept ||
                (afterRelevanceFilterCount <= 1 && top1AutoKeepWithoutEntityOverlap) ||
                (mfdsGenericGuideTitle && strictQueryEntities.any {
                    it in setOf("담낭", "담낭제거", "담낭 제거", "췌장염", "이명", "장중첩증", "비염")
                }) -> "HIGH_CONFIDENCE_GENERIC_ENTITY_MISMATCH"
            else -> "NONE"
        }
        val entityAnchorMismatchGuardApplied =
            baseEntityAnchorMismatchCandidate && entityAnchorMismatchMode != "NONE"
        val entityAnchorMismatchReason = if (entityAnchorMismatchGuardApplied) {
            "ENTITY_ANCHOR_MISMATCH_DROP"
        } else {
            "NONE"
        }
        if (LOG_FALSE_PASS_DIAG) {
            Log.i(
                TAG,
                "DIAG_FALSE_PASS_CANDIDATE query=[$queryForEmbedding] " +
                    "falsePassCandidate=$entityFalsePassCandidate " +
                    "falsePassCandidateReasons=${falsePassCandidateReasons.joinToString("|").ifBlank { "-" }} " +
                    "top1FilterReason=$top1FilterReason " +
                    "top1AutoKeep=$top1AutoKeep " +
                    "top1AutoKeepWithoutEntityOverlap=$top1AutoKeepWithoutEntityOverlap " +
                    "top1Source=${top1.chunk.source} " +
                    "top1ChunkId=${top1.chunk.chunkId} " +
                    "top1Title=[${top1TitleText.orLogDash()}] " +
                    "top1Citation=[${top1ParsedMeta.citationInfo?.displayLabel.orLogDash()}] " +
                    "top1Sim=${"%.4f".format(top1.similarity)} " +
                    "top2Sim=${top2?.similarity?.let { "%.4f".format(it) }} " +
                    "margin=${"%.4f".format(margin)} " +
                    "relativeTop2=${relativeTop2?.let { "%.4f".format(it) }} " +
                    "baseThreshold=${"%.4f".format(minTop1Cos)} " +
                    "candidateMinusBase=${"%.4f".format(candidateMinusBase)} " +
                    "isLowMargin=$isLowMargin " +
                    "isNearThreshold=$isNearThreshold " +
                    "afterRelevanceFilterCount=$afterRelevanceFilterCount " +
                    "finalTopKSize=$finalTopKSize " +
                    "droppedCandidateCount=$droppedCandidateCount " +
                    "keptCandidateCount=$keptCandidateCount " +
                    "top1OnlyKept=$top1OnlyKept " +
                    "afterRelevanceFilterCountHigh=$afterRelevanceFilterCountHigh " +
                    "afterRelevanceFilterCountLowButTop1Auto=$afterRelevanceFilterCountLowButTop1Auto " +
                    "entityAnchorMismatchGuardApplied=$entityAnchorMismatchGuardApplied " +
                    "entityAnchorMismatchReason=$entityAnchorMismatchReason " +
                    "entityAnchorMismatchQueryEntities=${strictQueryEntities.joinToString("|").ifBlank { "-" }} " +
                    "entityAnchorMismatchTop1Entities=$entityTop1HintsForLog " +
                    "entityAnchorMismatchOverlapCount=$queryTop1EntityOverlapCount " +
                    "entityAnchorMismatchMode=$entityAnchorMismatchMode " +
                    "entityAnchorMismatchProtected=$entityAnchorMismatchProtected"
            )
        }

        if (entityAnchorMismatchGuardApplied) {
            finalDecision = "DROP"
            dropReason = entityAnchorMismatchReason
            if (LOG_RAG_VERBOSE) {
                Log.i(
                    TAG,
                    "POST DECISION=$finalDecision reason=$dropReason " +
                        "query=[$queryForEmbedding] qLen=${queryForEmbedding.length} " +
                        "top1=${"%.4f".format(top1.similarity)} " +
                        "top2=${top2?.similarity?.let { "%.4f".format(it) }} " +
                        "margin=${"%.4f".format(margin)} " +
                        "relativeTop2=${relativeTop2?.let { "%.4f".format(it) }} " +
                        "entityAnchorMismatchGuardApplied=$entityAnchorMismatchGuardApplied " +
                        "entityAnchorMismatchReason=$entityAnchorMismatchReason " +
                        "entityAnchorMismatchQueryEntities=${strictQueryEntities.joinToString("|").ifBlank { "-" }} " +
                        "entityAnchorMismatchTop1Entities=$entityTop1HintsForLog " +
                        "entityAnchorMismatchOverlapCount=$queryTop1EntityOverlapCount " +
                        "entityAnchorMismatchMode=$entityAnchorMismatchMode " +
                        "entityAnchorMismatchProtected=$entityAnchorMismatchProtected " +
                        "top1FilterReason=$top1FilterReason " +
                        "top1AutoKeepWithoutEntityOverlap=$top1AutoKeepWithoutEntityOverlap " +
                        "afterRelevanceFilterCount=$afterRelevanceFilterCount"
                )
                logEvalSummary(queryForEmbedding, finalDecision, top1)
            }
            if (LOG_PREF_DETAIL) {
                Log.i(TAG, "RAG_PREF entity_anchor applied=true reason=$dropReason top1=${top1.chunk.chunkId}")
            }
            if (LOG_RAG_SUMMARY) logEvalSummary(queryForEmbedding, finalDecision, top1, dropReason)
            return emptyList()
        }

        val influenzaBridgeCandidateRank = out.indexOfFirst {
            it.chunk.chunkId == INFLUENZA_VACCINE_AFTERCARE_BRIDGE_CHUNK_ID
        }.takeIf { it >= 0 }?.plus(1)
        val influenzaBridgeCandidate = influenzaBridgeCandidateRank?.let { out[it - 1] }
        val influenzaBridgePreference = if (influenzaBridgeCandidate != null) {
            shouldPreferInfluenzaVaccineAftercareBridge(
                query = queryForEmbedding,
                top1 = out.firstOrNull() ?: top1,
                top1TitleText = top1TitleText,
                top1SearchableText = top1SearchableText,
                candidate = influenzaBridgeCandidate,
                baseThreshold = minTop1Cos,
            )
        } else {
            InfluenzaAftercareBridgePreferenceResult()
        }
        if (influenzaBridgePreference.preferred && influenzaBridgeCandidateRank != null && influenzaBridgeCandidateRank > 1) {
            val preferredCandidate = out.removeAt(influenzaBridgeCandidateRank - 1)
            out.add(0, preferredCandidate)
            logPreferenceSummary(
                type = "influenza_aftercare",
                reason = influenzaBridgePreference.reason,
                candidate = preferredCandidate,
                rank = influenzaBridgeCandidateRank,
                previousTop1 = top1
            )
        }

        if (LOG_RAG_VERBOSE) {
            Log.i(TAG, "POST OUT size=${out.size} sources=$usedSourceCount groups=${usedGroupKeyCount.size}")
            Log.i(
                TAG,
                "POST DECISION=$finalDecision reason=$dropReason rescueReason=$rescueReason " +
                        "techOodGuardReason=$techOodGuardReason " +
                        "query=[$queryForEmbedding] qLen=${queryForEmbedding.length} " +
                        "top1=${"%.4f".format(top1.similarity)} " +
                        "top2=${top2?.similarity?.let { "%.4f".format(it) }} " +
                        "margin=${"%.4f".format(margin)} " +
                        "baseThreshold=${"%.4f".format(minTop1Cos)} " +
                        "thresholdGap=${"%.4f".format(thresholdGap)} " +
                        "avgTopK=${"%.4f".format(avgTopK)} " +
                        "relativeTop2=${relativeTop2?.let { "%.4f".format(it) }} " +
                        "softRescueApplied=$softRescueApplied " +
                        "shortSoftRescueApplied=$shortSoftRescueApplied " +
                        "shortSoftRescueReason=$shortSoftRescueReason " +
                        "anchorGuardApplied=$anchorGuardApplied " +
                        "anchorMatched=$anchorMatched " +
                        "anchorTokens=$anchorTokensForLog " +
                        "bridgeFamilyName=$bridgeFamilyName " +
                        "bridgeFamilyGuardApplied=$bridgeFamilyGuardApplied " +
                        "bridgeFamilyGuardReason=$bridgeFamilyGuardReason " +
                        "bridgeFamilyAnchorMatched=${bridgeFamilyMatch.anchorMatched} " +
                        "bridgeFamilyAnchorTokens=$bridgeFamilyAnchorTokens " +
                        "bridgeFamilyNegativeTokens=$bridgeFamilyNegativeTokens " +
                        "unsupportedClinicalGuardApplied=$unsupportedClinicalGuardApplied " +
                        "unsupportedClinicalGuardReason=$unsupportedClinicalGuardReason " +
                        "persistentSymptomHints=$persistentSymptomHintsForLog " +
                        "medicationSafetyDrugHints=$medicationSafetyDrugHintsForLog " +
                        "medicationSafetyEventHints=$medicationSafetyEventHintsForLog " +
                        "medicationAlcoholGuardApplied=${unsupportedClinicalMatch.medicationAlcoholGuardApplied} " +
                        "medicationAlcoholHints=$medicationAlcoholHintsForLog " +
                        "vomitingDiarrheaGuardApplied=${unsupportedClinicalMatch.vomitingDiarrheaGuardApplied} " +
                        "vomitingHints=$vomitingHintsForLog " +
                        "diarrheaHints=$diarrheaHintsForLog " +
                        "gastroRedFlagAnchorHits=$gastroRedFlagAnchorHitsForLog " +
                        "unsupportedTop1AnchorHits=$unsupportedTop1AnchorHitsForLog " +
                        "mixedDomainGuardApplied=$mixedDomainGuardApplied " +
                        "mixedDomainGuardReason=$mixedDomainGuardReason " +
                        "mixedDomainHealthHints=$mixedDomainHealthHintsForLog " +
                        "mixedDomainTechHints=$mixedDomainTechHintsForLog " +
                        "mixedDomainClinicalHints=$mixedDomainClinicalHintsForLog " +
                        "vaccineFeverGuardApplied=${vaccineFeverMatch.guardApplied} " +
                        "vaccineFeverGuardReason=${vaccineFeverMatch.reason} " +
                        "vaccineFeverQueryHints=$vaccineFeverQueryHintsForLog " +
                        "vaccineFeverEventHints=$vaccineFeverEventHintsForLog " +
                        "vaccineFeverIntentHints=$vaccineFeverIntentHintsForLog " +
                        "vaccineFeverTop1AnchorHits=$vaccineFeverTop1AnchorHitsForLog " +
                        "vaccineFeverProtectedSupportHits=$vaccineFeverProtectedSupportHitsForLog " +
                        "vaccineFeverAftercareBridgePreferred=${vaccineFeverAftercareBridgePreference.preferred} " +
                        "vaccineFeverAftercareBridgePreferenceReason=${vaccineFeverAftercareBridgePreference.reason} " +
                        "vaccineFeverAftercareBridgeCandidateRank=${vaccineFeverAftercareBridgePreference.candidateRank ?: -1} " +
                        "vaccineFeverAftercareBridgeCandidateSim=${vaccineFeverAftercareBridgePreference.candidate?.similarity?.let { "%.4f".format(it) }} " +
                        "vaccineFeverAftercareBridgeTop1Gap=${vaccineFeverAftercareBridgePreference.candidate?.let { "%.4f".format(top1.similarity - it.similarity) }} " +
                        "vaccineFeverTop1ChunkId=${top1.chunk.chunkId} " +
                        "vaccineFeverDecision=${vaccineFeverMatch.decision} " +
                        "misCRescueApplied=${misCAcronymRescue.applied} " +
                        "misCRescueReason=${misCAcronymRescue.reason} " +
                        "misCQueryHints=${misCAcronymRescue.queryHints.joinToString("|").ifBlank { "-" }} " +
                        "misCIntentHints=${misCAcronymRescue.intentHints.joinToString("|").ifBlank { "-" }} " +
                        "misCTop1IsDirectSupport=${misCAcronymRescue.top1IsDirectSupport} " +
                        "misCTop1Acceptable=${misCAcronymRescue.top1Acceptable} " +
                        "misCTop1RejectedAsNonMisC=${misCAcronymRescue.top1RejectedAsNonMisC} " +
                        "misCTop1RejectReason=${misCAcronymRescue.top1RejectReason} " +
                        "misCDirectTop1BelowThresholdRescued=${misCAcronymRescue.directTop1BelowThresholdRescued} " +
                        "misCSupportPreferredOverNonMisCTop1=${misCAcronymRescue.supportPreferredOverNonMisCTop1} " +
                        "misCSupportSearchContinued=${misCAcronymRescue.supportSearchContinued} " +
                        "misCSupportSearchScope=${misCAcronymRescue.supportSearchScope} " +
                        "misCNormalizedQueryEntities=${misCAcronymRescue.normalizedQueryEntities.joinToString("|").ifBlank { "-" }} " +
                        "misCNormalizedTop1Entities=${misCAcronymRescue.normalizedTop1Entities.joinToString("|").ifBlank { "-" }} " +
                        "misCSupportCandidateRank=${misCAcronymRescue.candidateRank ?: -1} " +
                        "misCSupportCandidateSim=${misCAcronymRescue.candidate?.similarity?.let { "%.4f".format(it) }} " +
                        "misCSupportCandidateChunkId=${misCAcronymRescue.candidate?.chunk?.chunkId.orLogDash()} " +
                        "misCSupportCandidateTitle=[${misCAcronymRescue.candidateTitle.orLogDash()}] " +
                        "misCTop1ChunkId=${top1.chunk.chunkId} " +
                        "misCTop1Sim=${"%.4f".format(top1.similarity)} " +
                        "misCTop1Gap=${misCAcronymRescue.candidate?.let { "%.4f".format(top1.similarity - it.similarity) }} " +
                        "misCDecision=${misCAcronymRescue.decision} " +
                        "entityFalsePassCandidate=$entityFalsePassCandidate " +
                        "entityFalsePassReasons=${falsePassCandidateReasons.joinToString("|").ifBlank { "-" }} " +
                        "entityOverlapCount=$queryTop1EntityOverlapCount " +
                        "top1AutoKeepWithoutEntityOverlap=$top1AutoKeepWithoutEntityOverlap " +
                        "entityAnchorMismatchGuardApplied=$entityAnchorMismatchGuardApplied " +
                        "entityAnchorMismatchReason=$entityAnchorMismatchReason " +
                        "influenzaAftercareBridgePreferred=${influenzaBridgePreference.preferred} " +
                        "influenzaAftercareBridgePreferenceReason=${influenzaBridgePreference.reason} " +
                        "influenzaAftercareBridgeCandidateRank=${influenzaBridgeCandidateRank ?: -1} " +
                        "influenzaAftercareBridgeCandidateSim=${influenzaBridgeCandidate?.similarity?.let { "%.4f".format(it) }} " +
                        "influenzaAftercareBridgeTop1Gap=${influenzaBridgeCandidate?.let { "%.4f".format(top1.similarity - it.similarity) }} " +
                        "nutritionExactFoodPreferenceApplied=${nutritionExactFoodPreference.applied} " +
                        "nutritionExactFoodPreferenceReason=${nutritionExactFoodPreference.reason} " +
                        "nutritionQueryFoodHints=${nutritionExactFoodPreference.queryFoodHints.joinToString("|").ifBlank { "-" }} " +
                        "nutritionQueryNutrientHints=${nutritionExactFoodPreference.queryNutrientHints.joinToString("|").ifBlank { "-" }} " +
                        "nutritionExactCandidateRank=${nutritionExactFoodPreference.candidateRank ?: -1} " +
                        "nutritionExactCandidateSim=${nutritionExactFoodPreference.candidate?.similarity?.let { "%.4f".format(it) }} " +
                        "nutritionExactCandidateChunkId=${nutritionExactFoodPreference.candidate?.chunk?.chunkId.orLogDash()} " +
                        "nutritionExactCandidateFoodName=${nutritionExactFoodPreference.candidateFoodName.orLogDash()} " +
                        "nutritionTop1ChunkId=${top1.chunk.chunkId} " +
                        "nutritionTop1Source=${top1.chunk.source} " +
                        "nutritionTop1FoodName=${extractNutritionFoodName(top1).orLogDash()} " +
                        "nutritionTop1Gap=${nutritionExactFoodPreference.candidate?.let { "%.4f".format(top1.similarity - it.similarity) }} " +
                        "nutritionAmbiguousFoodCandidates=${nutritionExactFoodPreference.ambiguousFoodCandidates.joinToString("|").ifBlank { "-" }} " +
                        "obviousTechOod=$obviousTechOod " +
                        "techOodNearThresholdGuard=$techOodNearThresholdGuard " +
                        "afterRelevanceFilterCount=$afterRelevanceFilterCount"
            )
            logEvalSummary(queryForEmbedding, finalDecision, out.firstOrNull() ?: top1)
        }
        if (LOG_RAG_SUMMARY) logEvalSummary(queryForEmbedding, finalDecision, out.firstOrNull() ?: top1, dropReason)

        return out
    }

    /**
     * ✅ 길이 기반 threshold
     * - 짧은 질문: 키워드성 → 무관 질문이 고점으로 튀는 경우가 있어서 더 엄격(0.82)
     * - 긴 질문: 정보가 많아 매칭이 안정적 → 약간 완화(0.78)
     */
    private fun minTop1CosForQuery(query: String): Float {
        val q = query.trim()
        if (q.isEmpty()) return MIN_TOP1_COS_SHORT
        return if (q.length <= SHORT_QUERY_CHAR_THRESHOLD) MIN_TOP1_COS_SHORT else MIN_TOP1_COS_LONG
    }

    fun augmentSearchResultPrompt(userMessage: String, relevant: List<SearchResult>): String {
        if (relevant.isEmpty()) return userMessage

        val context = relevant.joinToString("\n") { r ->
            val t = r.chunk.text
            val trimmed =
                if (t.length > RagConfig.PROMPT_MAX_CHARS) t.take(RagConfig.PROMPT_MAX_CHARS) + "..." else t
            "[${r.chunk.source}] $trimmed"
        }

        return """Context:
$context

Q: $userMessage
"""
    }

    // ---- llamacppondevice 호환 API ----
    suspend fun retrieveRelevantChunks(
        query: String,
        topK: Int = RagConfig.DEFAULT_TOP_K,
        shouldCancel: (() -> Boolean)? = null
    ): List<DocumentChunk> = withContext(Dispatchers.IO) {
        retrieveRelevantHits(query, topK, shouldCancel).map { it.chunk }
    }

    suspend fun retrieveRelevantHits(
        query: String,
        topK: Int = RagConfig.DEFAULT_TOP_K,
        shouldCancel: (() -> Boolean)? = null
    ): List<RagSearchHit> = withContext(Dispatchers.IO) {
        retrieveRelevantHitsWithPreview(query, topK, shouldCancel).hits
    }

    suspend fun retrieveRelevantHitsWithPreview(
        query: String,
        topK: Int = RagConfig.DEFAULT_TOP_K,
        shouldCancel: (() -> Boolean)? = null,
        allowLexicalFastPath: Boolean = false
    ): RagRetrievalResult = withContext(Dispatchers.IO) {
        val seedResults = retrieveSearchResultSet(
            query,
            topK,
            shouldCancel,
            allowLexicalFastPath = allowLexicalFastPath
        )
        val seedHits = seedResults.hits.map { result ->
            result.toRagSearchHit()
        }
        val seedCandidateHits = seedResults.candidates.map { result ->
            result.toRagSearchHit()
        }
        // Keep the default RAG retrieval output identical to the ragonly app's seed-pack
        // search. User PDF indexing remains available through separate APIs, but it must
        // not perturb the built-in pack ranking used by Agent / LLM-with-RAG evaluation.
        val hits = seedHits
            .distinctBy { Triple(it.chunk.documentName, it.chunk.chunkIndex, it.chunk.text) }
            .take(topK)
        val candidateHits = (hits + seedCandidateHits)
            .distinctBy { Triple(it.chunk.documentName, it.chunk.chunkIndex, it.chunk.text) }
            .take(maxOf(topK, 3))
        RagRetrievalResult(
            hits = hits,
            candidateHits = candidateHits
        )
    }

    suspend fun retrieveRelevantHitsWithUserDocuments(
        query: String,
        topK: Int = RagConfig.DEFAULT_TOP_K,
        shouldCancel: (() -> Boolean)? = null
    ): RagRetrievalResult = withContext(Dispatchers.IO) {
        val seedResults = retrieveSearchResultSet(query, topK, shouldCancel)
        val seedHits = seedResults.hits.map { result ->
            result.toRagSearchHit()
        }
        val seedCandidateHits = seedResults.candidates.map { result ->
            result.toRagSearchHit()
        }
        val userHits = retrieveUserDocumentHits(query, topK, shouldCancel)
        val hits = (seedHits + userHits)
            .distinctBy { Triple(it.chunk.documentName, it.chunk.chunkIndex, it.chunk.text) }
            .sortedByDescending { it.score }
            .take(topK)
        val candidateHits = (hits + seedCandidateHits + userHits)
            .distinctBy { Triple(it.chunk.documentName, it.chunk.chunkIndex, it.chunk.text) }
            .sortedByDescending { it.score }
            .take(maxOf(topK, 3))
        RagRetrievalResult(
            hits = hits,
            candidateHits = candidateHits
        )
    }

    private fun SearchResult.toRagSearchHit(): RagSearchHit {
        val citation = citationInfo ?: parseCitationInfo(this).citationInfo
        return RagSearchHit(
            chunk = toDocumentChunk(citation),
            score = similarity,
            source = chunk.source,
            chunkId = chunk.chunkId,
            citationInfo = citation
        )
    }

    private suspend fun retrieveUserDocumentHits(
        query: String,
        topK: Int,
        shouldCancel: (() -> Boolean)?
    ): List<RagSearchHit> = withContext(Dispatchers.IO) {
        val userChunks = userChunkDao.getAllChunks()
        if (userChunks.isEmpty()) return@withContext emptyList()
        if (!embeddingManager.isModelDownloaded()) return@withContext emptyList()

        embeddingManager.withModelLoaded {
            throwIfCancelled(shouldCancel, "user-doc-before-embedding")
            val queryEmbedding = embeddingManager.getEmbedding(query)
            userChunks.mapIndexedNotNull { index, chunk ->
                if (index % 32 == 0) {
                    throwIfCancelled(shouldCancel, "user-doc-rank-$index")
                }
                if (chunk.embedding.size != queryEmbedding.size) {
                    null
                } else {
                    RagSearchHit(
                        chunk = chunk,
                        score = VectorSimilarity.cosineSimilarity(queryEmbedding, chunk.embedding),
                        source = "USER_PDF",
                        chunkId = "user_pdf:${chunk.documentName}:${chunk.chunkIndex}"
                    )
                }
            }
                .sortedByDescending { it.score }
                .take(topK)
        }
    }

    fun buildRagSynthesisPrompt(
        userMessage: String,
        relevantChunks: List<DocumentChunk>,
        additionalContext: String = ""
    ): String {
        val finalLanguage = if (containsKorean(userMessage)) "Korean" else "English"
        val evidenceBlock = buildEvidenceBlock(relevantChunks)
        val extraContextBlock = additionalContext
            .trim()
            .takeIf { it.isNotBlank() }
            ?.let { context ->
                """
Additional context:
$context

""".trimIndent()
            }
            .orEmpty()

        return """
You are an on-device AI assistant.
Use only the retrieved evidence to answer the user's question.
Do not repeat or paraphrase the full question.
Do not output QA-style labels such as "질문:", "설명:", "Q:", "A:", "B:", "보기:", or "정답:".
Write one concise direct answer.
If the retrieved evidence is insufficient or does not match the question, say that briefly.
Response language: $finalLanguage.

User question:
$userMessage

$extraContextBlock${if (evidenceBlock.isBlank()) "Retrieved evidence:\n- No reliable evidence retrieved." else "Retrieved evidence:\n$evidenceBlock"}

Answer:
""".trimIndent()
    }

    fun augmentPrompt(userMessage: String, relevantChunks: List<DocumentChunk>): String {
        return buildRagSynthesisPrompt(
            userMessage = userMessage,
            relevantChunks = relevantChunks
        )
    }

    fun buildPromptEvidence(relevantChunks: List<DocumentChunk>): String {
        return buildEvidenceBlock(relevantChunks)
            .ifBlank { "- No reliable evidence retrieved." }
    }

    fun setRagEnabled(enabled: Boolean) {
        _isRagEnabled.value = enabled
        Log.i(TAG, "RAG ${if (enabled) "enabled" else "disabled"}")
    }

    fun isEmbeddingModelDownloaded(): Boolean = embeddingManager.isModelDownloaded()

    fun restoreEmbeddingModelIfAvailable(): Boolean = embeddingManager.restoreModelIfAvailable()

    fun ensureEmbeddingModelBackupIfPresent(): Boolean = embeddingManager.ensureModelBackupIfPresent()

    fun getEmbeddingModelFileForState(): File = embeddingManager.modelFileForState()

    fun isEmbeddingModelLoaded(): Boolean = embeddingManager.isModelLoaded()
    fun downloadEmbeddingModel(): Flow<DownloadState> = embeddingManager.downloadEmbeddingModel()

    suspend fun deleteEmbeddingModel(): Boolean = withContext(Dispatchers.IO) { embeddingManager.deleteModel() }
    suspend fun loadEmbeddingModel(): Boolean = withContext(Dispatchers.IO) { embeddingManager.loadModel() }

    fun unloadEmbeddingModel() {
        seedScope.launch {
            try {
                embeddingManager.unloadModel()
            } catch (t: Throwable) {
                Log.e(TAG, "unloadEmbeddingModel failed", t)
            }
        }
    }

    suspend fun unloadEmbeddingModelNow(reason: String = "manual") = withContext(Dispatchers.IO) {
        embeddingManager.unloadModelNow(reason)
    }

    suspend fun indexDocument(
        pdfUri: Uri,
        onProgress: ((documentName: String, currentChunk: Int, totalChunks: Int) -> Unit)? = null
    ) = withContext(Dispatchers.IO) {
        try {
            _isIndexing.value = true
            if (!embeddingManager.isModelDownloaded()) {
                throw IllegalStateException("임베딩 모델이 다운로드되지 않았습니다. 잠시 후 다시 시도해주세요.")
            }

            embeddingManager.withModelLoaded {
                val chunks = documentProcessor.processDocument(pdfUri, onProgress)
                if (chunks.isNotEmpty()) {
                    userChunkDao.insertChunks(chunks)
                    Log.i(TAG, "Indexed ${chunks.size} chunks from ${chunks.first().documentName}")
                }
            }
        } finally {
            _isIndexing.value = false
        }
    }

    suspend fun deleteDocument(documentName: String) = withContext(Dispatchers.IO) {
        userChunkDao.deleteChunksByDocument(documentName)
        Log.i(TAG, "Deleted user RAG document: $documentName")
    }

    suspend fun deleteAllDocuments() = withContext(Dispatchers.IO) {
        userChunkDao.deleteAllChunks()
        Log.i(TAG, "Deleted all user RAG documents")
    }

    fun getDocumentNames(): Flow<List<String>> = combine(
        userChunkDao.getDocumentNames(),
        flow { emit(getPackDocumentNames()) }
    ) { userNames, packNames ->
        (userNames + packNames)
            .mapNotNull { sanitizeDocumentName(it) }
            .distinct()
            .sorted()
    }.flowOn(Dispatchers.IO)

    suspend fun getChunkCount(documentName: String): Int = withContext(Dispatchers.IO) {
        userChunkDao.getChunkCountByDocument(documentName)
    }

    suspend fun getTotalChunkCount(): Int = withContext(Dispatchers.IO) {
        userChunkDao.getTotalChunkCount() + getPackChunkCount()
    }

    suspend fun resetRagDataForDev() = withContext(Dispatchers.IO) {
        userChunkDao.deleteAllChunks()
        val dir = File(appContext.filesDir, "rag_seed")
        dir.deleteRecursively()
        seedPackLoader.invalidateCache()
        seedPackLoader.ensureSeedPackReady()
        Log.i(TAG, "RAG data reset (user documents + seed pack cache)")
    }

    fun destroy() {
        seedScope.launch {
            try {
                embeddingManager.destroy()
            } catch (t: Throwable) {
                Log.e(TAG, "embeddingManager.destroy failed", t)
            } finally {
                seedScope.cancel()
            }
        }
    }

    private suspend fun getPackDocumentNames(): List<String> {
        val manifest = seedPackLoader.ensureSeedPackReady() ?: return emptyList()
        val dbFile = seedPackLoader.getSeedDbFile(manifest)
        if (!dbFile.exists()) return emptyList()

        val names = mutableListOf<String>()
        val db = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
        try {
            db.rawQuery(
                """
                SELECT DISTINCT source
                FROM document_chunks
                WHERE source IS NOT NULL
                  AND TRIM(source) != ''
                  AND LOWER(TRIM(source)) != 'null'
                ORDER BY source
                """.trimIndent(),
                null
            ).use { c ->
                while (c.moveToNext()) {
                    sanitizeDocumentName(c.getString(0))?.let { names.add(it) }
                }
            }
        } finally {
            db.close()
        }
        return names
    }

    private fun sanitizeDocumentName(name: String?): String? {
        val cleaned = name?.trim().orEmpty()
        return cleaned.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
    }

    private suspend fun getPackChunkCount(): Int {
        val manifest = seedPackLoader.ensureSeedPackReady() ?: return 0
        val dbFile = seedPackLoader.getSeedDbFile(manifest)
        if (!dbFile.exists()) return 0

        val db = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
        return try {
            db.rawQuery("SELECT COUNT(*) FROM document_chunks", null).use { c ->
                if (c.moveToFirst()) c.getInt(0) else 0
            }
        } finally {
            db.close()
        }
    }

    private fun SearchResult.toDocumentChunk(citationInfoOverride: CitationInfo? = null): DocumentChunk {
        val citation = citationInfoOverride ?: citationInfo ?: parseCitationInfo(this).citationInfo
        val documentName = citation?.displayLabel
            ?: citation?.title
            ?: chunk.source
        return DocumentChunk(
            documentName = documentName,
            chunkIndex = parseChunkIndexFromPackId(chunk.chunkId),
            text = chunk.text,
            embedding = FloatArray(0),
            createdAt = chunk.createdAt ?: System.currentTimeMillis()
        )
    }

    private fun parseChunkIndexFromPackId(chunkId: String): Int {
        val parts = chunkId.split(":")
        return parts.lastOrNull()?.toIntOrNull() ?: 0
    }

    private fun buildEvidenceBlock(relevantChunks: List<DocumentChunk>): String {
        return relevantChunks.asSequence()
            .map { chunk -> normalizeChunkForEvidence(chunk.text) }
            .filter { it.isNotBlank() }
            .distinct()
            .take(3)
            .mapIndexed { index, evidence -> "${index + 1}. $evidence" }
            .joinToString("\n")
    }

    private fun normalizeChunkForEvidence(text: String): String {
        if (text.isBlank()) return ""

        var normalized = text.replace(Regex("\\s+"), " ").trim()

        val explanationMarkers = listOf("설명:", "해설:", "답변:", "정답:", "Answer:", "A:")
        explanationMarkers.firstOrNull { marker -> normalized.contains(marker) }?.let { marker ->
            normalized = normalized.substringAfter(marker).trim()
        }

        normalized = normalized
            .replace(Regex("""^(질문|문항|question|q)\s*:\s*""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""^(설명|해설|답변|정답|answer|a)\s*:\s*""", RegexOption.IGNORE_CASE), "")
            .trim()

        if (normalized.length > RagConfig.PROMPT_MAX_CHARS) {
            normalized = normalized.take(RagConfig.PROMPT_MAX_CHARS) + "..."
        }

        return normalized
    }

    private suspend fun throwIfCancelled(shouldCancel: (() -> Boolean)?, stage: String) {
        currentCoroutineContext().ensureActive()
        if (shouldCancel?.invoke() == true) {
            throw CancellationException("RAG cancelled at $stage")
        }
    }

    private fun containsKorean(text: String): Boolean {
        return text.any { ch -> ch in '\uAC00'..'\uD7A3' }
    }

    // ==============================
    // Utils
    // ==============================

    private fun l2NormFloat16Blob(blob: ByteArray, little: Boolean): Double {
        var sum = 0.0
        var off = 0
        while (off + 1 < blob.size) {
            val b0 = blob[off].toInt() and 0xFF
            val b1 = blob[off + 1].toInt() and 0xFF
            val half = if (little) (b0 or (b1 shl 8)) else (b1 or (b0 shl 8))
            val f = halfToFloat(half).toDouble()
            sum += f * f
            off += 2
        }
        return kotlin.math.sqrt(sum)
    }

    private fun vectorNorm(values: FloatArray): Double {
        var sum = 0.0
        values.forEach { value ->
            val d = value.toDouble()
            sum += d * d
        }
        return sqrt(sum)
    }

    private fun halfToFloat(hbits: Int): Float {
        val s = (hbits ushr 15) and 0x1
        val e = (hbits ushr 10) and 0x1F
        val f = hbits and 0x3FF

        val outBits = when (e) {
            0 -> {
                if (f == 0) {
                    s shl 31
                } else {
                    var mant = f
                    var exp = -14
                    while ((mant and 0x400) == 0) {
                        mant = mant shl 1
                        exp -= 1
                    }
                    mant = mant and 0x3FF
                    val e32 = exp + 127
                    val f32 = mant shl 13
                    (s shl 31) or (e32 shl 23) or f32
                }
            }
            31 -> {
                (s shl 31) or 0x7F800000 or (f shl 13)
            }
            else -> {
                val e32 = (e - 15) + 127
                (s shl 31) or (e32 shl 23) or (f shl 13)
            }
        }
        return Float.fromBits(outBits)
    }

    private fun tokenizeForOverlap(text: String?): Set<String> {
        if (text.isNullOrBlank()) return emptySet()
        return text
            .lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .split(Regex("\\s+"))
            .asSequence()
            .map { it.trim() }
            .filter { it.length >= 2 }
            .toSet()
    }

    private fun countTokenOverlap(queryTokens: Set<String>, candidateTokens: Set<String>): Int {
        if (queryTokens.isEmpty() || candidateTokens.isEmpty()) return 0
        return queryTokens.count { it in candidateTokens }
    }

    private fun countInformativeTokenOverlap(queryTokens: Set<String>, candidateTokens: Set<String>): Int {
        if (queryTokens.isEmpty() || candidateTokens.isEmpty()) return 0
        return queryTokens
            .asSequence()
            .filterNot { it in GENERIC_OVERLAP_TOKENS }
            .count { it in candidateTokens }
    }

    private fun extractEntityHints(text: String?): List<String> {
        if (text.isNullOrBlank()) return emptyList()
        val normalized = normalizeForAliasMatch(text)
        val tokens = tokenizeForOverlap(text)
        val knownHints = ENTITY_DIAG_KNOWN_HINTS.filter { hint ->
            normalized.contains(normalizeForAliasMatch(hint))
        }
        val tokenHints = tokens.filter { token ->
            token !in ENTITY_DIAG_GENERIC_HINTS &&
                token !in GENERIC_OVERLAP_TOKENS &&
                (token == "bcg" || token == "hbv" || token.length >= 3)
        }
        return (knownHints + tokenHints)
            .map { normalizeEntityHintForComparison(it) }
            .distinct()
    }

    private fun normalizeEntityHintForComparison(hint: String): String {
        val normalized = normalizeForAliasMatch(hint)
        return when {
            normalized in setOf(
                "mis c",
                "mis-c",
                "misc",
                "다기관염증증후군",
                "다기관 염증 증후군",
                "소아 다기관염증증후군",
                "소아 다기관 염증 증후군",
                "multisystem inflammatory syndrome"
            ) -> "mis-c"
            else -> normalized
        }
    }

    private fun isStrictMedicalEntityHint(hint: String): Boolean {
        val normalizedHint = normalizeForAliasMatch(hint)
        return STRICT_MEDICAL_ENTITY_HINTS.any { strictHint ->
            normalizeForAliasMatch(strictHint) == normalizedHint
        }
    }

    private fun buildMetadataOverlapText(citationInfo: com.example.llamacppondevice.rag.data.CitationInfo?): String {
        if (citationInfo == null) return ""
        return listOfNotNull(
            citationInfo.displayLabel,
            citationInfo.displaySubLabel
        ).joinToString(" ")
    }

    private fun buildAnchorSearchText(
        result: SearchResult,
        parsedMeta: CitationMetadataParser.ParseResult = parseCitationInfo(result)
    ): String {
        return listOfNotNull(
            metaString(result, "display_title"),
            parsedMeta.citationInfo?.displayLabel,
            parsedMeta.citationInfo?.displaySubLabel,
            parsedMeta.retrievalText,
            parsedMeta.evidenceText,
            result.chunk.text
        ).joinToString(" ")
    }

    private fun isObviousTechOodQuery(queryTokens: Set<String>): Boolean {
        return queryTokens.count { it in OBVIOUS_TECH_OOD_TOKENS } >= 2
    }

    private fun shouldLogTriglycerideDiag(query: String): Boolean {
        val normalized = normalizeForAliasMatch(query)
        return normalized.contains("중성지방이 높게 나왔는데 운동을 해야 하나요") ||
            (normalized.contains("중성지방") && normalized.contains("운동"))
    }

    private fun isTriglycerideTrackedChunk(chunkId: String): Boolean {
        return chunkId == TRIGLYCERIDE_TARGET_CHUNK_ID ||
            chunkId == TRIGLYCERIDE_COMPETITOR_CHUNK_ID ||
            chunkId in TRIGLYCERIDE_SUPPORT_CHUNK_IDS
    }

    private fun logTriglycerideRawDiagnostics(
        queryForEmbedding: String,
        manifest: SeedRagLoader.PackManifest,
        dbFile: File,
        scanned: Int,
        rawResults: List<SearchResult>,
        queryNorm: Double,
        docNorms: Map<String, Double>,
        trackedSims: Map<String, Float>,
        allSims: List<Float>,
    ) {
        val target = rawResultSnapshot(rawResults, TRIGLYCERIDE_TARGET_CHUNK_ID, trackedSims, allSims)
        val competitor = rawResultSnapshot(rawResults, TRIGLYCERIDE_COMPETITOR_CHUNK_ID, trackedSims, allSims)
        val targetMinusCompetitor = if (target.similarity != null && competitor.similarity != null) {
            target.similarity - competitor.similarity
        } else {
            null
        }
        val top3 = rawResults.take(3).joinToString(" | ") { result ->
            "${result.chunk.chunkId}:${"%.4f".format(result.similarity)}"
        }.ifBlank { "-" }

        Log.i(
            TAG,
            "DIAG_TRIGLYCERIDE_DB filename=${manifest.dbFileName} " +
                "dbPath=${dbFile.absolutePath} dbSha256=${manifest.dbSha256.orLogDash()} rowCount=$scanned"
        )
        Log.i(
            TAG,
            "DIAG_TRIGLYCERIDE_EMBEDDING embed_model_id=${manifest.embedModelId} " +
                "dim=${manifest.embedDim} normalize=${manifest.normalize} dtype=${manifest.vectorDtype} " +
                "byteorder=${manifest.vectorByteorder} queryNorm=${"%.6f".format(queryNorm)} " +
                "targetDocNorm=${docNorms[TRIGLYCERIDE_TARGET_CHUNK_ID]?.let { "%.6f".format(it) }} " +
                "competitorDocNorm=${docNorms[TRIGLYCERIDE_COMPETITOR_CHUNK_ID]?.let { "%.6f".format(it) }}"
        )
        Log.i(
            TAG,
            "DIAG_TRIGLYCERIDE_RAW query=[$queryForEmbedding] scanned=$scanned " +
                "rawTop=$top3 rawTop1=${rawResults.getOrNull(0)?.chunk?.chunkId.orLogDash()} " +
                "rawTop1Sim=${rawResults.getOrNull(0)?.similarity?.let { "%.6f".format(it) }} " +
                "rawTop2=${rawResults.getOrNull(1)?.chunk?.chunkId.orLogDash()} " +
                "rawTop2Sim=${rawResults.getOrNull(1)?.similarity?.let { "%.6f".format(it) }} " +
                "rawTop3=${rawResults.getOrNull(2)?.chunk?.chunkId.orLogDash()} " +
                "rawTop3Sim=${rawResults.getOrNull(2)?.similarity?.let { "%.6f".format(it) }}"
        )
        Log.i(
            TAG,
            "DIAG_TRIGLYCERIDE_TARGET chunkId=$TRIGLYCERIDE_TARGET_CHUNK_ID " +
                "rawRank=${target.fullRank.orLogMissingRank()} rawCandidateRank=${target.candidateRank.orLogMissingRank()} " +
                "rawSim=${target.similarity?.let { "%.6f".format(it) }} " +
                "inTop10=${target.isInTop(10)} inTop20=${target.isInTop(20)} inTop50=${target.isInTop(50)}"
        )
        Log.i(
            TAG,
            "DIAG_TRIGLYCERIDE_COMPETITOR chunkId=$TRIGLYCERIDE_COMPETITOR_CHUNK_ID " +
                "rawRank=${competitor.fullRank.orLogMissingRank()} rawCandidateRank=${competitor.candidateRank.orLogMissingRank()} " +
                "rawSim=${competitor.similarity?.let { "%.6f".format(it) }} " +
                "inTop10=${competitor.isInTop(10)} inTop20=${competitor.isInTop(20)} inTop50=${competitor.isInTop(50)}"
        )
        TRIGLYCERIDE_SUPPORT_CHUNK_IDS.forEach { supportChunkId ->
            val support = rawResultSnapshot(rawResults, supportChunkId, trackedSims, allSims)
            Log.i(
                TAG,
                "DIAG_TRIGLYCERIDE_SUPPORT chunkId=$supportChunkId " +
                    "rawRank=${support.fullRank.orLogMissingRank()} rawCandidateRank=${support.candidateRank.orLogMissingRank()} " +
                    "rawSim=${support.similarity?.let { "%.6f".format(it) }} " +
                    "inTop10=${support.isInTop(10)} inTop20=${support.isInTop(20)} inTop50=${support.isInTop(50)}"
            )
        }
        Log.i(
            TAG,
            "DIAG_TRIGLYCERIDE_DELTA targetMinusCompetitor=${targetMinusCompetitor?.let { "%.6f".format(it) }}"
        )
    }

    private fun logTriglyceridePostDiagnostics(
        queryForEmbedding: String,
        sorted: List<SearchResult>,
        finalResults: List<SearchResult>,
        diag: TriglyceridePostDiagState,
    ) {
        val targetFinalRank = finalResults.indexOfFirst { it.chunk.chunkId == TRIGLYCERIDE_TARGET_CHUNK_ID }
            .takeIf { it >= 0 }
            ?.plus(1)
        val finalTop3 = finalResults.take(3).joinToString(" | ") { result ->
            "${result.chunk.chunkId}:${"%.4f".format(result.similarity)}"
        }.ifBlank { "-" }
        Log.i(
            TAG,
            "DIAG_TRIGLYCERIDE_POST query=[$queryForEmbedding] " +
                "targetSeenInCandidates=${sorted.any { it.chunk.chunkId == TRIGLYCERIDE_TARGET_CHUNK_ID }} " +
                "targetSeenInRel=${diag.targetSeenInRel} targetRelRank=${diag.targetRelRank.orLogMissingRank()} " +
                "targetFilterDecision=${diag.targetFilterDecision} targetFilterReason=${diag.targetFilterReason} " +
                "targetRawQueryChunkOverlapCount=${diag.targetRawQueryChunkOverlapCount} " +
                "targetInformativeQueryChunkOverlapCount=${diag.targetInformativeQueryChunkOverlapCount} " +
                "targetRawQueryMetadataOverlapCount=${diag.targetRawQueryMetadataOverlapCount} " +
                "targetInformativeQueryMetadataOverlapCount=${diag.targetInformativeQueryMetadataOverlapCount} " +
                "targetRescueEligible=${diag.targetRescueEligible} " +
                "targetRescueByOverlapCount=${diag.targetRescueByOverlapCount} " +
                "targetRescueBySingleOverlapHighSim=${diag.targetRescueBySingleOverlapHighSim}"
        )
        Log.i(
            TAG,
            "DIAG_TRIGLYCERIDE_FINAL finalTop1=${finalResults.getOrNull(0)?.chunk?.chunkId.orLogDash()} " +
                "finalTop1Sim=${finalResults.getOrNull(0)?.similarity?.let { "%.6f".format(it) }} " +
                "finalTop3=$finalTop3 targetKept=${targetFinalRank != null} " +
                "targetFinalRank=${targetFinalRank.orLogMissingRank()} " +
                "targetKeptAfterDedupe=${diag.targetKeptAfterDedupe}"
        )
    }

    private fun rawResultSnapshot(
        rawResults: List<SearchResult>,
        chunkId: String,
        trackedSims: Map<String, Float>,
        allSims: List<Float>,
    ): RawResultSnapshot {
        val index = rawResults.indexOfFirst { it.chunk.chunkId == chunkId }
        val candidateRank = if (index >= 0) index + 1 else null
        val similarity = trackedSims[chunkId] ?: rawResults.getOrNull(index)?.similarity
        val fullRank = similarity?.let { sim ->
            allSims.count { it > sim } + 1
        }
        return RawResultSnapshot(
            fullRank = fullRank,
            candidateRank = candidateRank,
            similarity = similarity
        )
    }

    private fun detectShortQueryAnchorMatch(query: String, candidateText: String): AnchorMatchResult {
        val normalizedQuery = normalizeForAliasMatch(query)
        val normalizedCandidate = normalizeForAliasMatch(candidateText)
        val detectedRules = SHORT_QUERY_ANCHOR_RULES.filter { rule ->
            rule.aliases.any { alias -> normalizedQuery.contains(normalizeForAliasMatch(alias)) }
        }
        val matched = detectedRules.any { rule ->
            rule.aliases.any { alias -> normalizedCandidate.contains(normalizeForAliasMatch(alias)) }
        }
        return AnchorMatchResult(
            detectedLabels = detectedRules.map { it.label },
            matched = matched
        )
    }

    private fun detectBridgeFamilyMatch(query: String, topResult: SearchResult): BridgeFamilyMatchResult {
        val normalizedQuery = normalizeForAliasMatch(query)
        val normalizedChunkId = normalizeForAliasMatch(topResult.chunk.chunkId)
        val rule = BRIDGE_FAMILY_RULES.firstOrNull { familyRule ->
            familyRule.chunkIdHints.any { hint -> normalizedChunkId.contains(normalizeForAliasMatch(hint)) }
        } ?: return BridgeFamilyMatchResult()

        val matchedAnchors = rule.positiveAnchors.filter { normalizedQuery.contains(normalizeForAliasMatch(it)) }
        val negativeHits = rule.negativeAnchors.filter { normalizedQuery.contains(normalizeForAliasMatch(it)) }
        return BridgeFamilyMatchResult(
            familyName = rule.familyName,
            applies = true,
            anchorMatched = matchedAnchors.isNotEmpty(),
            matchedAnchors = matchedAnchors,
            negativeHits = negativeHits,
        )
    }

    private fun detectVaccineFeverGuard(
        query: String,
        topResult: SearchResult,
        topSearchableText: String,
        sortedResults: List<SearchResult>,
        top1InformativeOverlapCount: Int,
        top1InformativeMetadataOverlapCount: Int,
        margin: Float,
    ): VaccineFeverMatchResult {
        val normalizedQuery = normalizeForAliasMatch(query)
        val queryTokens = tokenizeForOverlap(query)
        val vaccineHints = matchHintAliases(normalizedQuery, queryTokens, VACCINE_FEVER_QUERY_VACCINE_HINTS)
        val eventHints = matchHintAliases(normalizedQuery, queryTokens, VACCINE_FEVER_QUERY_EVENT_HINTS)
        val intentHints = matchHintAliases(normalizedQuery, queryTokens, VACCINE_FEVER_QUERY_INTENT_HINTS)
        val colloquialShortQuery = query.trim().length <= SHORT_QUERY_CHAR_THRESHOLD
        val queryDetected = vaccineHints.isNotEmpty() &&
            eventHints.isNotEmpty() &&
            (intentHints.isNotEmpty() || colloquialShortQuery)

        if (!queryDetected) {
            return VaccineFeverMatchResult(
                queryVaccineHints = vaccineHints,
                queryEventHints = eventHints,
                queryIntentHints = intentHints,
                decision = "NOT_VACCINE_FEVER_QUERY",
            )
        }

        val topTokens = tokenizeForOverlap(topSearchableText)
        val normalizedTopText = normalizeForAliasMatch(topSearchableText)
        val top1AnchorHits = matchHintAliases(
            normalizedTopText,
            topTokens,
            VACCINE_FEVER_SUPPORT_ANCHOR_HINTS
        )
        val topVaccineHits = matchHintAliases(
            normalizedTopText,
            topTokens,
            VACCINE_FEVER_QUERY_VACCINE_HINTS
        )
        val topEventOrCareHits = matchHintAliases(
            normalizedTopText,
            topTokens,
            VACCINE_FEVER_QUERY_EVENT_HINTS + VACCINE_FEVER_QUERY_INTENT_HINTS +
                setOf("해열진통제", "아세트아미노펜", "파라세타몰", "이상반응", "의사", "약사", "상담")
        )
        val protectedTop1 = isProtectedVaccineFeverSupport(topResult)
        val top1HasSupport = protectedTop1 || (topVaccineHits.isNotEmpty() && topEventOrCareHits.isNotEmpty())
        val protectedSupportHits = sortedResults
            .take(RAW_CANDIDATES)
            .filter { isProtectedVaccineFeverSupport(it) }
            .map { it.chunk.chunkId }
            .distinct()
        val top1LooksLikeKnownNoise = isKnownVaccineFeverNoise(topResult, topSearchableText)
        val top1HasNoOverlap = top1InformativeOverlapCount == 0 && top1InformativeMetadataOverlapCount == 0
        val ambiguousTop = margin < MIN_TOP1_TOP2_MARGIN
        val shouldDrop = !top1HasSupport &&
            (
                top1LooksLikeKnownNoise ||
                    (top1HasNoOverlap && ambiguousTop) ||
                    (top1HasNoOverlap && protectedSupportHits.isNotEmpty() && margin < OOD_MARGIN_THRESHOLD)
                )

        val reason = when {
            !shouldDrop -> "NONE"
            top1LooksLikeKnownNoise -> "VACCINE_FEVER_ANCHOR_MISMATCH"
            else -> "VACCINE_FEVER_UNSUPPORTED"
        }

        return VaccineFeverMatchResult(
            guardApplied = shouldDrop,
            reason = reason,
            queryVaccineHints = vaccineHints,
            queryEventHints = eventHints,
            queryIntentHints = intentHints,
            top1AnchorHits = top1AnchorHits,
            protectedSupportHits = protectedSupportHits,
            decision = if (shouldDrop) "DROP" else "PASS_OR_CONTINUE",
        )
    }

    private fun shouldPreferVaccineFeverAftercareBridge(
        query: String,
        top1: SearchResult,
        top1SearchableText: String,
        sortedResults: List<SearchResult>,
        baseThreshold: Float,
    ): VaccineFeverAftercareBridgePreferenceResult {
        val normalizedQuery = normalizeForAliasMatch(query)
        val queryTokens = tokenizeForOverlap(query)
        val vaccineHints = matchHintAliases(normalizedQuery, queryTokens, VACCINE_FEVER_QUERY_VACCINE_HINTS)
        val eventHints = matchHintAliases(normalizedQuery, queryTokens, VACCINE_FEVER_QUERY_EVENT_HINTS)
        val intentHints = matchHintAliases(normalizedQuery, queryTokens, VACCINE_FEVER_QUERY_INTENT_HINTS)
        val colloquialShortQuery = query.trim().length <= SHORT_QUERY_CHAR_THRESHOLD
        val isVaccineFeverQuery = vaccineHints.isNotEmpty() &&
            eventHints.isNotEmpty() &&
            (intentHints.isNotEmpty() || colloquialShortQuery)
        if (!isVaccineFeverQuery || isProtectedVaccineFeverSupport(top1)) {
            return VaccineFeverAftercareBridgePreferenceResult()
        }

        val topTokens = tokenizeForOverlap(top1SearchableText)
        val normalizedTop1Text = normalizeForAliasMatch(top1SearchableText)
        val topVaccineHits = matchHintAliases(normalizedTop1Text, topTokens, VACCINE_FEVER_QUERY_VACCINE_HINTS)
        val topEventOrCareHits = matchHintAliases(
            normalizedTop1Text,
            topTokens,
            VACCINE_FEVER_QUERY_EVENT_HINTS + VACCINE_FEVER_QUERY_INTENT_HINTS +
                setOf("해열진통제", "아세트아미노펜", "파라세타몰", "이상반응", "의사", "약사", "상담")
        )
        val top1HasAftercareSupport = topVaccineHits.isNotEmpty() && topEventOrCareHits.isNotEmpty()
        if (top1HasAftercareSupport) {
            return VaccineFeverAftercareBridgePreferenceResult()
        }

        val rankedCandidate = sortedResults
            .take(RAW_CANDIDATES)
            .withIndex()
            .filter { (_, result) -> isPreferredVaccineFeverAftercareCandidate(result) }
            .sortedWith(
                compareBy<IndexedValue<SearchResult>> {
                    if (it.value.chunk.chunkId in VACCINE_FEVER_AFTERCARE_BRIDGE_CHUNK_IDS) 0 else 1
                }.thenBy { it.index }
            )
            .firstOrNull()
            ?: return VaccineFeverAftercareBridgePreferenceResult()

        val candidate = rankedCandidate.value
        val candidateRank = rankedCandidate.index + 1
        val simGap = top1.similarity - candidate.similarity
        val simRatio = if (top1.similarity > 1e-12f) candidate.similarity / top1.similarity else 0f
        val preferred = candidate.similarity >= baseThreshold ||
            simGap <= 0.015f ||
            simRatio >= 0.98f
        val reason = when {
            !preferred -> "NONE"
            candidate.similarity >= baseThreshold -> "VACCINE_FEVER_AFTERCARE_BRIDGE_PREFERRED_BASE_THRESHOLD"
            simGap <= 0.015f -> "VACCINE_FEVER_AFTERCARE_BRIDGE_PREFERRED_CLOSE_GAP"
            simRatio >= 0.98f -> "VACCINE_FEVER_AFTERCARE_BRIDGE_PREFERRED_ANCHOR_MISMATCH"
            else -> "NONE"
        }

        return VaccineFeverAftercareBridgePreferenceResult(
            preferred = preferred,
            reason = reason,
            candidate = candidate,
            candidateRank = candidateRank,
        )
    }

    private fun isPreferredVaccineFeverAftercareCandidate(result: SearchResult): Boolean {
        return result.chunk.chunkId in VACCINE_FEVER_AFTERCARE_BRIDGE_CHUNK_IDS ||
            isProtectedVaccineFeverSupport(result)
    }

    private fun buildPreferredTopResults(
        preferredCandidate: SearchResult?,
        sortedResults: List<SearchResult>,
        topK: Int,
    ): List<SearchResult> {
        if (preferredCandidate == null) return emptyList()
        return (listOf(preferredCandidate) + sortedResults.filter {
            it.chunk.chunkId != preferredCandidate.chunk.chunkId
        }).take(topK)
    }

    private fun shouldPreferInfluenzaVaccineAftercareBridge(
        query: String,
        top1: SearchResult,
        top1TitleText: String,
        top1SearchableText: String,
        candidate: SearchResult,
        baseThreshold: Float,
    ): InfluenzaAftercareBridgePreferenceResult {
        val normalizedQuery = normalizeForAliasMatch(query)
        val normalizedTop1Text = normalizeForAliasMatch("$top1TitleText $top1SearchableText")
        val hasFluHint = listOf("독감").any { normalizedQuery.contains(normalizeForAliasMatch(it)) }
        val hasVaccineHint = listOf("백신", "예방접종", "주사", "맞고", "접종 후").any {
            normalizedQuery.contains(normalizeForAliasMatch(it))
        }
        val hasEventHint = listOf("아프", "몸살", "근육통", "열", "발열", "이상반응").any {
            normalizedQuery.contains(normalizeForAliasMatch(it))
        }
        val hasAftercareIntent = listOf("병원", "어떻게", "괜찮", "해야", "대처", "상담").any {
            normalizedQuery.contains(normalizeForAliasMatch(it))
        }
        val isAftercareIntent = hasFluHint && hasVaccineHint && hasEventHint && hasAftercareIntent

        val top1IsBenefitIntent =
            top1.chunk.chunkId == "aihub:필수_611561:000:01" ||
                listOf("독감 백신 접종의 이점", "왜 맞아야", "접종 이점", "맞아야 하는 이유").any {
                    normalizedTop1Text.contains(normalizeForAliasMatch(it))
                }
        val top1HasAftercareAnchor = listOf("아프", "몸살", "근육통", "발열", "열", "이상반응", "병원", "상담", "의사", "약사").any {
            normalizedTop1Text.contains(normalizeForAliasMatch(it))
        }
        val wrongIntentTop1 = top1IsBenefitIntent && !top1HasAftercareAnchor

        val simGap = top1.similarity - candidate.similarity
        val simRatio = if (top1.similarity > 1e-12f) candidate.similarity / top1.similarity else 0f
        val bridgeCloseEnough =
            simGap <= 0.005f ||
                simRatio >= 0.99f ||
                candidate.similarity >= baseThreshold

        val shouldPrefer =
            isAftercareIntent &&
                !top1.chunk.chunkId.startsWith("bridge:") &&
                wrongIntentTop1 &&
                bridgeCloseEnough

        val reason = when {
            !shouldPrefer -> "NONE"
            simGap <= 0.005f -> "INFLUENZA_VACCINE_AFTERCARE_BRIDGE_PREFERRED_CLOSE_GAP"
            simRatio >= 0.99f -> "INFLUENZA_VACCINE_AFTERCARE_BRIDGE_PREFERRED_HIGH_RATIO"
            else -> "INFLUENZA_VACCINE_AFTERCARE_BRIDGE_PREFERRED_BASE_THRESHOLD"
        }
        return InfluenzaAftercareBridgePreferenceResult(
            preferred = shouldPrefer,
            reason = reason,
        )
    }

    private fun detectNutritionExactFoodPreference(
        query: String,
        top1: SearchResult,
        sortedResults: List<SearchResult>,
    ): NutritionExactFoodPreferenceResult {
        val normalizedQuery = normalizeForAliasMatch(query)
        val queryNutrientHints = collectNutritionNutrientHints(normalizedQuery)
        if (queryNutrientHints.isEmpty()) {
            return NutritionExactFoodPreferenceResult(reason = "NOT_NUTRITION_FACT_QUERY")
        }
        if (isBroadNutritionAdviceQuery(normalizedQuery)) {
            return NutritionExactFoodPreferenceResult(
                reason = "NOT_NUTRITION_FACT_QUERY",
                queryNutrientHints = queryNutrientHints,
            )
        }

        val rankedNutritionCandidates = sortedResults
            .take(RAW_CANDIDATES)
            .withIndex()
            .mapNotNull { indexed ->
                val result = indexed.value
                if (result.chunk.source != "nutrition") return@mapNotNull null
                val foodName = extractNutritionFoodName(result) ?: return@mapNotNull null
                val normalizedFoodName = normalizeFoodNameForMatch(foodName)
                if (normalizedFoodName.isBlank()) return@mapNotNull null
                if (!queryHasExactFoodName(normalizedQuery, normalizedFoodName)) return@mapNotNull null
                NutritionFoodCandidate(
                    result = result,
                    rank = indexed.index + 1,
                    foodName = foodName,
                    normalizedFoodName = normalizedFoodName,
                )
            }

        if (rankedNutritionCandidates.isEmpty()) {
            val hasNutritionCandidate = sortedResults.take(RAW_CANDIDATES).any { it.chunk.source == "nutrition" }
            return NutritionExactFoodPreferenceResult(
                reason = if (hasNutritionCandidate) "NUTRITION_NO_EXACT_FOOD_MATCH" else "NO_NUTRITION_CANDIDATE",
                queryNutrientHints = queryNutrientHints,
            )
        }

        val maxFoodNameLength = rankedNutritionCandidates.maxOf { it.normalizedFoodName.length }
        val longestCandidates = rankedNutritionCandidates
            .filter { it.normalizedFoodName.length == maxFoodNameLength }
        val distinctLongestNames = longestCandidates.map { it.normalizedFoodName }.distinct()
        if (distinctLongestNames.size > 1) {
            return NutritionExactFoodPreferenceResult(
                reason = "NUTRITION_AMBIGUOUS_FOOD_MATCH",
                queryNutrientHints = queryNutrientHints,
                queryFoodHints = longestCandidates.map { it.foodName }.distinct(),
                ambiguousFoodCandidates = longestCandidates.map { it.foodName }.distinct(),
            )
        }

        val bestCandidate = longestCandidates.maxBy { it.result.similarity }
        val top1Gap = top1.similarity - bestCandidate.result.similarity
        val closeEnough = bestCandidate.result.similarity >= NUTRITION_EXACT_MIN_SIM &&
            top1Gap <= NUTRITION_EXACT_MAX_TOP1_GAP
        val reason = when {
            !closeEnough -> "NUTRITION_EXACT_CANDIDATE_NOT_CLOSE_ENOUGH"
            rankedNutritionCandidates.any { it.normalizedFoodName.length < maxFoodNameLength } ->
                "NUTRITION_LONGEST_FOOD_MATCH"
            else -> "NUTRITION_EXACT_FOOD_MATCH"
        }

        return NutritionExactFoodPreferenceResult(
            applied = closeEnough,
            reason = reason,
            queryNutrientHints = queryNutrientHints,
            queryFoodHints = listOf(bestCandidate.foodName),
            candidate = bestCandidate.result,
            candidateRank = bestCandidate.rank,
            candidateFoodName = bestCandidate.foodName,
        )
    }

    private fun collectNutritionNutrientHints(normalizedQuery: String): List<String> {
        return NUTRITION_FACT_INTENT_HINTS.filter { hint ->
            normalizedQuery.contains(normalizeForAliasMatch(hint))
        }
    }

    private fun isBroadNutritionAdviceQuery(normalizedQuery: String): Boolean {
        return NUTRITION_BROAD_ADVICE_HINTS.any { hint ->
            normalizedQuery.contains(normalizeForAliasMatch(hint))
        }
    }

    private fun extractNutritionFoodName(result: SearchResult): String? {
        if (result.chunk.source != "nutrition") return null
        val parsedMeta = parseCitationInfo(result)
        return firstNonBlank(
            metaString(result, "food_name"),
            metaString(result, "food_name_norm"),
            stripNutritionTitlePrefix(metaString(result, "display_title")),
            stripNutritionTitlePrefix(metaString(result, "title")),
            stripNutritionTitlePrefix(parsedMeta.citationInfo?.title),
            stripNutritionTitlePrefix(parsedMeta.citationInfo?.displayLabel),
            extractNutritionFoodNameFromText(result.chunk.text),
        )
    }

    private fun stripNutritionTitlePrefix(value: String?): String? {
        val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return text
            .removePrefix("식품영양성분:")
            .removePrefix("식품영양성분")
            .trim()
            .takeIf { it.isNotEmpty() }
    }

    private fun extractNutritionFoodNameFromText(text: String): String? {
        val match = Regex("""\[식품영양성분]\s*([^(]+)""").find(text) ?: return null
        return match.groupValues.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun normalizeFoodNameForMatch(foodName: String): String {
        return normalizeForAliasMatch(foodName)
    }

    private fun queryHasExactFoodName(normalizedQuery: String, normalizedFoodName: String): Boolean {
        if (normalizedQuery.isBlank() || normalizedFoodName.isBlank()) return false
        return " $normalizedQuery ".contains(" $normalizedFoodName ")
    }

    private fun detectMisCAcronymSupportRescue(
        query: String,
        top1: SearchResult,
        top1SearchableText: String,
        sortedResults: List<SearchResult>,
        baseThreshold: Float,
        queryTop1EntityOverlapCount: Int,
    ): MisCAcronymSupportRescueResult {
        val qLower = query.lowercase(Locale.ROOT)
        val qCompact = qLower.replace("\\s+".toRegex(), "")
        val qAlphaNum = qLower.replace(Regex("[^\\p{L}\\p{N}]+"), "")
        val normalizedQuery = normalizeForAliasMatch(query)

        val queryHints = collectMisCQueryHints(qLower, qCompact, qAlphaNum, normalizedQuery)
        val intentHints = matchContainsHints(normalizedQuery, MIS_C_QUERY_INTENT_HINTS)
        val relationExclusionHints = matchContainsHints(normalizedQuery, MIS_C_RELATION_EXCLUSION_HINTS)
        val normalizedQueryEntities = extractEntityHints(query).map { normalizeEntityHintForComparison(it) }.distinct()
        val normalizedTop1Entities = extractEntityHints(
            listOfNotNull(
                top1.chunk.chunkId,
                top1.chunk.source,
                displayTitleForResult(top1),
                top1SearchableText,
                top1.chunk.metaJson
            ).joinToString(" ")
        ).map { normalizeEntityHintForComparison(it) }.distinct()
        val isMisCQuery = queryHints.isNotEmpty() && intentHints.isNotEmpty()
        if (!isMisCQuery || relationExclusionHints.isNotEmpty()) {
            return MisCAcronymSupportRescueResult(
                queryHints = queryHints,
                intentHints = intentHints,
                normalizedQueryEntities = normalizedQueryEntities,
                normalizedTop1Entities = normalizedTop1Entities,
                decision = if (relationExclusionHints.isNotEmpty()) "RELATION_QUERY_EXCLUDED" else "NOT_MIS_C_RESCUE_QUERY",
            )
        }

        val top1RejectReason = detectNonMisCDiseaseRejectReason(top1SearchableText)
        val top1RejectedAsNonMisC = top1RejectReason != "NONE"
        val top1IsDirectSupport = !top1RejectedAsNonMisC && isDirectMisCSupportCandidate(top1)
        val top1Acceptable = top1IsDirectSupport
        val top1IsEntityMismatchNoise =
            queryTop1EntityOverlapCount == 0 &&
                !top1IsDirectSupport
        val top1BelowBase = top1.similarity < baseThreshold
        if (top1Acceptable && top1BelowBase && top1.similarity >= MIS_C_DIRECT_SUPPORT_MIN_SIM) {
            return MisCAcronymSupportRescueResult(
                applied = true,
                reason = "MIS_C_ACRONYM_SUPPORT_RESCUE",
                queryHints = queryHints,
                intentHints = intentHints,
                top1IsDirectSupport = top1IsDirectSupport,
                top1Acceptable = top1Acceptable,
                directTop1BelowThresholdRescued = true,
                supportSearchScope = "DIRECT_TOP1",
                normalizedQueryEntities = normalizedQueryEntities,
                normalizedTop1Entities = normalizedTop1Entities,
                candidate = top1,
                candidateRank = 1,
                candidateTitle = displayTitleForResult(top1),
                decision = "PASS_RESCUED_DIRECT_TOP1",
            )
        }
        if (top1Acceptable) {
            return MisCAcronymSupportRescueResult(
                queryHints = queryHints,
                intentHints = intentHints,
                top1IsDirectSupport = top1IsDirectSupport,
                top1Acceptable = top1Acceptable,
                normalizedQueryEntities = normalizedQueryEntities,
                normalizedTop1Entities = normalizedTop1Entities,
                decision = "TOP1_ALREADY_ACCEPTABLE",
            )
        }

        val rankedCandidate = sortedResults
            .take(RAW_CANDIDATES)
            .withIndex()
            .filter { (_, result) ->
                isDirectMisCSupportCandidate(result)
            }
            .sortedWith(
                compareBy<IndexedValue<SearchResult>> {
                    if (it.value.chunk.chunkId in MIS_C_KNOWN_SUPPORT_CHUNK_IDS) 0 else 1
                }.thenByDescending { it.value.similarity }
            )
            .firstOrNull()
            ?: return MisCAcronymSupportRescueResult(
                queryHints = queryHints,
                intentHints = intentHints,
                top1IsDirectSupport = top1IsDirectSupport,
                top1Acceptable = top1Acceptable,
                top1RejectedAsNonMisC = top1RejectedAsNonMisC,
                top1RejectReason = top1RejectReason,
                supportSearchContinued = true,
                supportSearchScope = "RAW_TOP_$RAW_CANDIDATES",
                normalizedQueryEntities = normalizedQueryEntities,
                normalizedTop1Entities = normalizedTop1Entities,
                decision = "NO_DIRECT_SUPPORT_CANDIDATE",
            )

        val candidate = rankedCandidate.value
        val candidateRank = rankedCandidate.index + 1
        val knownSupport = candidate.chunk.chunkId in MIS_C_KNOWN_SUPPORT_CHUNK_IDS
        val minCandidateSim =
            if (knownSupport) MIS_C_KNOWN_SUPPORT_MIN_SIM else MIS_C_GENERIC_SUPPORT_MIN_SIM
        val simGap = top1.similarity - candidate.similarity
        val simRatio = if (top1.similarity > 1e-12f) candidate.similarity / top1.similarity else 0f
        val diagnosisLikeMisCQuery = queryHints.isNotEmpty() &&
            listOf("발열", "발진", "코로나").any { hint -> normalizedQuery.contains(normalizeForAliasMatch(hint)) } &&
            normalizedQuery.contains("아이")
        val supportPreferredOverNonMisCTop1 =
            knownSupport &&
                candidate.similarity >= MIS_C_KNOWN_SUPPORT_MIN_SIM &&
                diagnosisLikeMisCQuery &&
                top1RejectedAsNonMisC
        val supportAboveBasePreferredOverRejectedTop1 =
            top1RejectedAsNonMisC &&
                top1RejectReason in setOf(
                    "NON_MIS_C_DISEASE_GPA",
                    "NON_MIS_C_DISEASE_ROSEOLA",
                    "NON_MIS_C_DISEASE_16P12",
                    "NO_CANONICAL_MIS_C_SURFACE"
                ) &&
                candidate.similarity >= baseThreshold
        val closeEnough = simGap <= 0.02f ||
            simRatio >= 0.97f ||
            top1BelowBase ||
            supportPreferredOverNonMisCTop1 ||
            supportAboveBasePreferredOverRejectedTop1
        val candidateStrongEnough = candidate.similarity >= minCandidateSim
        val shouldRescue = candidateStrongEnough && closeEnough
        val candidateTitle = displayTitleForResult(candidate)

        return MisCAcronymSupportRescueResult(
            applied = shouldRescue,
            reason = if (shouldRescue) "MIS_C_ACRONYM_SUPPORT_RESCUE" else "NONE",
            queryHints = queryHints,
            intentHints = intentHints,
            top1IsDirectSupport = top1IsDirectSupport,
            top1Acceptable = top1Acceptable,
            top1RejectedAsNonMisC = top1RejectedAsNonMisC,
            top1RejectReason = top1RejectReason,
            supportSearchContinued = true,
            supportSearchScope = "RAW_TOP_$RAW_CANDIDATES",
            supportPreferredOverNonMisCTop1 =
                (supportPreferredOverNonMisCTop1 || supportAboveBasePreferredOverRejectedTop1) && shouldRescue,
            normalizedQueryEntities = normalizedQueryEntities,
            normalizedTop1Entities = normalizedTop1Entities,
            candidate = candidate,
            candidateRank = candidateRank,
            candidateTitle = candidateTitle,
            decision = when {
                !shouldRescue -> "SUPPORT_CANDIDATE_NOT_CLOSE_ENOUGH"
                supportAboveBasePreferredOverRejectedTop1 -> "PASS_RESCUED_SUPPORT_PREFERRED_ABOVE_BASE"
                supportPreferredOverNonMisCTop1 -> "PASS_RESCUED_SUPPORT_PREFERRED"
                else -> "PASS_RESCUED"
            },
        )
    }

    private fun collectMisCQueryHints(
        qLower: String,
        qCompact: String,
        qAlphaNum: String,
        normalizedQuery: String,
    ): List<String> {
        val hints = linkedSetOf<String>()
        if (qLower.contains("mis-c")) hints += "MIS-C"
        if (qLower.contains("mis c")) hints += "MIS C"
        if (qCompact.contains("misc") || qAlphaNum.contains("misc")) hints += "MISC"
        if (normalizedQuery.contains("다기관염증증후군")) hints += "다기관염증증후군"
        if (normalizedQuery.contains("다기관 염증 증후군")) hints += "다기관 염증 증후군"
        if (normalizedQuery.contains("소아 다기관염증증후군")) hints += "소아 다기관염증증후군"
        if (normalizedQuery.contains("소아 다기관 염증 증후군")) hints += "소아 다기관 염증 증후군"
        return hints.toList()
    }

    private fun isDirectMisCSupportCandidate(result: SearchResult): Boolean {
        if (result.chunk.chunkId in MIS_C_KNOWN_SUPPORT_CHUNK_IDS) return true

        val searchableText = listOfNotNull(
            result.chunk.chunkId,
            result.chunk.source,
            displayTitleForResult(result),
            parseCitationInfo(result).citationInfo?.displayLabel,
            buildAnchorSearchText(result),
            result.chunk.metaJson
        ).joinToString(" ")
        val normalizedText = normalizeForAliasMatch(searchableText)
        val lowerText = searchableText.lowercase(Locale.ROOT)
        val compactText = lowerText.replace("\\s+".toRegex(), "")
        val alphaNumText = lowerText.replace(Regex("[^\\p{L}\\p{N}]+"), "")

        val hasMisCEntity =
            lowerText.contains("mis-c") ||
                lowerText.contains("mis c") ||
                compactText.contains("misc") ||
                alphaNumText.contains("misc") ||
                normalizedText.contains("소아 다기관 염증 증후군") ||
                normalizedText.contains("소아 다기관염증증후군") ||
                normalizedText.contains("다기관 염증 증후군") ||
                normalizedText.contains("다기관염증증후군") ||
                normalizedText.contains("multisystem inflammatory syndrome")
        if (!hasMisCEntity) return false

        return MIS_C_SUPPORT_FEATURE_ANCHORS.any { anchor ->
            normalizedText.contains(normalizeForAliasMatch(anchor)) ||
                lowerText.contains(anchor.lowercase(Locale.ROOT))
        }
    }

    private fun detectNonMisCDiseaseRejectReason(text: String): String {
        val normalizedText = normalizeForAliasMatch(text)
        val lowerText = text.lowercase(Locale.ROOT)
        return when {
            normalizedText.contains("다발혈관염증") ||
                normalizedText.contains("육아종증") ||
                normalizedText.contains("gpa") -> "NON_MIS_C_DISEASE_GPA"
            normalizedText.contains("장미진") ||
                lowerText.contains("roseola") -> "NON_MIS_C_DISEASE_ROSEOLA"
            lowerText.contains("16p12") ||
                normalizedText.contains("미세결실") -> "NON_MIS_C_DISEASE_16P12"
            !hasExplicitMisCSurface(text) -> "NO_CANONICAL_MIS_C_SURFACE"
            else -> "NONE"
        }
    }

    private fun hasExplicitMisCSurface(text: String): Boolean {
        val normalizedText = normalizeForAliasMatch(text)
        val lowerText = text.lowercase(Locale.ROOT)
        val compactText = lowerText.replace("\\s+".toRegex(), "")
        val alphaNumText = lowerText.replace(Regex("[^\\p{L}\\p{N}]+"), "")
        return lowerText.contains("mis-c") ||
            lowerText.contains("mis c") ||
            compactText.contains("misc") ||
            alphaNumText.contains("misc") ||
            normalizedText.contains("소아 다기관 염증 증후군") ||
            normalizedText.contains("소아 다기관염증증후군") ||
            normalizedText.contains("다기관 염증 증후군") ||
            normalizedText.contains("다기관염증증후군") ||
            normalizedText.contains("multisystem inflammatory syndrome")
    }

    private fun displayTitleForResult(result: SearchResult): String {
        val parsedMeta = parseCitationInfo(result)
        return metaString(result, "display_title")
            ?: parsedMeta.citationInfo?.title
            ?: parsedMeta.citationInfo?.displayLabel
            ?: ""
    }

    private fun isProtectedVaccineFeverSupport(result: SearchResult): Boolean {
        val normalizedChunkId = normalizeForAliasMatch(result.chunk.chunkId)
        return VACCINE_FEVER_PROTECTED_CHUNK_ID_HINTS.any { hint ->
            normalizedChunkId.contains(normalizeForAliasMatch(hint))
        }
    }

    private fun isKnownVaccineFeverNoise(result: SearchResult, searchableText: String): Boolean {
        val normalizedChunkId = normalizeForAliasMatch(result.chunk.chunkId)
        val normalizedText = normalizeForAliasMatch(searchableText)
        val isLaxativeNoise = listOf("변비약", "완하제", "락툴로오스", "락툴로스").any { hint ->
            normalizedText.contains(normalizeForAliasMatch(hint))
        }
        val isUnrelatedAihubCase = result.chunk.source == "aihub" &&
            !isProtectedVaccineFeverSupport(result) &&
            VACCINE_FEVER_SUPPORT_ANCHOR_HINTS.none { hint ->
                normalizedText.contains(normalizeForAliasMatch(hint))
            }
        return isLaxativeNoise || isUnrelatedAihubCase ||
            normalizedChunkId.contains("drug_guide") && isLaxativeNoise
    }

    private fun detectUnsupportedClinicalHoldout(
        query: String,
        topResult: SearchResult,
        topSearchableText: String,
        sortedResults: List<SearchResult>,
    ): UnsupportedClinicalHoldoutMatchResult {
        val qRaw = query
        val qLower = qRaw.lowercase(Locale.ROOT)
        val qCompact = qLower.replace("\\s+".toRegex(), "")
        val normalizedQuery = normalizeForAliasMatch(query)
        val queryTokens = tokenizeForOverlap(query)
        val topTokens = tokenizeForOverlap(topSearchableText)
        val normalizedTopText = normalizeForAliasMatch(topSearchableText)
        val rawContainsBcg = rawContainsBcg(qLower, qCompact)
        val rawContainsScheduleIntent = rawContainsBcgScheduleIntent(qLower, qCompact)
        val rawContainsCatchupIntent = rawContainsBcgCatchupIntent(qLower, qCompact)
        val rawContainsInfantAge = rawContainsInfantAge(qLower, qCompact)
        val rawContainsInfantScheduleIntent = rawContainsInfantScheduleIntent(qLower, qCompact)
        val protectedInfantHepBSupportHits = sortedResults
            .take(RAW_CANDIDATES)
            .filter { isProtectedInfantHepatitisBSupport(it) }
            .map { it.chunk.chunkId }
            .distinct()

        val bcgHints = matchContainsHints(normalizedQuery, BCG_SCHEDULE_HINTS)
        val ageHints = matchContainsHints(normalizedQuery, INFANT_AGE_HINTS)
        val scheduleIntentHints = matchContainsHints(normalizedQuery, INFANT_SCHEDULE_INTENT_HINTS)
        val generalInfantScheduleHints = matchContainsHints(
            normalizedQuery,
            GENERAL_INFANT_VACCINATION_SCHEDULE_HINTS
        )
        val hepBHints = matchContainsHints(normalizedQuery, INFANT_HEPATITIS_B_QUERY_HINTS)
        val hepBSecondDoseHints = matchContainsHints(normalizedQuery, INFANT_HEPATITIS_B_SECOND_DOSE_HINTS)
        val hepBDelayHints = matchContainsHints(normalizedQuery, INFANT_HEPATITIS_B_DELAY_HINTS)
        val topBcgAnchorHits = matchHintAliases(normalizedTopText, topTokens, BCG_DIRECT_SUPPORT_ANCHOR_HINTS)
        val topBcgCatchupHits = matchHintAliases(normalizedTopText, topTokens, BCG_CATCHUP_SUPPORT_ANCHOR_HINTS)
        val topInfantScheduleHits = matchHintAliases(
            normalizedTopText,
            topTokens,
            INFANT_SCHEDULE_DIRECT_SUPPORT_ANCHOR_HINTS
        )
        val topAgeHits = matchContainsHints(normalizedTopText, ageHints.toSet())
        val hardProtectedHepB = isProtectedHepatitisBSecondDoseSurface(qLower, qCompact)
        val hardBcgSchedule = isBcgScheduleSurface(qLower, qCompact)
        val hardBcgCatchup = isBcgCatchupSurface(qLower, qCompact)
        val hardGeneralInfantSchedule = isGeneralInfantScheduleSurface(qLower, qCompact)

        val effectiveBcgHints = bcgHints.ifEmpty {
            if (rawContainsBcg) listOf("bcg") else emptyList()
        }
        val effectiveAgeHints = ageHints.ifEmpty {
            matchContainsHints(
                normalizedQuery,
                setOf("신생아", "영아", "아기", "생후", "1개월", "2개월")
            )
        }
        val effectiveScheduleIntentHints = (scheduleIntentHints + buildHardPatternIntentHints(normalizedQuery)).distinct()
        val effectiveGeneralInfantScheduleHints = generalInfantScheduleHints.ifEmpty {
            if (hardGeneralInfantSchedule) buildHardPatternGeneralInfantHints(normalizedQuery) else emptyList()
        }
        val oldProtectedHepB =
            hepBHints.isNotEmpty() &&
                hepBSecondDoseHints.isNotEmpty() &&
                (hepBDelayHints.isNotEmpty() || effectiveAgeHints.isNotEmpty() || effectiveScheduleIntentHints.isNotEmpty())
        val isProtectedHepBMissedScheduleQuery = oldProtectedHepB || hardProtectedHepB
        if (isProtectedHepBMissedScheduleQuery && isProtectedInfantHepatitisBSupport(topResult)) {
            return UnsupportedClinicalHoldoutMatchResult(
                bcgScheduleQueryHints = hepBHints,
                bcgScheduleAgeHints = effectiveAgeHints,
                bcgScheduleIntentHints = (effectiveScheduleIntentHints + hepBSecondDoseHints + hepBDelayHints).distinct(),
                bcgScheduleProtectedSupportHits = protectedInfantHepBSupportHits,
                bcgScheduleDecision = "PASS_HEPATITIS_B_PROTECTED",
                bcgHardProtectedHepB = hardProtectedHepB,
                bcgHardBcgSchedule = hardBcgSchedule,
                bcgHardBcgCatchup = hardBcgCatchup,
                bcgHardGeneralInfantSchedule = hardGeneralInfantSchedule,
                bcgRawContainsBcg = rawContainsBcg,
                bcgRawContainsScheduleIntent = rawContainsScheduleIntent,
                bcgRawContainsCatchupIntent = rawContainsCatchupIntent,
                bcgRawContainsInfantAge = rawContainsInfantAge,
                bcgRawContainsInfantScheduleIntent = rawContainsInfantScheduleIntent,
                bcgQNormPreview = firstNonBlank(normalizedQuery, qLower, qCompact)?.take(120).orEmpty(),
            )
        }

        val oldBcgScheduleQuery =
            bcgHints.isNotEmpty() &&
                (ageHints.isNotEmpty() || scheduleIntentHints.isNotEmpty())
        val oldBcgCatchupQuery =
            oldBcgScheduleQuery &&
                listOf("놓쳤", "놓치", "아직 안 맞", "못 맞", "늦", "지연").any { hint ->
                    scheduleIntentHints.any { it.contains(hint) } || normalizedQuery.contains(normalizeForAliasMatch(hint))
                }
        val isBcgScheduleQuery = oldBcgScheduleQuery || hardBcgSchedule
        val isBcgCatchupQuery = oldBcgCatchupQuery || hardBcgCatchup
        val hasDirectBcgScheduleSupport =
            topBcgAnchorHits.isNotEmpty() &&
                topInfantScheduleHits.isNotEmpty() &&
                hepBHints.isEmpty()
        val hasDirectBcgCatchupSupport =
            topBcgAnchorHits.isNotEmpty() && topBcgCatchupHits.isNotEmpty()
        if (isBcgCatchupQuery && !hasDirectBcgCatchupSupport) {
            return UnsupportedClinicalHoldoutMatchResult(
                guardApplied = true,
                reason = "BCG_CATCHUP_UNSUPPORTED",
                bcgScheduleGuardApplied = true,
                bcgScheduleQueryHints = effectiveBcgHints,
                bcgScheduleAgeHints = effectiveAgeHints,
                bcgScheduleIntentHints = effectiveScheduleIntentHints,
                bcgScheduleProtectedSupportHits = protectedInfantHepBSupportHits,
                bcgScheduleDecision = "DROP",
                top1AnchorHits = topBcgCatchupHits,
                bcgHardProtectedHepB = hardProtectedHepB,
                bcgHardBcgSchedule = hardBcgSchedule,
                bcgHardBcgCatchup = hardBcgCatchup,
                bcgHardGeneralInfantSchedule = hardGeneralInfantSchedule,
                bcgRawContainsBcg = rawContainsBcg,
                bcgRawContainsScheduleIntent = rawContainsScheduleIntent,
                bcgRawContainsCatchupIntent = rawContainsCatchupIntent,
                bcgRawContainsInfantAge = rawContainsInfantAge,
                bcgRawContainsInfantScheduleIntent = rawContainsInfantScheduleIntent,
                bcgQNormPreview = firstNonBlank(normalizedQuery, qLower, qCompact)?.take(120).orEmpty(),
            )
        }
        if (isBcgScheduleQuery && !isBcgCatchupQuery && !hasDirectBcgScheduleSupport) {
            return UnsupportedClinicalHoldoutMatchResult(
                guardApplied = true,
                reason = "BCG_SCHEDULE_UNSUPPORTED",
                bcgScheduleGuardApplied = true,
                bcgScheduleQueryHints = effectiveBcgHints,
                bcgScheduleAgeHints = effectiveAgeHints,
                bcgScheduleIntentHints = effectiveScheduleIntentHints,
                bcgScheduleProtectedSupportHits = protectedInfantHepBSupportHits,
                bcgScheduleDecision = "DROP",
                top1AnchorHits = topBcgAnchorHits + topInfantScheduleHits,
                bcgHardProtectedHepB = hardProtectedHepB,
                bcgHardBcgSchedule = hardBcgSchedule,
                bcgHardBcgCatchup = hardBcgCatchup,
                bcgHardGeneralInfantSchedule = hardGeneralInfantSchedule,
                bcgRawContainsBcg = rawContainsBcg,
                bcgRawContainsScheduleIntent = rawContainsScheduleIntent,
                bcgRawContainsCatchupIntent = rawContainsCatchupIntent,
                bcgRawContainsInfantAge = rawContainsInfantAge,
                bcgRawContainsInfantScheduleIntent = rawContainsInfantScheduleIntent,
                bcgQNormPreview = firstNonBlank(normalizedQuery, qLower, qCompact)?.take(120).orEmpty(),
            )
        }

        val oldGeneralInfantScheduleQuery =
            bcgHints.isEmpty() &&
                hepBHints.isEmpty() &&
                ageHints.isNotEmpty() &&
                (generalInfantScheduleHints.isNotEmpty() || scheduleIntentHints.any { hint ->
                    hint == "다음 접종" || hint == "다음 예방접종" || hint == "일정" ||
                        hint == "예방접종" || hint == "접종" || hint == "예방접종은 뭐" ||
                        hint == "예방접종 뭐" || hint == "접종 뭐"
                })
        val isGeneralInfantScheduleQuery =
            !isBcgScheduleQuery &&
                !isProtectedHepBMissedScheduleQuery &&
                (oldGeneralInfantScheduleQuery || hardGeneralInfantSchedule)
        val hasDirectInfantScheduleSupport =
            topInfantScheduleHits.isNotEmpty() &&
                topAgeHits.isNotEmpty() &&
                hepBHints.isEmpty()
        if (isGeneralInfantScheduleQuery && !hasDirectInfantScheduleSupport) {
            return UnsupportedClinicalHoldoutMatchResult(
                guardApplied = true,
                reason = "INFANT_VACCINATION_SCHEDULE_UNSUPPORTED",
                bcgScheduleGuardApplied = true,
                bcgScheduleQueryHints = effectiveGeneralInfantScheduleHints.ifEmpty { listOf("infant_schedule") },
                bcgScheduleAgeHints = effectiveAgeHints,
                bcgScheduleIntentHints = (effectiveGeneralInfantScheduleHints + effectiveScheduleIntentHints).distinct(),
                bcgScheduleProtectedSupportHits = protectedInfantHepBSupportHits,
                bcgScheduleDecision = "DROP",
                top1AnchorHits = topInfantScheduleHits + topAgeHits,
                bcgHardProtectedHepB = hardProtectedHepB,
                bcgHardBcgSchedule = hardBcgSchedule,
                bcgHardBcgCatchup = hardBcgCatchup,
                bcgHardGeneralInfantSchedule = hardGeneralInfantSchedule,
                bcgRawContainsBcg = rawContainsBcg,
                bcgRawContainsScheduleIntent = rawContainsScheduleIntent,
                bcgRawContainsCatchupIntent = rawContainsCatchupIntent,
                bcgRawContainsInfantAge = rawContainsInfantAge,
                bcgRawContainsInfantScheduleIntent = rawContainsInfantScheduleIntent,
                bcgQNormPreview = firstNonBlank(normalizedQuery, qLower, qCompact)?.take(120).orEmpty(),
            )
        }

        val vomitingHints = matchHintAliases(normalizedQuery, queryTokens, VOMITING_HINTS)
        val diarrheaHints = matchHintAliases(normalizedQuery, queryTokens, DIARRHEA_HINTS)
        val gastroCounselHints = matchHintAliases(normalizedQuery, queryTokens, GASTRO_COUNSEL_HINTS)
        if (vomitingHints.isNotEmpty() && diarrheaHints.isNotEmpty() && gastroCounselHints.isNotEmpty()) {
            val topVomitingHits = matchHintAliases(normalizedTopText, topTokens, VOMITING_HINTS)
            val topDiarrheaHits = matchHintAliases(normalizedTopText, topTokens, DIARRHEA_HINTS)
            val topRedFlagHits = matchHintAliases(normalizedTopText, topTokens, GASTRO_RED_FLAG_ANCHOR_HINTS)
            val topAnchorHits = topVomitingHits + topDiarrheaHits + topRedFlagHits
            val hasDirectGastroRedFlagSupport =
                topVomitingHits.isNotEmpty() &&
                    topDiarrheaHits.isNotEmpty() &&
                    topRedFlagHits.isNotEmpty()
            if (!hasDirectGastroRedFlagSupport) {
                return UnsupportedClinicalHoldoutMatchResult(
                    guardApplied = true,
                    reason = "VOMITING_DIARRHEA_UNSUPPORTED",
                    vomitingHints = vomitingHints,
                    diarrheaHints = diarrheaHints,
                    gastroRedFlagAnchorHits = topAnchorHits,
                    vomitingDiarrheaGuardApplied = true,
                    top1AnchorHits = topAnchorHits,
                )
            }
        }

        val drugHints = matchHintAliases(normalizedQuery, queryTokens, MEDICATION_SAFETY_DRUG_HINTS)
        val alcoholHints = matchHintAliases(normalizedQuery, queryTokens, MEDICATION_ALCOHOL_HINTS)
        val topAlcoholHits = matchHintAliases(normalizedTopText, topTokens, MEDICATION_ALCOHOL_HINTS)
        if (drugHints.isNotEmpty() && alcoholHints.isNotEmpty() && topAlcoholHits.isEmpty()) {
            return UnsupportedClinicalHoldoutMatchResult(
                guardApplied = true,
                reason = "MEDICATION_ALCOHOL_UNSUPPORTED",
                medicationDrugHints = drugHints,
                medicationAlcoholHints = alcoholHints,
                medicationAlcoholGuardApplied = true,
                top1AnchorHits = topAlcoholHits,
            )
        }

        if (isProtectedSupportResultForQuery(query, topResult)) return UnsupportedClinicalHoldoutMatchResult()

        val durationHints = matchHintAliases(normalizedQuery, queryTokens, PERSISTENT_SYMPTOM_DURATION_HINTS)
        val careHints = matchHintAliases(normalizedQuery, queryTokens, PERSISTENT_SYMPTOM_CARE_HINTS)
        val symptomHints = matchHintAliases(normalizedQuery, queryTokens, PERSISTENT_GENERIC_SYMPTOM_HINTS)
        val topSymptomHits = matchHintAliases(normalizedTopText, topTokens, symptomHints.toSet())
        if (durationHints.isNotEmpty() && careHints.isNotEmpty() && symptomHints.isNotEmpty()) {
            return UnsupportedClinicalHoldoutMatchResult(
                guardApplied = true,
                reason = "GENERIC_PERSISTENT_SYMPTOM_UNSUPPORTED",
                persistentSymptomHints = symptomHints,
                top1AnchorHits = topSymptomHits,
            )
        }

        val specificDrugHints = matchHintAliases(normalizedQuery, queryTokens, MEDICATION_SAFETY_SPECIFIC_DRUG_HINTS)
        val eventHints = matchHintAliases(normalizedQuery, queryTokens, MEDICATION_SAFETY_EVENT_HINTS)
        val medicationSafetyQuery = drugHints.isNotEmpty() && eventHints.isNotEmpty()
        if (!medicationSafetyQuery) return UnsupportedClinicalHoldoutMatchResult()

        val requiredDrugHints = specificDrugHints.ifEmpty { drugHints.filterNot { it == "약" || it == "약을" } }
        val topDrugHits = matchHintAliases(normalizedTopText, topTokens, requiredDrugHints.toSet())
        val topEventHits = matchHintAliases(normalizedTopText, topTokens, eventHints.toSet())
        val topAnchorHits = topDrugHits + topEventHits
        val matchedMedicationAnchor = topDrugHits.isNotEmpty() || topEventHits.isNotEmpty()
        if (!matchedMedicationAnchor) {
            return UnsupportedClinicalHoldoutMatchResult(
                guardApplied = true,
                reason = "MEDICATION_SAFETY_ANCHOR_MISMATCH",
                medicationDrugHints = drugHints,
                medicationEventHints = eventHints,
                top1AnchorHits = topAnchorHits,
            )
        }

        return UnsupportedClinicalHoldoutMatchResult(
            medicationDrugHints = drugHints,
            medicationEventHints = eventHints,
            top1AnchorHits = topAnchorHits,
        )
    }

    private fun detectBcgInfantScheduleHardHoldout(
        originalQuery: String,
        topResult: SearchResult,
        topSearchableText: String,
    ): UnsupportedClinicalHoldoutMatchResult {
        val qLower = originalQuery.lowercase(Locale.ROOT)
        val qCompact = qLower.replace("\\s+".toRegex(), "")
        val qNorm = normalizeForAliasMatch(originalQuery)

        val rawContainsBcg = rawContainsBcg(qLower, qCompact)
        val rawContainsScheduleIntent = rawContainsBcgScheduleIntent(qLower, qCompact)
        val rawContainsCatchupIntent = rawContainsBcgCatchupIntent(qLower, qCompact)
        val rawContainsInfantAge = rawContainsInfantAge(qLower, qCompact)
        val rawContainsInfantScheduleIntent = rawContainsInfantScheduleIntent(qLower, qCompact)

        val hardProtectedHepB = isProtectedHepatitisBSecondDoseSurface(qLower, qCompact)
        val hardBcgSchedule = isBcgScheduleSurface(qLower, qCompact)
        val hardBcgCatchup = isBcgCatchupSurface(qLower, qCompact)
        val hardGeneralInfantSchedule = isGeneralInfantScheduleSurface(qLower, qCompact)

        val queryHints = if (rawContainsBcg) listOf("bcg") else emptyList()
        val ageHints = collectRawInfantAgeHints(qLower, qCompact)
        val scheduleHints = collectRawBcgScheduleIntentHints(qLower, qCompact)
        val catchupHints = collectRawBcgCatchupIntentHints(qLower, qCompact)
        val infantScheduleHints = collectRawInfantScheduleIntentHints(qLower, qCompact)
        val qNormPreview = firstNonBlank(qNorm, qLower, qCompact)?.take(120).orEmpty()

        if (hardProtectedHepB && isProtectedInfantHepatitisBSupport(topResult)) {
            return UnsupportedClinicalHoldoutMatchResult(
                bcgScheduleQueryHints = matchContainsHints(qNorm, INFANT_HEPATITIS_B_QUERY_HINTS),
                bcgScheduleAgeHints = ageHints,
                bcgScheduleIntentHints = (
                    scheduleHints +
                        matchContainsHints(qNorm, INFANT_HEPATITIS_B_SECOND_DOSE_HINTS) +
                        matchContainsHints(qNorm, INFANT_HEPATITIS_B_DELAY_HINTS)
                    ).distinct(),
                bcgScheduleProtectedSupportHits = listOf(topResult.chunk.chunkId),
                bcgScheduleDecision = "PASS_HEPATITIS_B_PROTECTED",
                bcgHardProtectedHepB = true,
                bcgHardBcgSchedule = hardBcgSchedule,
                bcgHardBcgCatchup = hardBcgCatchup,
                bcgHardGeneralInfantSchedule = hardGeneralInfantSchedule,
                bcgRawContainsBcg = rawContainsBcg,
                bcgRawContainsScheduleIntent = rawContainsScheduleIntent,
                bcgRawContainsCatchupIntent = rawContainsCatchupIntent,
                bcgRawContainsInfantAge = rawContainsInfantAge,
                bcgRawContainsInfantScheduleIntent = rawContainsInfantScheduleIntent,
                bcgQNormPreview = qNormPreview,
            )
        }

        if (hardBcgCatchup) {
            return UnsupportedClinicalHoldoutMatchResult(
                guardApplied = true,
                reason = "BCG_CATCHUP_UNSUPPORTED",
                bcgScheduleGuardApplied = true,
                bcgScheduleQueryHints = queryHints,
                bcgScheduleAgeHints = ageHints,
                bcgScheduleIntentHints = (catchupHints + scheduleHints).distinct(),
                bcgScheduleDecision = "DROP",
                bcgHardProtectedHepB = hardProtectedHepB,
                bcgHardBcgSchedule = hardBcgSchedule,
                bcgHardBcgCatchup = true,
                bcgHardGeneralInfantSchedule = hardGeneralInfantSchedule,
                bcgRawContainsBcg = rawContainsBcg,
                bcgRawContainsScheduleIntent = rawContainsScheduleIntent,
                bcgRawContainsCatchupIntent = rawContainsCatchupIntent,
                bcgRawContainsInfantAge = rawContainsInfantAge,
                bcgRawContainsInfantScheduleIntent = rawContainsInfantScheduleIntent,
                bcgQNormPreview = qNormPreview,
                top1AnchorHits = matchHintAliases(
                    normalizeForAliasMatch(topSearchableText),
                    tokenizeForOverlap(topSearchableText),
                    BCG_CATCHUP_SUPPORT_ANCHOR_HINTS
                ),
            )
        }

        if (hardBcgSchedule) {
            return UnsupportedClinicalHoldoutMatchResult(
                guardApplied = true,
                reason = "BCG_SCHEDULE_UNSUPPORTED",
                bcgScheduleGuardApplied = true,
                bcgScheduleQueryHints = queryHints,
                bcgScheduleAgeHints = ageHints,
                bcgScheduleIntentHints = scheduleHints,
                bcgScheduleDecision = "DROP",
                bcgHardProtectedHepB = hardProtectedHepB,
                bcgHardBcgSchedule = true,
                bcgHardBcgCatchup = hardBcgCatchup,
                bcgHardGeneralInfantSchedule = hardGeneralInfantSchedule,
                bcgRawContainsBcg = rawContainsBcg,
                bcgRawContainsScheduleIntent = rawContainsScheduleIntent,
                bcgRawContainsCatchupIntent = rawContainsCatchupIntent,
                bcgRawContainsInfantAge = rawContainsInfantAge,
                bcgRawContainsInfantScheduleIntent = rawContainsInfantScheduleIntent,
                bcgQNormPreview = qNormPreview,
                top1AnchorHits = matchHintAliases(
                    normalizeForAliasMatch(topSearchableText),
                    tokenizeForOverlap(topSearchableText),
                    BCG_DIRECT_SUPPORT_ANCHOR_HINTS
                ),
            )
        }

        if (hardGeneralInfantSchedule) {
            return UnsupportedClinicalHoldoutMatchResult(
                guardApplied = true,
                reason = "INFANT_VACCINATION_SCHEDULE_UNSUPPORTED",
                bcgScheduleGuardApplied = true,
                bcgScheduleQueryHints = infantScheduleHints,
                bcgScheduleAgeHints = ageHints,
                bcgScheduleIntentHints = infantScheduleHints,
                bcgScheduleDecision = "DROP",
                bcgHardProtectedHepB = hardProtectedHepB,
                bcgHardBcgSchedule = hardBcgSchedule,
                bcgHardBcgCatchup = hardBcgCatchup,
                bcgHardGeneralInfantSchedule = true,
                bcgRawContainsBcg = rawContainsBcg,
                bcgRawContainsScheduleIntent = rawContainsScheduleIntent,
                bcgRawContainsCatchupIntent = rawContainsCatchupIntent,
                bcgRawContainsInfantAge = rawContainsInfantAge,
                bcgRawContainsInfantScheduleIntent = rawContainsInfantScheduleIntent,
                bcgQNormPreview = qNormPreview,
                top1AnchorHits = matchHintAliases(
                    normalizeForAliasMatch(topSearchableText),
                    tokenizeForOverlap(topSearchableText),
                    INFANT_SCHEDULE_DIRECT_SUPPORT_ANCHOR_HINTS
                ),
            )
        }

        return UnsupportedClinicalHoldoutMatchResult(
            bcgScheduleQueryHints = queryHints,
            bcgScheduleAgeHints = ageHints,
            bcgScheduleIntentHints = (scheduleHints + catchupHints + infantScheduleHints).distinct(),
            bcgScheduleDecision = "NONE",
            bcgHardProtectedHepB = hardProtectedHepB,
            bcgHardBcgSchedule = hardBcgSchedule,
            bcgHardBcgCatchup = hardBcgCatchup,
            bcgHardGeneralInfantSchedule = hardGeneralInfantSchedule,
            bcgRawContainsBcg = rawContainsBcg,
            bcgRawContainsScheduleIntent = rawContainsScheduleIntent,
            bcgRawContainsCatchupIntent = rawContainsCatchupIntent,
            bcgRawContainsInfantAge = rawContainsInfantAge,
            bcgRawContainsInfantScheduleIntent = rawContainsInfantScheduleIntent,
            bcgQNormPreview = qNormPreview,
        )
    }

    private fun isProtectedSupportResultForQuery(query: String, result: SearchResult): Boolean {
        val normalizedChunkId = normalizeForAliasMatch(result.chunk.chunkId)
        if (PROTECTED_SUPPORT_CHUNK_ID_HINTS.any { hint ->
            normalizedChunkId.contains(normalizeForAliasMatch(hint))
        }) {
            return true
        }

        if (!normalizedChunkId.contains("antihistamine_safety")) return false

        val normalizedQuery = normalizeForAliasMatch(query)
        val queryTokens = tokenizeForOverlap(query)
        val alcoholHints = matchHintAliases(normalizedQuery, queryTokens, MEDICATION_ALCOHOL_HINTS)
        if (alcoholHints.isNotEmpty()) return false

        val antihistamineDrugHints = matchHintAliases(
            normalizedQuery,
            queryTokens,
            setOf("비염약", "알레르기약", "항히스타민제", "항히스타민")
        )
        val sleepinessOrDrivingHints = matchHintAliases(
            normalizedQuery,
            queryTokens,
            setOf("졸리", "졸림", "졸린", "졸음", "운전", "기계 조작", "기계조작", "계속 먹어도", "먹어도 되")
        )
        return antihistamineDrugHints.isNotEmpty() && sleepinessOrDrivingHints.isNotEmpty()
    }

    private fun isProtectedInfantHepatitisBSupport(result: SearchResult): Boolean {
        val normalizedChunkId = normalizeForAliasMatch(result.chunk.chunkId)
        return INFANT_HEPATITIS_B_PROTECTED_CHUNK_ID_HINTS.any { hint ->
            normalizedChunkId.contains(normalizeForAliasMatch(hint))
        }
    }

    private fun matchHintAliases(
        normalizedText: String,
        tokens: Set<String>,
        hints: Set<String>,
    ): List<String> {
        return hints.filter { hint ->
            val normalizedHint = normalizeForAliasMatch(hint)
            if (normalizedHint.isBlank()) {
                false
            } else if (normalizedHint.contains(" ")) {
                normalizedText.contains(normalizedHint)
            } else {
                normalizedHint in tokens || tokens.any { token -> token.startsWith(normalizedHint) }
            }
        }
    }

    private fun matchContainsHints(
        normalizedText: String,
        hints: Set<String>,
    ): List<String> {
        return hints.filter { hint ->
            val normalizedHint = normalizeForAliasMatch(hint)
            normalizedHint.isNotBlank() && normalizedText.contains(normalizedHint)
        }
    }

    private fun isBcgLiteralQuery(qLower: String, qCompact: String): Boolean {
        return rawContainsBcg(qLower, qCompact)
    }

    private fun isBcgScheduleSurface(qLower: String, qCompact: String): Boolean {
        if (!isBcgLiteralQuery(qLower, qCompact)) return false
        return rawContainsBcgScheduleIntent(qLower, qCompact)
    }

    private fun isBcgCatchupSurface(qLower: String, qCompact: String): Boolean {
        if (!isBcgLiteralQuery(qLower, qCompact)) return false
        return rawContainsBcgCatchupIntent(qLower, qCompact)
    }

    private fun isGeneralInfantScheduleSurface(qLower: String, qCompact: String): Boolean {
        return rawContainsInfantAge(qLower, qCompact) &&
            rawContainsInfantScheduleIntent(qLower, qCompact)
    }

    private fun isProtectedHepatitisBSecondDoseSurface(qLower: String, qCompact: String): Boolean {
        val hasHepatitisBHint =
            qLower.contains("b형간염") ||
                qLower.contains("b형 간염") ||
                qCompact.contains("b형간염") ||
                qLower.contains("hepatitis b") ||
                qCompact.contains("hepatitisb") ||
                qLower.contains("hbv")
        if (!hasHepatitisBHint || !qLower.contains("2차")) return false
        return qLower.contains("놓치") ||
            qLower.contains("못 맞") ||
            qCompact.contains("못맞") ||
            qLower.contains("늦") ||
            qLower.contains("지연") ||
            qLower.contains("시기") ||
            qLower.contains("생후 1개월") ||
            qCompact.contains("생후1개월") ||
            qLower.contains("생후 2개월") ||
            qCompact.contains("생후2개월")
    }

    private fun rawContainsBcg(qLower: String, qCompact: String): Boolean {
        return qLower.contains("bcg") ||
            qCompact.contains("bcg") ||
            qLower.contains("비씨지") ||
            qLower.contains("결핵 예방접종") ||
            qCompact.contains("결핵예방접종") ||
            qLower.contains("결핵백신") ||
            qCompact.contains("결핵백신") ||
            qLower.contains("피내용") ||
            qLower.contains("경피용")
    }

    private fun rawContainsBcgScheduleIntent(qLower: String, qCompact: String): Boolean {
        return qLower.contains("언제") ||
            qLower.contains("시기") ||
            qCompact.contains("접종시기") ||
            qLower.contains("접종") ||
            qLower.contains("예방접종") ||
            qLower.contains("맞나요") ||
            qLower.contains("맞아야") ||
            qLower.contains("생후") ||
            qLower.contains("신생아") ||
            qLower.contains("아기")
    }

    private fun rawContainsBcgCatchupIntent(qLower: String, qCompact: String): Boolean {
        return qLower.contains("놓치") ||
            qLower.contains("놓쳤") ||
            qLower.contains("못 맞") ||
            qCompact.contains("못맞") ||
            qLower.contains("아직 안 맞") ||
            qCompact.contains("아직안맞") ||
            qLower.contains("안 맞았") ||
            qCompact.contains("안맞았") ||
            qLower.contains("늦") ||
            qLower.contains("지연") ||
            qLower.contains("어떻게")
    }

    private fun rawContainsInfantAge(qLower: String, qCompact: String): Boolean {
        return qLower.contains("생후") ||
            qLower.contains("신생아") ||
            qLower.contains("영아") ||
            qLower.contains("아기") ||
            qLower.contains("1개월") ||
            qLower.contains("2개월") ||
            qCompact.contains("생후1개월") ||
            qCompact.contains("생후2개월")
    }

    private fun rawContainsInfantScheduleIntent(qLower: String, qCompact: String): Boolean {
        return qLower.contains("다음 예방접종") ||
            qCompact.contains("다음예방접종") ||
            qLower.contains("예방접종 일정") ||
            qCompact.contains("예방접종일정") ||
            qLower.contains("접종 일정") ||
            qCompact.contains("접종일정") ||
            qLower.contains("다음 접종") ||
            qCompact.contains("다음접종") ||
            qLower.contains("예방접종은 뭐") ||
            qLower.contains("예방접종 뭐") ||
            qLower.contains("예방접종") ||
            qLower.contains("접종")
    }

    private fun collectRawInfantAgeHints(qLower: String, qCompact: String): List<String> {
        val hints = linkedSetOf<String>()
        if (qLower.contains("신생아")) hints += "신생아"
        if (qLower.contains("영아")) hints += "영아"
        if (qLower.contains("아기")) hints += "아기"
        if (qLower.contains("생후")) hints += "생후"
        if (qLower.contains("1개월") || qCompact.contains("생후1개월")) hints += "1개월"
        if (qLower.contains("2개월") || qCompact.contains("생후2개월")) hints += "2개월"
        return hints.toList()
    }

    private fun collectRawBcgScheduleIntentHints(qLower: String, qCompact: String): List<String> {
        val hints = linkedSetOf<String>()
        if (qLower.contains("언제")) hints += "언제"
        if (qLower.contains("시기")) hints += "시기"
        if (qLower.contains("접종")) hints += "접종"
        if (qLower.contains("예방접종")) hints += "예방접종"
        if (qLower.contains("맞나요")) hints += "맞나요"
        if (qLower.contains("맞아야")) hints += "맞아야"
        if (qLower.contains("생후")) hints += "생후"
        if (qLower.contains("신생아")) hints += "신생아"
        if (qLower.contains("아기")) hints += "아기"
        if (qCompact.contains("접종시기")) hints += "접종 시기"
        return hints.toList()
    }

    private fun collectRawBcgCatchupIntentHints(qLower: String, qCompact: String): List<String> {
        val hints = linkedSetOf<String>()
        if (qLower.contains("놓치") || qLower.contains("놓쳤")) hints += "놓쳤"
        if (qLower.contains("못 맞") || qCompact.contains("못맞")) hints += "못 맞"
        if (qLower.contains("아직 안 맞") || qCompact.contains("아직안맞")) hints += "아직 안 맞"
        if (qLower.contains("안 맞았") || qCompact.contains("안맞았")) hints += "안 맞았"
        if (qLower.contains("늦")) hints += "늦"
        if (qLower.contains("지연")) hints += "지연"
        if (qLower.contains("어떻게")) hints += "어떻게"
        return hints.toList()
    }

    private fun collectRawInfantScheduleIntentHints(qLower: String, qCompact: String): List<String> {
        val hints = linkedSetOf<String>()
        if (qLower.contains("다음 예방접종") || qCompact.contains("다음예방접종")) hints += "다음 예방접종"
        if (qLower.contains("예방접종 일정") || qCompact.contains("예방접종일정")) hints += "예방접종 일정"
        if (qLower.contains("접종 일정") || qCompact.contains("접종일정")) hints += "접종 일정"
        if (qLower.contains("다음 접종") || qCompact.contains("다음접종")) hints += "다음 접종"
        if (qLower.contains("예방접종은 뭐")) hints += "예방접종은 뭐"
        if (qLower.contains("예방접종 뭐")) hints += "예방접종 뭐"
        if (qLower.contains("예방접종")) hints += "예방접종"
        if (qLower.contains("접종")) hints += "접종"
        return hints.toList()
    }

    private fun containsAnyNormalized(
        normalizedQuery: String,
        hints: Set<String>,
    ): Boolean {
        return hints.any { hint ->
            val normalizedHint = normalizeForAliasMatch(hint)
            normalizedHint.isNotBlank() && normalizedQuery.contains(normalizedHint)
        }
    }

    private fun buildHardPatternIntentHints(normalizedQuery: String): List<String> {
        return matchContainsHints(
            normalizedQuery,
            setOf(
                "언제", "시기", "접종 시기", "맞나요", "맞아야", "예방접종", "접종",
                "놓쳤", "놓치", "못 맞", "아직 안 맞", "안 맞았", "늦", "지연",
                "어떻게", "어떻게 해야", "다음 예방접종", "다음 접종",
                "예방접종은 뭐", "예방접종 뭐", "접종 뭐", "예방접종 일정", "접종 일정",
                "일정 알려", "예방접종 알려"
            )
        )
    }

    private fun buildHardPatternGeneralInfantHints(normalizedQuery: String): List<String> {
        return matchContainsHints(
            normalizedQuery,
            GENERAL_INFANT_VACCINATION_SCHEDULE_HINTS + setOf(
                "다음 접종", "예방접종은 뭐", "예방접종 뭐", "접종 뭐", "일정 알려", "예방접종 알려"
            )
        )
    }

    private fun detectMixedDomainTechQuery(query: String): MixedDomainTechMatchResult {
        val normalizedQuery = normalizeForAliasMatch(query)
        val queryTokens = tokenizeForOverlap(query)
        val healthHints = matchWholeHints(normalizedQuery, queryTokens, MIXED_DOMAIN_HEALTH_HINTS)
        val techHints = matchMixedDomainTechHints(normalizedQuery, queryTokens)
        val clinicalHints = matchWholeHints(normalizedQuery, queryTokens, MIXED_DOMAIN_CLINICAL_INTENT_HINTS)
        val strongComboMatched = hasMixedDomainStrongTechCombo(normalizedQuery)
        val effectiveTechHints = if (strongComboMatched && techHints.size < MIXED_DOMAIN_MIN_TECH_HINTS) {
            techHints + listOf("strong_combo")
        } else {
            techHints
        }
        val guardApplied = healthHints.isNotEmpty() &&
            effectiveTechHints.size >= MIXED_DOMAIN_MIN_TECH_HINTS &&
            clinicalHints.isEmpty()
        return MixedDomainTechMatchResult(
            healthHints = healthHints,
            techHints = effectiveTechHints,
            clinicalHints = clinicalHints,
            guardApplied = guardApplied,
        )
    }

    private fun matchWholeHints(
        normalizedQuery: String,
        queryTokens: Set<String>,
        hints: Set<String>,
    ): List<String> {
        return hints.filter { hint ->
            val normalizedHint = normalizeForAliasMatch(hint)
            if (normalizedHint.contains(" ")) {
                normalizedQuery.contains(normalizedHint)
            } else {
                normalizedHint in queryTokens
            }
        }
    }

    private fun matchMixedDomainTechHints(
        normalizedQuery: String,
        queryTokens: Set<String>,
    ): List<String> {
        return MIXED_DOMAIN_STRONG_TECH_HINTS.filter { hint ->
            matchesTechHint(normalizedQuery, queryTokens, hint)
        }
    }

    private fun matchesTechHint(
        normalizedQuery: String,
        queryTokens: Set<String>,
        hint: String,
    ): Boolean {
        val normalizedHint = normalizeForAliasMatch(hint)
        if (normalizedHint.contains(" ")) return normalizedQuery.contains(normalizedHint)

        return when {
            normalizedHint in setOf("db", "api", "sql", "app") -> {
                queryTokens.any { token -> token == normalizedHint || token.startsWith(normalizedHint) } ||
                    Regex("(^|\\s)${Regex.escape(normalizedHint)}([\\p{L}]*)?(\\s|$)").containsMatchIn(normalizedQuery)
            }
            normalizedHint == "앱" -> {
                Regex("(^|\\s)앱([\\p{L}]*)?(\\s|$)").containsMatchIn(normalizedQuery)
            }
            else -> {
                queryTokens.any { token -> token == normalizedHint || token.startsWith(normalizedHint) } ||
                    Regex("(^|\\s)${Regex.escape(normalizedHint)}([가-힣]{0,3})?(\\s|$)").containsMatchIn(normalizedQuery)
            }
        }
    }

    private fun hasMixedDomainStrongTechCombo(normalizedQuery: String): Boolean {
        val hasHealthcheckDashboardDb =
            normalizedQuery.contains("건강검진") &&
                normalizedQuery.contains("대시보드") &&
                (Regex("(^|\\s)db([\\p{L}]*)?(\\s|$)").containsMatchIn(normalizedQuery) ||
                    normalizedQuery.contains("database"))
        val hasHealthcareAppServer =
            normalizedQuery.contains("헬스케어") &&
                Regex("(^|\\s)앱([\\p{L}]*)?(\\s|$)").containsMatchIn(normalizedQuery) &&
                normalizedQuery.contains("서버")
        val hasMedicalChatbotBackendPerf =
            (normalizedQuery.contains("의료") || normalizedQuery.contains("챗봇")) &&
                normalizedQuery.contains("백엔드") &&
                normalizedQuery.contains("성능")
        val hasHealthPipelineBuild =
            normalizedQuery.contains("건강") &&
                normalizedQuery.contains("파이프라인") &&
                normalizedQuery.contains("구축")
        return hasHealthcheckDashboardDb || hasHealthcareAppServer || hasMedicalChatbotBackendPerf || hasHealthPipelineBuild
    }

    private fun logTopChunkSummary(rank: Int, result: SearchResult) {
        val citation = result.citationInfo ?: parseCitationInfo(result).citationInfo
        val displayTitle = metaString(result, "display_title") ?: citation?.title
        val previewSuffix = if (LOG_RAG_VERBOSE) {
            " preview=[${previewTextForLog(result).orLogDash()}]"
        } else {
            ""
        }
        Log.i(
            TAG,
            "  $rank. source=${result.chunk.source} chunkId=${result.chunk.chunkId} " +
                    "sim=${"%.3f".format(result.similarity)} " +
                    "title=[${displayTitle.orLogDash()}] " +
                    "citation=[${citation?.displayLabel.orLogDash()}]" +
                    previewSuffix
        )
    }

    private fun logEvalSummary(query: String, decision: String, topResult: SearchResult?, reason: String = "NONE") {
        if (topResult == null) {
            Log.i(TAG, "RAG_EVAL query=[$query] decision=$decision reason=$reason top1=null")
            return
        }

        val citation = topResult.citationInfo ?: parseCitationInfo(topResult).citationInfo
        val displayTitle = metaString(topResult, "display_title") ?: citation?.title
        Log.i(
            TAG,
            "RAG_EVAL query=[$query] decision=$decision reason=$reason " +
                    "top1=${"%.4f".format(topResult.similarity)} " +
                    "source=${topResult.chunk.source} " +
                    "chunkId=${topResult.chunk.chunkId} " +
                    "citation=[${citation?.displayLabel.orLogDash()}] " +
                    "title=[${displayTitle.orLogDash()}]"
        )
    }

    private fun logPreferenceSummary(type: String, reason: String, candidate: SearchResult?, rank: Int?, previousTop1: SearchResult?) {
        if (!LOG_PREF_DETAIL) return
        val gap = candidate?.let { preferred ->
            previousTop1?.similarity?.minus(preferred.similarity)
        }?.let { "%.4f".format(it) }
        Log.i(
            TAG,
            "RAG_PREF $type applied=true reason=$reason " +
                "candidate=${candidate?.chunk?.chunkId.orLogDash()} " +
                "rank=${rank ?: -1} " +
                "sim=${candidate?.similarity?.let { "%.4f".format(it) }} " +
                "previousTop1=${previousTop1?.chunk?.chunkId.orLogDash()} " +
                "gap=$gap"
        )
    }

    private fun logNutritionPreferenceSummary(preference: NutritionExactFoodPreferenceResult, previousTop1: SearchResult) {
        if (!LOG_PREF_DETAIL || !preference.applied) return
        val gap = preference.candidate?.let { "%.4f".format(previousTop1.similarity - it.similarity) }
        Log.i(
            TAG,
            "RAG_PREF nutrition applied=true reason=${preference.reason} " +
                "food=${preference.candidateFoodName.orLogDash()} " +
                "candidate=${preference.candidate?.chunk?.chunkId.orLogDash()} " +
                "rank=${preference.candidateRank ?: -1} " +
                "sim=${preference.candidate?.similarity?.let { "%.4f".format(it) }} " +
                "previousTop1=${previousTop1.chunk.chunkId} " +
                "gap=$gap"
        )
    }

    private fun previewTextForLog(result: SearchResult): String? {
        val parsed = parseCitationInfo(result)
        return firstNonBlank(
            parsed.retrievalText,
            parsed.evidenceText,
            result.chunk.text
        )?.oneLinePreview(LOG_PREVIEW_MAX_CHARS)
    }

    private fun parseCitationInfo(result: SearchResult): CitationMetadataParser.ParseResult {
        return CitationMetadataParser.parse(
            source = result.chunk.source,
            chunkId = result.chunk.chunkId,
            metaJson = result.chunk.metaJson
        )
    }

    private fun firstNonBlank(vararg values: String?): String? {
        return values.firstOrNull { !it.isNullOrBlank() }?.trim()
    }

    private fun normalizeForAliasMatch(text: String): String {
        return text
            .lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun metaString(result: SearchResult, key: String): String? {
        val metaJson = result.chunk.metaJson?.takeIf { it.isNotBlank() } ?: return null
        return runCatching {
            org.json.JSONObject(metaJson).optString(key, "").trim()
        }.getOrNull()?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
    }

    private fun String.oneLinePreview(maxChars: Int): String {
        val oneLine = replace(Regex("\\s+"), " ").trim()
        return if (oneLine.length <= maxChars) oneLine else oneLine.take(maxChars) + "..."
    }

    private fun String?.orLogDash(): String = this?.takeIf { it.isNotBlank() } ?: "-"

    private fun Int?.orLogMissingRank(): String = this?.toString() ?: "NOT_IN_RAW_CANDIDATES"

    private data class AnchorRule(
        val label: String,
        val aliases: Set<String>,
    )

    private data class AnchorMatchResult(
        val detectedLabels: List<String>,
        val matched: Boolean,
    )

    private data class BridgeFamilyRule(
        val familyName: String,
        val chunkIdHints: Set<String>,
        val positiveAnchors: Set<String>,
        val negativeAnchors: Set<String>,
    )

    private data class BridgeFamilyMatchResult(
        val familyName: String? = null,
        val applies: Boolean = false,
        val anchorMatched: Boolean = false,
        val matchedAnchors: List<String> = emptyList(),
        val negativeHits: List<String> = emptyList(),
    )

    private data class RawResultSnapshot(
        val fullRank: Int? = null,
        val candidateRank: Int? = null,
        val similarity: Float? = null,
    ) {
        fun isInTop(k: Int): Boolean = fullRank?.let { it <= k } ?: false
    }

    private data class TriglyceridePostDiagState(
        var targetSeenInRel: Boolean = false,
        var targetRelRank: Int? = null,
        var targetRawSim: Float? = null,
        var targetFilterDecision: String = "NOT_SEEN_IN_REL",
        var targetFilterReason: String = "NOT_SEEN_IN_REL",
        var targetRawQueryChunkOverlapCount: Int = -1,
        var targetInformativeQueryChunkOverlapCount: Int = -1,
        var targetRawQueryMetadataOverlapCount: Int = -1,
        var targetInformativeQueryMetadataOverlapCount: Int = -1,
        var targetRescueEligible: Boolean = false,
        var targetRescueByOverlapCount: Boolean = false,
        var targetRescueBySingleOverlapHighSim: Boolean = false,
        var targetKeptAfterDedupe: Boolean = false,
    )

    private data class UnsupportedClinicalHoldoutMatchResult(
        val guardApplied: Boolean = false,
        val reason: String = "NONE",
        val persistentSymptomHints: List<String> = emptyList(),
        val medicationDrugHints: List<String> = emptyList(),
        val medicationEventHints: List<String> = emptyList(),
        val medicationAlcoholHints: List<String> = emptyList(),
        val medicationAlcoholGuardApplied: Boolean = false,
        val vomitingHints: List<String> = emptyList(),
        val diarrheaHints: List<String> = emptyList(),
        val gastroRedFlagAnchorHits: List<String> = emptyList(),
        val vomitingDiarrheaGuardApplied: Boolean = false,
        val bcgScheduleGuardApplied: Boolean = false,
        val bcgScheduleQueryHints: List<String> = emptyList(),
        val bcgScheduleAgeHints: List<String> = emptyList(),
        val bcgScheduleIntentHints: List<String> = emptyList(),
        val bcgScheduleProtectedSupportHits: List<String> = emptyList(),
        val bcgScheduleDecision: String = "NONE",
        val bcgHardProtectedHepB: Boolean = false,
        val bcgHardBcgSchedule: Boolean = false,
        val bcgHardBcgCatchup: Boolean = false,
        val bcgHardGeneralInfantSchedule: Boolean = false,
        val bcgRawContainsBcg: Boolean = false,
        val bcgRawContainsScheduleIntent: Boolean = false,
        val bcgRawContainsCatchupIntent: Boolean = false,
        val bcgRawContainsInfantAge: Boolean = false,
        val bcgRawContainsInfantScheduleIntent: Boolean = false,
        val bcgQNormPreview: String = "",
        val top1AnchorHits: List<String> = emptyList(),
    )

    private data class MixedDomainTechMatchResult(
        val healthHints: List<String> = emptyList(),
        val techHints: List<String> = emptyList(),
        val clinicalHints: List<String> = emptyList(),
        val guardApplied: Boolean = false,
    )

    private data class VaccineFeverMatchResult(
        val guardApplied: Boolean = false,
        val reason: String = "NONE",
        val queryVaccineHints: List<String> = emptyList(),
        val queryEventHints: List<String> = emptyList(),
        val queryIntentHints: List<String> = emptyList(),
        val top1AnchorHits: List<String> = emptyList(),
        val protectedSupportHits: List<String> = emptyList(),
        val decision: String = "PASS_OR_CONTINUE",
    )

    private data class InfluenzaAftercareBridgePreferenceResult(
        val preferred: Boolean = false,
        val reason: String = "NONE",
    )

    private data class VaccineFeverAftercareBridgePreferenceResult(
        val preferred: Boolean = false,
        val reason: String = "NONE",
        val candidate: SearchResult? = null,
        val candidateRank: Int? = null,
    )

    private data class NutritionFoodCandidate(
        val result: SearchResult,
        val rank: Int,
        val foodName: String,
        val normalizedFoodName: String,
    )

    private data class NutritionExactFoodPreferenceResult(
        val applied: Boolean = false,
        val reason: String = "NONE",
        val queryFoodHints: List<String> = emptyList(),
        val queryNutrientHints: List<String> = emptyList(),
        val candidate: SearchResult? = null,
        val candidateRank: Int? = null,
        val candidateFoodName: String? = null,
        val ambiguousFoodCandidates: List<String> = emptyList(),
    )

    private data class MisCAcronymSupportRescueResult(
        val applied: Boolean = false,
        val reason: String = "NONE",
        val queryHints: List<String> = emptyList(),
        val intentHints: List<String> = emptyList(),
        val top1IsDirectSupport: Boolean = false,
        val top1Acceptable: Boolean = false,
        val top1RejectedAsNonMisC: Boolean = false,
        val top1RejectReason: String = "NONE",
        val directTop1BelowThresholdRescued: Boolean = false,
        val supportPreferredOverNonMisCTop1: Boolean = false,
        val supportSearchContinued: Boolean = false,
        val supportSearchScope: String = "-",
        val normalizedQueryEntities: List<String> = emptyList(),
        val normalizedTop1Entities: List<String> = emptyList(),
        val candidate: SearchResult? = null,
        val candidateRank: Int? = null,
        val candidateTitle: String? = null,
        val decision: String = "NONE",
    )
}

data class RagSearchHit(
    val chunk: DocumentChunk,
    val score: Float,
    val source: String,
    val chunkId: String? = null,
    val citationInfo: CitationInfo? = null
)

data class RagRetrievalResult(
    val hits: List<RagSearchHit>,
    val candidateHits: List<RagSearchHit>
)

private data class SeedSearchResultSet(
    val hits: List<SearchResult>,
    val candidates: List<SearchResult>
) {
    companion object {
        val Empty = SeedSearchResultSet(emptyList(), emptyList())
    }
}

private data class LexicalCandidate(
    val result: SearchResult,
    val matchedRoots: Int,
    val coverage: Float,
    val longestMatchedRoot: Int
)
