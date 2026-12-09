package com.example.llamacppondevice.ui.screens

import com.example.llamacppondevice.ui.theme.fedOpsStatusColors

import com.example.llamacppondevice.ui.components.FedOpsButton as Button

import com.example.llamacppondevice.ui.components.FedOpsCard
import com.example.llamacppondevice.ui.components.FedOpsPage
import com.example.llamacppondevice.ui.components.FedOpsOutlinedButton as OutlinedButton

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.llamacppondevice.data.DownloadState
import com.example.llamacppondevice.data.ModelInfo

@Composable
fun SetupCheckScreen(
    models: List<ModelInfo>,
    currentModel: ModelInfo?,
    downloadState: DownloadState,
    embeddingModelDownloaded: Boolean,
    embeddingDownloadState: DownloadState,
    onRefreshModels: () -> Unit,
    onStartModelDownload: () -> Unit,
    onCancelModelDownload: () -> Unit,
    onCheckEmbeddingModel: () -> Unit,
    onDownloadEmbeddingModel: () -> Unit,
    modifier: Modifier = Modifier
) {
    FedOpsPage(
        modifier = modifier,
        scrollable = true
    ) {
        val llmReady = models.isNotEmpty()
        val embeddingReady = embeddingModelDownloaded

        StatusCard(
            title = "LLM 모델",
            isReady = llmReady,
            detail = if (llmReady) {
                currentModel?.name?.let { "현재 모델: $it" } ?: "다운로드됨 (모델 선택 필요)"
            } else {
                "LLM 모델이 없습니다"
            }
        ) {
            when (downloadState) {
                is DownloadState.Downloading -> {
                    ProgressRow(
                        progress = downloadState.progress,
                        detail = formatProgress(downloadState)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onCancelModelDownload) { Text("다운로드 취소") }
                    }
                }
                DownloadState.Preparing -> {
                    ProgressRow(progress = 0f, detail = "준비 중...")
                }
                is DownloadState.Failed -> {
                    Text(
                        text = "다운로드 실패: ${downloadState.error}",
                        color = MaterialTheme.colorScheme.error
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onStartModelDownload) { Text("다시 다운로드") }
                        OutlinedButton(onClick = onRefreshModels) { Text("모델 새로고침") }
                    }
                }
                is DownloadState.Success -> {
                    Text("다운로드 완료: ${downloadState.modelInfo.name}")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onRefreshModels) { Text("모델 새로고침") }
                    }
                }
                DownloadState.Cancelled -> {
                    Text("다운로드가 취소되었습니다.")
                    Button(onClick = onStartModelDownload) { Text("다시 다운로드") }
                }
                DownloadState.Idle -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onStartModelDownload) { Text("LLM 다운로드") }
                        OutlinedButton(onClick = onRefreshModels) { Text("모델 새로고침") }
                    }
                }
                else -> Unit
            }
        }

        StatusCard(
            title = "임베딩 모델 (RAG)",
            isReady = embeddingReady,
            detail = if (embeddingReady) "임베딩 모델 준비됨" else "임베딩 모델이 없습니다"
        ) {
            when (embeddingDownloadState) {
                is DownloadState.Downloading -> {
                    ProgressRow(
                        progress = embeddingDownloadState.progress,
                        detail = formatProgress(embeddingDownloadState)
                    )
                }
                DownloadState.Preparing -> {
                    ProgressRow(progress = 0f, detail = "준비 중...")
                }
                is DownloadState.Failed -> {
                    Text(
                        text = "다운로드 실패: ${embeddingDownloadState.error}",
                        color = MaterialTheme.colorScheme.error
                    )
                    Button(onClick = onDownloadEmbeddingModel) { Text("다시 다운로드") }
                }
                is DownloadState.Success -> {
                    Text("다운로드 완료")
                }
                DownloadState.Cancelled -> {
                    Text("다운로드가 취소되었습니다.")
                    Button(onClick = onDownloadEmbeddingModel) { Text("다시 다운로드") }
                }
                DownloadState.Idle -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onCheckEmbeddingModel) { Text("상태 확인") }
                        Button(onClick = onDownloadEmbeddingModel) { Text("임베딩 다운로드") }
                    }
                }
                else -> Unit
            }
        }

        StatusCard(
            title = "전체 준비 상태",
            isReady = llmReady && embeddingReady,
            detail = if (llmReady && embeddingReady) {
                "모든 조건이 충족되었습니다"
            } else {
                "필수 모델 다운로드가 필요합니다"
            }
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onRefreshModels) { Text("모델 새로고침") }
                OutlinedButton(onClick = onCheckEmbeddingModel) { Text("임베딩 확인") }
            }
        }
    }
}

@Composable
private fun StatusCard(
    title: String,
    isReady: Boolean,
    detail: String,
    content: @Composable () -> Unit
) {
    FedOpsCard(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = title, style = MaterialTheme.typography.titleMedium)
                val icon = if (isReady) Icons.Default.CheckCircle else Icons.Default.Error
                val color = if (isReady) {
                    MaterialTheme.fedOpsStatusColors.success
                } else {
                    MaterialTheme.colorScheme.error
                }
                androidx.compose.material3.Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = color
                )
            }
            Text(
                text = detail,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp)
            )
            HorizontalDivider(modifier = Modifier.padding(vertical = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
            Column {
                content()
            }
        }
    }
}

@Composable
private fun ProgressRow(progress: Float, detail: String) {
    Column(modifier = Modifier.fillMaxWidth()) {
        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            androidx.compose.material3.Icon(
                imageVector = Icons.Default.Info,
                contentDescription = null,
                tint = MaterialTheme.fedOpsStatusColors.info
            )
            Text(text = detail, style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun formatProgress(state: DownloadState.Downloading): String {
    val percent = (state.progress * 100).coerceIn(0f, 100f)
    val mb = state.downloadedBytes / (1024f * 1024f)
    val totalMb = state.totalBytes / (1024f * 1024f)
    return String.format("진행률 %.1f%% (%.1f / %.1f MB)", percent, mb, totalMb)
}
