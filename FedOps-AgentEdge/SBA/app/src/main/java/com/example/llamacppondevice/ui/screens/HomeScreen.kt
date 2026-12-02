package com.example.llamacppondevice.ui.screens

import com.example.llamacppondevice.ui.theme.fedOpsStatusColors

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.llamacppondevice.R
import com.example.llamacppondevice.data.DownloadState
import com.example.llamacppondevice.ui.components.FedOpsButton
import com.example.llamacppondevice.ui.components.FedOpsCard
import com.example.llamacppondevice.ui.components.FedOpsOutlinedButton
import com.example.llamacppondevice.ui.components.FedOpsPage

@Composable
fun HomeScreen(
    modelCount: Int,
    currentModelName: String?,
    embeddingModelDownloaded: Boolean,
    downloadState: DownloadState,
    embeddingDownloadState: DownloadState,
    onNavigate: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val modelDetail = currentModelName ?: if (modelCount > 0) "모델 선택 필요 · ${modelCount}개" else "다운로드된 모델 없음"
    FedOpsPage(modifier = modifier, scrollable = true) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Image(
                    painterResource(R.drawable.fedops_brand_mark),
                    contentDescription = null,
                    modifier = Modifier.size(60.dp)
                )
                Text(stringResource(R.string.brand_product), style = MaterialTheme.typography.headlineMedium)
            }
            Text(
                "모델을 준비하고 원하는 작업을 시작하세요.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Text("준비 상태", style = MaterialTheme.typography.titleLarge)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth >= 360.dp) {
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    HomeModelStatus(
                        title = "LLM 모델",
                        ready = modelCount > 0,
                        state = downloadState,
                        detail = modelDetail,
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    )
                    HomeModelStatus(
                        title = "임베딩 모델",
                        ready = embeddingModelDownloaded,
                        state = embeddingDownloadState,
                        detail = "RAG 문서·검색에 사용",
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    HomeModelStatus("LLM 모델", modelCount > 0, downloadState, modelDetail)
                    HomeModelStatus("임베딩 모델", embeddingModelDownloaded, embeddingDownloadState, "RAG 문서·검색에 사용")
                }
            }
        }

        Text("빠른 메뉴", style = MaterialTheme.typography.titleLarge)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth >= 720.dp) {
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    HomeTaskCard(
                        "모델 작업", "모델을 준비하고 다운로드·선택하세요.", Icons.Default.Folder,
                        listOf(HomeShortcut("준비 체크", 0), HomeShortcut("다운로드", 1), HomeShortcut("모델 관리", 2)),
                        onNavigate, modifier = Modifier.weight(1f).fillMaxHeight()
                    )
                    HomeTaskCard(
                        "채팅 작업", "대화와 RAG 문서, 메모리를 관리하세요.", Icons.Default.Chat,
                        listOf(HomeShortcut("채팅", 3, true), HomeShortcut("RAG 문서", 4), HomeShortcut("RAG 테스트", 6), HomeShortcut("메모리 관리", 7)),
                        onNavigate, modifier = Modifier.weight(1f).fillMaxHeight()
                    )
                    HomeTaskCard(
                        "AI 작업", "걸음 수·체중 예측 화면으로 이동합니다.", Icons.Default.Psychology,
                        listOf(HomeShortcut("AI 모델", 5, true)),
                        onNavigate, modifier = Modifier.weight(1f).fillMaxHeight()
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    HomeTaskCard(
                        "모델 작업", "모델을 준비하고 다운로드·선택하세요.", Icons.Default.Folder,
                        listOf(HomeShortcut("준비 체크", 0), HomeShortcut("다운로드", 1), HomeShortcut("모델 관리", 2)), onNavigate
                    )
                    HomeTaskCard(
                        "채팅 작업", "대화와 RAG 문서, 메모리를 관리하세요.", Icons.Default.Chat,
                        listOf(HomeShortcut("채팅", 3, true), HomeShortcut("RAG 문서", 4), HomeShortcut("RAG 테스트", 6), HomeShortcut("메모리 관리", 7)), onNavigate
                    )
                    HomeTaskCard(
                        "AI 작업", "걸음 수·체중 예측 화면으로 이동합니다.", Icons.Default.Psychology,
                        listOf(HomeShortcut("AI 모델", 5, true)), onNavigate
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeModelStatus(
    title: String,
    ready: Boolean,
    state: DownloadState,
    detail: String,
    modifier: Modifier = Modifier
) {
    val status = when (state) {
        DownloadState.Preparing -> "다운로드 준비 중"
        is DownloadState.Downloading -> "다운로드 중 ${(state.progress * 100).toInt()}%"
        is DownloadState.Failed -> "다운로드 실패"
        else -> if (ready) "준비됨" else "다운로드 필요"
    }
    val statusColors = MaterialTheme.fedOpsStatusColors
    val statusTint = when (state) {
        is DownloadState.Failed -> MaterialTheme.colorScheme.error
        DownloadState.Preparing, is DownloadState.Downloading -> statusColors.warning
        else -> if (ready) statusColors.success else statusColors.info
    }
    FedOpsCard(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    if (ready) Icons.Default.CheckCircle else Icons.Default.Info,
                    contentDescription = null,
                    tint = statusTint,
                    modifier = Modifier.size(18.dp)
                )
                Text(title, style = MaterialTheme.typography.titleSmall)
            }
            Text(
                status,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = if (state is DownloadState.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
            )
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

private data class HomeShortcut(val label: String, val tab: Int, val primary: Boolean = false)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HomeTaskCard(
    title: String,
    description: String,
    icon: ImageVector,
    shortcuts: List<HomeShortcut>,
    onNavigate: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    FedOpsCard(modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.small) {
                    Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(10.dp).size(20.dp))
                }
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                shortcuts.forEach { shortcut ->
                    if (shortcut.primary) {
                        FedOpsButton(onClick = { onNavigate(shortcut.tab) }) { Text(shortcut.label) }
                    } else {
                        FedOpsOutlinedButton(onClick = { onNavigate(shortcut.tab) }) { Text(shortcut.label) }
                    }
                }
            }
        }
    }
}
