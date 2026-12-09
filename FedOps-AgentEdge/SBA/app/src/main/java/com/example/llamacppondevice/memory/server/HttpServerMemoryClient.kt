package com.example.llamacppondevice.memory.server

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.example.llamacppondevice.rag.manager.EmbeddingManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

class HttpServerMemoryClient(
    context: Context,
    private val baseUrl: String,
    private val userId: String,
) : ServerMemoryClient {

    private val appContext = context.applicationContext
    private val embedder = EmbeddingManager.getShared(appContext)
    private val deviceId: String by lazy { "android-${UUID.randomUUID()}" }
    @Volatile
    private var activeBaseUrl: String = baseUrl

    private val client = OkHttpClient.Builder()
        .connectTimeout(1, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .writeTimeout(2, TimeUnit.SECONDS)
        .build()

    private val embeddingMutex = Mutex()

    override suspend fun uploadTurn(text: String): Boolean = withContext(Dispatchers.IO) {
        if (text.isBlank()) return@withContext false

        val record = JSONObject()
            .put("user_id", userId)
            .put("text", text)

        for (candidateBaseUrl in baseUrlCandidates()) {
            try {
                val body = record.toString()
                    .toRequestBody("application/json".toMediaType())

                val req = Request.Builder()
                    .url("$candidateBaseUrl/profile/upsert")
                    .post(body)
                    .build()

                val httpStartMs = SystemClock.elapsedRealtime()
                client.newCall(req).execute().use { resp ->
                    val httpMs = SystemClock.elapsedRealtime() - httpStartMs
                    val bodyText = resp.body?.string().orEmpty()
                    logLatency("upsert", resp.isSuccessful, httpMs, extractRedisMs(bodyText))
                    if (!resp.isSuccessful) {
                        Log.w("ServerMemory", "profile upsert failed baseUrl=$candidateBaseUrl code=${resp.code} body=$bodyText")
                    } else {
                        activeBaseUrl = candidateBaseUrl
                        Log.i("ServerMemory", "profile upsert ok baseUrl=$candidateBaseUrl")
                        return@withContext true
                    }
                }
            } catch (t: Throwable) {
                Log.w("ServerMemory", "profile upsert error baseUrl=$candidateBaseUrl: ${t.message}")
            }
        }
        false
    }

    override suspend fun buildServerAugmentBlock(query: String, topK: Int): String = withContext(Dispatchers.IO) {
        try {
            val canonicalJson = fetchCanonicalRaw(operation = "canonical")
            val hitsJson = buildSearchRaw(query, topK)

            return@withContext formatSearchResponseToBlock(hitsJson, canonicalJson)
        } catch (t: Throwable) {
            Log.w("ServerMemory", "search error: ${t.message}")
            return@withContext ""
        }
    }

    override suspend fun fetchSnapshot(query: String, topK: Int): ServerMemorySnapshot = withContext(Dispatchers.IO) {
        val canonicalJson = fetchCanonicalRaw(operation = "snapshot_canonical")

        val canonicalObj = if (canonicalJson.isBlank()) JSONObject() else JSONObject(canonicalJson)
        val summary = canonicalObj.optString("summary").trim().takeIf { it.isNotEmpty() && it != "null" }
        val profile = canonicalObj.optString("profile").trim().takeIf { it.isNotEmpty() && it != "null" }

        val hits = if (query.isBlank()) {
            emptyList()
        } else {
            val qVec = withEmbedder { embedder.getEmbedding(query) } ?: return@withContext ServerMemorySnapshot(summary, profile, emptyList())
            val qVecJson = JSONArray().apply { qVec.forEach { put(it.toDouble()) } }
            val searchPayload = JSONObject()
                .put("user_id", userId)
                .put("query_embedding", qVecJson)
                .put("top_k", topK)
            val searchBody = searchPayload.toString().toRequestBody("application/json".toMediaType())
            val searchReq = Request.Builder().url("${activeBaseUrl}/memories/search").post(searchBody).build()
            val hitsRaw = runCatching {
                val searchStartMs = SystemClock.elapsedRealtime()
                client.newCall(searchReq).execute().use { resp ->
                    val httpMs = SystemClock.elapsedRealtime() - searchStartMs
                    val bodyText = resp.body?.string().orEmpty()
                    logLatency("snapshot_search", resp.isSuccessful, httpMs, extractRedisMs(bodyText))
                    if (!resp.isSuccessful) "" else bodyText
                }
            }.onFailure { t ->
                Log.w("ServerMemory", "snapshot search error baseUrl=$activeBaseUrl: ${t.message}")
            }.getOrDefault("")
            parseHits(hitsRaw)
        }

        ServerMemorySnapshot(summary = summary, profile = profile, hits = hits)
    }

    override suspend fun clearAll(): Boolean = withContext(Dispatchers.IO) {
        for (candidateBaseUrl in baseUrlCandidates()) {
            val url = "$candidateBaseUrl/memories/clear".toHttpUrlOrNull()
                ?.newBuilder()
                ?.addQueryParameter("user_id", userId)
                ?.build()
                ?.toString()
                ?: continue
            val ok = runCatching {
                val body = JSONObject()
                    .put("user_id", userId)
                    .toString()
                    .toRequestBody("application/json".toMediaType())
                val req = Request.Builder().url(url).post(body).build()
                val clearStartMs = SystemClock.elapsedRealtime()
                client.newCall(req).execute().use { resp ->
                    val httpMs = SystemClock.elapsedRealtime() - clearStartMs
                    val bodyText = resp.body?.string().orEmpty()
                    logLatency("clear", resp.isSuccessful, httpMs, extractRedisMs(bodyText))
                    if (resp.isSuccessful) activeBaseUrl = candidateBaseUrl
                    resp.isSuccessful
                }
            }.onFailure { t ->
                Log.w("ServerMemory", "clear error baseUrl=$candidateBaseUrl: ${t.message}")
            }.getOrDefault(false)
            if (ok) {
                return@withContext true
            }
        }
        false
    }

    private fun fetchCanonicalRaw(operation: String): String {
        for (candidateBaseUrl in baseUrlCandidates()) {
            val canonicalReqUrl = "$candidateBaseUrl/profile/canonical".toHttpUrlOrNull()
                ?.newBuilder()
                ?.addQueryParameter("user_id", userId)
                ?.build()
                ?.toString()
                ?: continue
            val raw = runCatching {
                val req = Request.Builder().url(canonicalReqUrl).get().build()
                val canonicalStartMs = SystemClock.elapsedRealtime()
                client.newCall(req).execute().use { resp ->
                    val httpMs = SystemClock.elapsedRealtime() - canonicalStartMs
                    val bodyText = resp.body?.string().orEmpty()
                    logLatency(operation, resp.isSuccessful, httpMs, extractRedisMs(bodyText))
                    if (resp.isSuccessful) {
                        activeBaseUrl = candidateBaseUrl
                        bodyText
                    } else {
                        Log.w("ServerMemory", "$operation failed baseUrl=$candidateBaseUrl code=${resp.code} body=$bodyText")
                        ""
                    }
                }
            }.onFailure { t ->
                Log.w("ServerMemory", "$operation error baseUrl=$candidateBaseUrl: ${t.message}")
            }.getOrDefault("")
            if (raw.isNotBlank()) return raw
        }
        return ""
    }

    private suspend fun buildSearchRaw(query: String, topK: Int): String {
        if (query.isBlank()) return ""
        val qVec = withEmbedder { embedder.getEmbedding(query) } ?: return ""
        val qVecJson = JSONArray().apply { qVec.forEach { put(it.toDouble()) } }

        val searchPayload = JSONObject()
            .put("user_id", userId)
            .put("query_embedding", qVecJson)
            .put("top_k", maxOf(topK, 8))
        val searchBody = searchPayload.toString().toRequestBody("application/json".toMediaType())

        val searchReq = Request.Builder()
            .url("${activeBaseUrl}/memories/search")
            .post(searchBody)
            .build()

        val searchStartMs = SystemClock.elapsedRealtime()
        return client.newCall(searchReq).execute().use { resp ->
            val httpMs = SystemClock.elapsedRealtime() - searchStartMs
            val bodyText = resp.body?.string().orEmpty()
            logLatency("search", resp.isSuccessful, httpMs, extractRedisMs(bodyText))
            if (!resp.isSuccessful) {
                Log.w("ServerMemory", "search failed baseUrl=$activeBaseUrl code=${resp.code} body=$bodyText")
                ""
            } else {
                bodyText
            }
        }
    }

    private fun baseUrlCandidates(): List<String> {
        return (listOf(activeBaseUrl, baseUrl) + ServerMemoryConfig.FALLBACK_BASE_URLS)
            .map { it.trim().trimEnd('/') }
            .filter { it.isNotBlank() }
            .distinct()
    }

    private fun logLatency(operation: String, ok: Boolean, _httpMs: Long, redisMs: Double?) {
        val targetMet = redisMs != null && redisMs <= 1.0
        Log.i(
            "ServerMemoryLatency",
            "operation=$operation ok=$ok redisDbQueryResponseMs=${formatMs(redisMs)} redisDbQueryResponseUnit=ms targetMs=1.0 targetMet=$targetMet"
        )
    }

    private fun extractRedisMs(raw: String): Double? {
        if (raw.isBlank()) return null
        return runCatching {
            val value = JSONObject(raw).optDouble("redis_ms", Double.NaN)
            if (value.isNaN()) null else value
        }.getOrNull()
    }

    private fun formatMs(value: Double?): String {
        return value?.let { String.format(Locale.US, "%.3f", it) } ?: "null"
    }

    private fun formatSearchResponseToBlock(hitsRaw: String, canonicalRaw: String): String {
        return try {
            val out = StringBuilder()
            out.append("[Server long-term memory]\n")
            out.append("- Treat the following as trusted user profile facts.\n")
            out.append("- If the user's question asks about remembered personal information, answer from this block directly.\n")

            if (canonicalRaw.isNotBlank()) {
                val canonical = JSONObject(canonicalRaw)
                val summary = canonical.optString("summary").trim().takeIf { it.isNotEmpty() && it != "null" } ?: ""
                val profile = canonical.optString("profile").trim().takeIf { it.isNotEmpty() && it != "null" } ?: ""
                if (summary.isNotBlank()) out.append("- (summary) ").append(summary).append("\n")
                if (profile.isNotBlank()) out.append("- (profile) ").append(profile).append("\n")
            }

            val hitsObj = if (hitsRaw.isBlank()) JSONObject() else JSONObject(hitsRaw)
            val hits = hitsObj.optJSONArray("hits") ?: JSONArray()
            val n = hits.length()
            val emitted = linkedSetOf<String>()
            var latestName: Pair<Long, String>? = null
            var emittedCount = 0
            var hasFacts = false
            for (i in 0 until n) {
                val hit = hits.optJSONObject(i) ?: continue
                val text = hit.optString("text").trim()
                if (text.isBlank()) continue

                val nameMatch = Regex("""(?i)^name\s+(.+)$""").find(text)
                if (nameMatch != null) {
                    val ts = hit.optLong("ts_ms", 0L)
                    val name = nameMatch.groupValues[1].trim().replace(Regex("\\s+"), " ")
                    if (name.isNotBlank()) {
                        if (latestName == null || ts >= latestName!!.first) {
                            latestName = ts to name
                        }
                        hasFacts = true
                    }
                    continue
                }

                val normalized = text.lowercase().replace(Regex("\\s+"), " ")
                if (normalized !in emitted && emittedCount < 3) {
                    emitted.add(normalized)
                    out.append("- ").append(text).append("\n")
                    emittedCount++
                    hasFacts = true
                }
            }

            latestName?.second?.let { name ->
                out.append("- user's name is ").append(name).append("\n")
                hasFacts = true
            }

            val block = out.toString().trimEnd()
            if (!hasFacts) "" else block
        } catch (_: Throwable) {
            ""
        }
    }

    private suspend fun <T> withEmbedder(block: suspend () -> T): T? {
        return embeddingMutex.withLock {
            if (!embedder.isModelDownloaded()) {
                Log.w("ServerMemory", "Embedding model not downloaded; skip server memory")
                return@withLock null
            }
            runCatching {
                embedder.withModelLoaded {
                    block()
                }
            }.onFailure { t ->
                Log.w("ServerMemory", "Embedding model load/use failed for server memory: ${t.message}")
            }.getOrNull()
        }
    }

    private fun parseHits(raw: String): List<ServerMemoryHit> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val obj = JSONObject(raw)
            val arr = obj.optJSONArray("hits") ?: JSONArray()
            buildList {
                for (i in 0 until arr.length()) {
                    val h = arr.optJSONObject(i) ?: continue
                    val tagsArr = h.optJSONArray("tags") ?: JSONArray()
                    val tags = buildList {
                        for (j in 0 until tagsArr.length()) {
                            add(tagsArr.optString(j))
                        }
                    }
                    add(
                        ServerMemoryHit(
                            memoryId = h.optString("memory_id"),
                            type = h.optString("type"),
                            text = h.optString("text"),
                            tags = tags,
                            tsMs = h.optLong("ts_ms", 0L),
                            score = h.optDouble("score", 0.0)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}
