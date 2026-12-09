package com.example.llamacppondevice.rag.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import androidx.room.TypeConverters

/**
 * 문서 청크 데이터
 * PDF 문서를 청킹한 텍스트 조각과 임베딩 벡터 저장
 */
@Entity(tableName = "document_chunks")
@TypeConverters(FloatArrayConverter::class)
data class DocumentChunk(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,

    /**
     * 문서 이름 (PDF 파일명)
     */
    val documentName: String,

    /**
     * 청크 순서 (문서 내에서의 위치)
     */
    val chunkIndex: Int,

    /**
     * 원본 텍스트
     */
    val text: String,

    /**
     * 임베딩 벡터 (all-MiniLM-L6-v2 = 384차원)
     */
    val embedding: FloatArray,

    /**
     * 생성 시각
     */
    val createdAt: Long = System.currentTimeMillis()
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as DocumentChunk

        if (id != other.id) return false
        if (documentName != other.documentName) return false
        if (chunkIndex != other.chunkIndex) return false
        if (text != other.text) return false
        if (!embedding.contentEquals(other.embedding)) return false

        return true
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + documentName.hashCode()
        result = 31 * result + chunkIndex
        result = 31 * result + text.hashCode()
        result = 31 * result + embedding.contentHashCode()
        return result
    }
}

/**
 * FloatArray 타입 변환기
 * Room DB에 저장하기 위해 FloatArray를 String으로 변환
 */
class FloatArrayConverter {
    @TypeConverter
    fun fromFloatArray(value: FloatArray): String {
        return value.joinToString(",")
    }

    @TypeConverter
    fun toFloatArray(value: String): FloatArray {
        return value.split(",").map { it.toFloat() }.toFloatArray()
    }
}
