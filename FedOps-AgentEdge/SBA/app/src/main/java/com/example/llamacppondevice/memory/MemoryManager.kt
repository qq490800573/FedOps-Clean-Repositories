package com.example.llamacppondevice.memory

import android.content.Context
import android.util.Log
import com.example.llamacppondevice.memory.data.ChatMessageEntity
import com.example.llamacppondevice.memory.data.LocalMemoryDatabase
import com.example.llamacppondevice.memory.util.EmbeddingBytes
import com.example.llamacppondevice.memory.vss.VecIndex
import com.example.llamacppondevice.rag.manager.EmbeddingManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

class MemoryManager(context: Context) {

    companion object {
        private const val TAG = "MemoryManager"
        private const val DIM = 384
        private const val MODEL_NAME = "llama-embedding" // 표시용
        private const val DEFAULT_TOPK = 2
        private const val BACKFILL_LIMIT = 32
        private const val PREFS_NAME = "memory_vss_prefs"
        private const val PREF_KEY_DIM = "vss_dim"
        private const val AUGMENT_CONTEXT_ITEMS = 2
        private const val AUGMENT_TEXT_CHARS = 120
    }

    private val appContext = context.applicationContext
    private val db = LocalMemoryDatabase.get(appContext)
    private val dao = db.chatDao()

    // 임베딩은 기존 EmbeddingManager 재사용 (문서 RAG와 모델 파일은 같을 수 있음)
    private val embedder = EmbeddingManager.getShared(appContext)

    private val _isMemoryEnabled = MutableStateFlow(false)
    val isMemoryEnabled: StateFlow<Boolean> = _isMemoryEnabled.asStateFlow()
    private val embeddingMutex = Mutex()

    @Volatile private var vssInited = false

    fun setMemoryEnabled(enabled: Boolean) {
        _isMemoryEnabled.value = enabled
        Log.i(TAG, "Memory ${if (enabled) "enabled" else "disabled"}")
    }

    suspend fun storeUserMessage(text: String) = withContext(Dispatchers.IO) {
        dao.insert(
            ChatMessageEntity(
                role = "user",
                text = text,
                createdAt = System.currentTimeMillis(),
                needsEmbedding = true
            )
        )
    }

    suspend fun storeAssistantMessage(text: String) = withContext(Dispatchers.IO) {
        dao.insert(
            ChatMessageEntity(
                role = "assistant",
                text = text,
                createdAt = System.currentTimeMillis(),
                needsEmbedding = true
            )
        )
    }

    suspend fun getRecentMessages(limit: Int = 100): List<ChatMessageEntity> = withContext(Dispatchers.IO) {
        dao.getRecent(limit)
    }

    suspend fun clearAllMessages() = withContext(Dispatchers.IO) {
        dao.deleteAll()
    }

    suspend fun clearAllMemory() = withContext(Dispatchers.IO) {
        dao.deleteAll()
        resetVssFiles()
        vssInited = false
    }

    suspend fun getMessageCount(): Int = withContext(Dispatchers.IO) {
        dao.countAll()
    }

    private fun getVssPath(): String {
        val dir = File(appContext.filesDir, "vss").apply { mkdirs() }
        return File(dir, "vss.db").absolutePath
    }

    private suspend fun ensureVssInit() = withContext(Dispatchers.IO) {
        if (vssInited) return@withContext
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val storedDim = prefs.getInt(PREF_KEY_DIM, -1)

        if (storedDim != -1 && storedDim != DIM) {
            Log.w(TAG, "Detected VSS dim change: $storedDim -> $DIM. Rebuilding memory embeddings.")
            resetVssFiles()
            dao.resetAllEmbeddingsForRebuild()
        }

        val path = getVssPath()
        var ok = VecIndex.nativeInit(path, DIM)
        if (!ok) {
            // 기존 인덱스 파일 차원 불일치/손상 가능성. 파일 정리 후 1회 재시도.
            Log.w(TAG, "VSS init failed; retrying after cleanup")
            resetVssFiles()
            ok = VecIndex.nativeInit(path, DIM)
            if (ok) {
                dao.resetAllEmbeddingsForRebuild()
            }
        }
        vssInited = ok
        if (ok) {
            prefs.edit().putInt(PREF_KEY_DIM, DIM).apply()
        }
        Log.i(TAG, "VSS init=$ok path=$path")
    }

