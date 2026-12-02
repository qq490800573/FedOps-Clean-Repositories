package com.example.llamacppondevice.memory.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

@Dao
interface ChatMessageDao {

    @Insert
    suspend fun insert(msg: ChatMessageEntity): Long

    @Query("SELECT * FROM chat_messages WHERE needsEmbedding = 1 ORDER BY id ASC LIMIT :limit")
    suspend fun getNeedsEmbedding(limit: Int): List<ChatMessageEntity>

    @Query("UPDATE chat_messages SET needsEmbedding = 0, embeddingBlob = :blob, embeddingDim = :dim, embeddingModel = :model WHERE id = :id")
    suspend fun updateEmbedding(id: Long, blob: ByteArray, dim: Int, model: String)

    @Query("SELECT * FROM chat_messages WHERE id IN (:ids)")
    suspend fun getByIds(ids: List<Long>): List<ChatMessageEntity>

    @Query("SELECT * FROM chat_messages ORDER BY id DESC LIMIT :limit")
    suspend fun getRecent(limit: Int): List<ChatMessageEntity>

    @Query("DELETE FROM chat_messages")
    suspend fun deleteAll()

    @Query("SELECT COUNT(*) FROM chat_messages")
    suspend fun countAll(): Int

    @Query("UPDATE chat_messages SET needsEmbedding = 1, embeddingBlob = NULL, embeddingDim = 0, embeddingModel = NULL")
    suspend fun resetAllEmbeddingsForRebuild()
}
