package com.example.llamacppondevice.rag.util

import android.content.Context
import android.net.Uri
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.IOException

/**
 * PDF 텍스트 추출 유틸리티
 */
class PdfExtractor(private val context: Context) {

    init {
        // PDFBox 초기화
        PDFBoxResourceLoader.init(context)
    }

    /**
     * PDF에서 텍스트 추출
     * @param uri PDF 파일 URI
     * @return 추출된 전체 텍스트
     */
    @Throws(IOException::class)
    suspend fun extractText(uri: Uri): String {
        return context.contentResolver.openInputStream(uri)?.use { inputStream ->
            PDDocument.load(inputStream).use { document ->
                val stripper = PDFTextStripper()
                stripper.getText(document)
            }
        } ?: throw IOException("Failed to open PDF file")
    }

    /**
     * PDF 파일 이름 가져오기
     * @param uri PDF 파일 URI
     * @return 파일 이름
     */
    fun getFileName(uri: Uri): String {
        return context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            cursor.moveToFirst()
            cursor.getString(nameIndex)
        } ?: uri.lastPathSegment ?: "unknown.pdf"
    }

    /**
     * 텍스트를 고정 크기 청크로 분할
     * @param text 원본 텍스트
     * @param chunkSize 청크 크기 (문자 단위)
     * @param overlap 청크 간 오버랩 크기
     * @return 청크 리스트
     */
    fun chunkText(
        text: String,
        chunkSize: Int = 512,
        overlap: Int = 128
    ): List<String> {
        val chunks = mutableListOf<String>()
        var start = 0

        while (start < text.length) {
            val end = minOf(start + chunkSize, text.length)
            val chunk = text.substring(start, end).trim()

            if (chunk.isNotEmpty()) {
                chunks.add(chunk)
            }

            // 다음 청크 시작 위치 (오버랩 적용)
            start += (chunkSize - overlap)

            // 마지막 청크인 경우 종료
            if (end >= text.length) break
        }

        return chunks
    }

    /**
     * 토큰 기반 청킹 (간단한 공백 기반 근사)
     * 실제 토큰 수를 정확히 계산하려면 토크나이저 필요
     * 여기서는 단어 수로 근사
     * @param text 원본 텍스트
     * @param tokenSize 토큰 수
     * @param overlap 오버랩 토큰 수
     * @return 청크 리스트
     */
    fun chunkTextByTokens(
        text: String,
        tokenSize: Int = 512,
        overlap: Int = 128
    ): List<String> {
        val words = text.split(Regex("\\s+"))
        val chunks = mutableListOf<String>()
        var start = 0

        while (start < words.size) {
            val end = minOf(start + tokenSize, words.size)
            val chunk = words.subList(start, end).joinToString(" ").trim()

            if (chunk.isNotEmpty()) {
                chunks.add(chunk)
            }

            // 다음 청크 시작 위치 (오버랩 적용)
            start += (tokenSize - overlap)

            // 마지막 청크인 경우 종료
            if (end >= words.size) break
        }

        return chunks
    }
}