    private fun resetVssFiles() {
        runCatching {
            val vssDir = File(appContext.filesDir, "vss")
            if (vssDir.exists()) {
                vssDir.deleteRecursively()
            }
            vssDir.mkdirs()
        }.onFailure { t ->
            Log.w(TAG, "Failed to reset VSS files", t)
        }
    }

    suspend fun runEmbeddingBackfillOnce(
        shouldCancel: (() -> Boolean)? = null
    ) = withContext(Dispatchers.IO) {
        if (!_isMemoryEnabled.value) return@withContext

        ensureVssInit()
        withLoadedEmbedder {
            val rows = dao.getNeedsEmbedding(BACKFILL_LIMIT)
            if (rows.isEmpty()) return@withLoadedEmbedder

            for ((index, row) in rows.withIndex()) {
                throwIfCancelled(shouldCancel, "backfill-$index")
                val vec = embedder.getEmbedding(row.text)
                val blob = EmbeddingBytes.floatArrayToLeBytes(vec)

                Log.i(TAG, "EMB_BACKFILL id=${row.id} vecLen=${vec.size} blobSize=${blob.size}")

                val upOk = VecIndex.nativeUpsert(row.id, vec)
                Log.i(TAG, "VSS upsert id=${row.id} ok=$upOk")
                if (upOk) {
                    dao.updateEmbedding(row.id, blob, DIM, MODEL_NAME)
                } else {
                    Log.w(TAG, "Backfill retain needsEmbedding=true id=${row.id} (will retry)")
                }
            }
        }
    }

    suspend fun buildAugmentedQuery(q: String): String = withContext(Dispatchers.IO) {
        if (!_isMemoryEnabled.value) return@withContext q

        ensureVssInit()
        withLoadedEmbedder {
            val qVec = embedder.getEmbedding(q)
            val ids = VecIndex.nativeSearch(qVec, DEFAULT_TOPK).toList()
            Log.i(TAG, "VSS search ids=$ids")

            if (ids.isEmpty()) return@withLoadedEmbedder q

            val rows = dao.getByIds(ids).associateBy { it.id }
            val ordered = ids.mapNotNull { rows[it] }.take(AUGMENT_CONTEXT_ITEMS)

            val contextBlock = buildString {
                append("[Context: similar past messages]\n")
                for (r in ordered) {
                    val role = if (r.role == "user") "User said" else "Assistant said"
                    append("- ").append(role).append(": ").append(r.text.take(AUGMENT_TEXT_CHARS)).append("\n")
                }
            }

            val augmented = "$contextBlock\nQ: $q"
            Log.i(TAG, "RETRIEVE augmentedLen=${augmented.length} origLen=${q.length}")
            return@withLoadedEmbedder augmented
        } ?: q
    }

    suspend fun searchRelevantMessages(query: String, topK: Int = DEFAULT_TOPK): List<ChatMessageEntity> = withContext(Dispatchers.IO) {
        if (!_isMemoryEnabled.value) return@withContext emptyList()
        if (query.isBlank()) return@withContext emptyList()

        ensureVssInit()
        withLoadedEmbedder {
            val qVec = embedder.getEmbedding(query)
            val ids = VecIndex.nativeSearch(qVec, topK.coerceIn(1, 10)).toList()
            Log.i(TAG, "VSS direct search ids=$ids")
            if (ids.isEmpty()) return@withLoadedEmbedder emptyList()

            val rowsById = dao.getByIds(ids).associateBy { it.id }
            ids.mapNotNull { rowsById[it] }
        } ?: emptyList()
    }

    private suspend fun <T> withLoadedEmbedder(block: suspend () -> T): T? {
        return embeddingMutex.withLock {
            if (!embedder.isModelDownloaded()) {
                Log.w(TAG, "Embedding model not downloaded; skip")
                return@withLock null
            }
            try {
                embedder.withModelLoaded {
                    block()
                }
            } catch (t: Throwable) {
                if (t is CancellationException) {
                    throw t
                }
                Log.w(TAG, "Embedding model load/use failed; skip", t)
                null
            }
        }
    }

    fun requestEmbeddingUnload() {
        runCatching {
            embedder.unloadModel()
        }.onFailure { t ->
            Log.w(TAG, "Failed to request embedding unload", t)
        }
    }

    private suspend fun throwIfCancelled(shouldCancel: (() -> Boolean)?, stage: String) {
        currentCoroutineContext().ensureActive()
        if (shouldCancel?.invoke() == true) {
            throw CancellationException("Memory backfill cancelled at $stage")
        }
    }
}
