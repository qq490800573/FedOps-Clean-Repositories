package com.example.llamacppondevice.rag.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * 문서 청크 DAO
 */
@Dao
interface ChunkDao {

    /**
     * 청크 삽입
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChunk(chunk: DocumentChunk)

    /**
     * 여러 청크 삽입
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChunks(chunks: List<DocumentChunk>)

    /**
     * 모든 청크 조회
     */
    @Query("SELECT * FROM document_chunks ORDER BY documentName, chunkIndex")
    suspend fun getAllChunks(): List<DocumentChunk>

    /**
     * 모든 청크 조회 (Flow)
     */
    @Query("SELECT * FROM document_chunks ORDER BY documentName, chunkIndex")
    fun getAllChunksFlow(): Flow<List<DocumentChunk>>

    /**
     * 특정 문서의 청크 조회
     */
    @Query("SELECT * FROM document_chunks WHERE documentName = :documentName ORDER BY chunkIndex")
    suspend fun getChunksByDocument(documentName: String): List<DocumentChunk>

    /**
     * 특정 문서의 청크 삭제
     */
    @Query("DELETE FROM document_chunks WHERE documentName = :documentName")
    suspend fun deleteChunksByDocument(documentName: String)

    /**
     * 모든 청크 삭제
     */
    @Query("DELETE FROM document_chunks")
    suspend fun deleteAllChunks()

    /**
     * 청크 삭제
     */
    @Delete
    suspend fun deleteChunk(chunk: DocumentChunk)

    /**
     * 문서 이름 목록 조회 (중복 제거)
     */
    @Query("SELECT DISTINCT documentName FROM document_chunks ORDER BY documentName")
    fun getDocumentNames(): Flow<List<String>>

    /**
     * 특정 문서의 청크 개수
     */
    @Query("SELECT COUNT(*) FROM document_chunks WHERE documentName = :documentName")
    suspend fun getChunkCountByDocument(documentName: String): Int

    /**
     * 전체 청크 개수
     */
    @Query("SELECT COUNT(*) FROM document_chunks")
    suspend fun getTotalChunkCount(): Int
}
