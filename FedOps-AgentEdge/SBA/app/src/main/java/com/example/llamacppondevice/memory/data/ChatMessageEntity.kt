package com.example.llamacppondevice.memory.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "chat_messages")
data class ChatMessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val role: String,                 // "user" / "assistant"
    val text: String,
    val createdAt: Long,
    val needsEmbedding: Boolean = true,
    val embeddingDim: Int = 0,
    val embeddingModel: String? = null,
    val embeddingBlob: ByteArray? = null
)
