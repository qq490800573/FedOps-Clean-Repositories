package com.example.llamacppondevice.ui.screens

import com.example.llamacppondevice.ui.components.FedOpsButton as Button
import com.example.llamacppondevice.ui.components.FedOpsTextField as OutlinedTextField

import com.example.llamacppondevice.ui.components.FedOpsCard
import com.example.llamacppondevice.ui.components.FedOpsOutlinedButton as OutlinedButton
import androidx.compose.material3.HorizontalDivider

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.llamacppondevice.data.DownloadState
import com.example.llamacppondevice.rag.data.DocumentChunk

@Composable
fun RagOnlyTestScreen(
    embeddingModelDownloaded: Boolean,
    embeddingModelLoaded: Boolean,
    embeddingDownloadState: DownloadState,
    isSearching: Boolean,
    errorMessage: String?,
    results: List<DocumentChunk>,
    onCheckEmbeddingModel: () -> Unit,
    onDownloadEmbeddingModel: () -> Unit,
    onLoadEmbeddingModel: () -> Unit,
    onUnloadEmbeddingModel: () -> Unit,
    onSearch: (String) -> Unit,
    onClearResults: () -> Unit,
    onClearError: () -> Unit,
    modifier: Modifier = Modifier
) {
    var query by remember { mutableStateOf("") }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            FedOpsCard(
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("RAGOnly 테스트", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "다운로드: ${if (embeddingModelDownloaded) "완료" else "필요"} / 로드: ${if (embeddingModelLoaded) "됨" else "안됨"}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (embeddingDownloadState is DownloadState.Downloading) {
                        val p = (embeddingDownloadState.progress * 100).toInt()
                        Text("임베딩 다운로드 중... $p%")
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onCheckEmbeddingModel) { Text("확인") }
                        Button(
                            onClick = onDownloadEmbeddingModel,
                            enabled = embeddingDownloadState !is DownloadState.Downloading
                        ) { Text("다운로드") }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onLoadEmbeddingModel, enabled = embeddingModelDownloaded) {
                            Text("로드")
                        }
                        OutlinedButton(onClick = onUnloadEmbeddingModel, enabled = embeddingModelLoaded) {
                            Text("언로드")
                        }
                    }
                }
            }
        }

        item {
            FedOpsCard(
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("RAG 검색 질문") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onSearch(query) },
                            enabled = !isSearching && embeddingModelLoaded
                        ) { Text("검색") }
                        OutlinedButton(onClick = onClearResults) { Text("결과 비우기") }
                    }
                }
            }
        }

        if (errorMessage != null) {
            item {
                FedOpsCard(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(errorMessage, color = MaterialTheme.colorScheme.onErrorContainer)
                        Button(onClick = onClearError, modifier = Modifier.padding(top = 8.dp)) {
                            Text("닫기")
                        }
                    }
                }
            }
        }

        if (isSearching) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center
                ) {
                    CircularProgressIndicator()
                }
            }
        }

        itemsIndexed(results) { index, chunk ->
            FedOpsCard(elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "${index + 1}. ${chunk.documentName} #${chunk.chunkIndex}",
                        style = MaterialTheme.typography.labelLarge
                    )
                    Text(chunk.text, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

