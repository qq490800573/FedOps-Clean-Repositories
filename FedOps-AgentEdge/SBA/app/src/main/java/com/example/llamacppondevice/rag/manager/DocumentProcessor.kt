package com.example.llamacppondevice.rag.manager

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.llamacppondevice.rag.RagConfig
import com.example.llamacppondevice.rag.data.DocumentChunk
import com.example.llamacppondevice.rag.util.PdfExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 문서 처리 관리자
 * PDF 문서를 청킹하고 임베딩 벡터 생성
 */
class DocumentProcessor(
    context: Context,
    private val embeddingManager: EmbeddingManager
) {
    private val pdfExtractor = PdfExtractor(context)

    companion object {
        private const val TAG = "DocumentProcessor"
    }

    /**
     * PDF 문서 처리
     * @param pdfUri PDF 파일 URI
     * @return 청크 리스트 (텍스트 + 임베딩)
     */
    suspend fun processDocument(
        pdfUri: Uri,
        onProgress: ((documentName: String, currentChunk: Int, totalChunks: Int) -> Unit)? = null
    ): List<DocumentChunk> = withContext(Dispatchers.IO) {
        try {
            Log.i(TAG, "Processing PDF document: $pdfUri")

            // 1. PDF에서 텍스트 추출
            val fullText = pdfExtractor.extractText(pdfUri)
            Log.i(TAG, "Extracted ${fullText.length} characters from PDF")

            if (fullText.isBlank()) {
                Log.w(TAG, "PDF contains no text")
                return@withContext emptyList()
            }

            // 2. 문서 이름 가져오기
            val documentName = pdfExtractor.getFileName(pdfUri)
            Log.i(TAG, "Document name: $documentName")

            // 3. 텍스트를 청크로 분할 (토큰 기반 근사)
            val textChunks = pdfExtractor.chunkTextByTokens(
                text = fullText,
                tokenSize = RagConfig.CHUNK_TOKEN_SIZE,
                overlap = RagConfig.CHUNK_OVERLAP
            )
            Log.i(TAG, "Split into ${textChunks.size} chunks")

            // 4. 각 청크를 임베딩
            val documentChunks = mutableListOf<DocumentChunk>()
            val totalChunks = textChunks.size
            for ((index, chunkText) in textChunks.withIndex()) {
                Log.d(TAG, "Embedding chunk $index/$totalChunks")

                val embedding = try {
                    embeddingManager.getEmbedding(chunkText)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to get embedding for chunk $index", e)
                    FloatArray(RagConfig.EMBEDDING_DIMENSION)
                }

                documentChunks.add(
                    DocumentChunk(
                        documentName = documentName,
                        chunkIndex = index,
                        text = chunkText,
                        embedding = embedding
                    )
                )

                onProgress?.invoke(documentName, index + 1, totalChunks)
            }

            Log.i(TAG, "Successfully processed ${documentChunks.size} chunks")
            documentChunks

        } catch (e: Exception) {
            Log.e(TAG, "Error processing document", e)
            throw e
        }
    }

    /**
     * 여러 PDF 문서 처리
     * @param pdfUris PDF 파일 URI 리스트
     * @return 모든 청크 리스트
     */
    suspend fun processDocuments(pdfUris: List<Uri>): List<DocumentChunk> {
        val allChunks = mutableListOf<DocumentChunk>()

        for ((index, uri) in pdfUris.withIndex()) {
            Log.i(TAG, "Processing document ${index + 1}/${pdfUris.size}")

            try {
                val chunks = processDocument(uri)
                allChunks.addAll(chunks)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to process document: $uri", e)
                // 계속 진행
            }
        }

        return allChunks
    }
}
