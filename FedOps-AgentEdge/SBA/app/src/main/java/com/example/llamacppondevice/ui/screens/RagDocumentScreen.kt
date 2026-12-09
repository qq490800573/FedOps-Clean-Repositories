package com.example.llamacppondevice.ui.screens

import com.example.llamacppondevice.ui.theme.fedOpsStatusColors

import com.example.llamacppondevice.ui.components.FedOpsButton as Button
import com.example.llamacppondevice.ui.components.FedOpsOutlinedButton as OutlinedButton
import com.example.llamacppondevice.ui.components.FedOpsTextButton as TextButton

import com.example.llamacppondevice.ui.components.FedOpsCard

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RagDocumentScreen(
    documentNames: List<String>,
    isIndexing: Boolean,
    errorMessage: String?,
    embeddingModelDownloaded: Boolean,
    embeddingDownloadState: com.example.llamacppondevice.data.DownloadState,
    onNavigateBack: () -> Unit,
    onIndexDocument: (Uri) -> Unit,
    onDeleteDocument: (String) -> Unit,
    onClearError: () -> Unit,
    onCheckEmbeddingModel: () -> Unit,
    onDownloadEmbeddingModel: () -> Unit,
    onDeleteEmbeddingModel: () -> Unit,
    onDevResetRagData: () -> Unit,
    modifier: Modifier = Modifier
) {
    val pdfPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let { onIndexDocument(it) }
    }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text("RAG 문서 관리") },
                windowInsets = WindowInsets(0, 0, 0, 0),
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "뒤로가기"
                        )
                    }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { pdfPickerLauncher.launch("application/pdf") },
                containerColor = MaterialTheme.colorScheme.primary
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = "PDF 추가"
                )
            }
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 임베딩 모델 상태 카드
            EmbeddingModelStatusCard(
                isDownloaded = embeddingModelDownloaded,
                downloadState = embeddingDownloadState,
                onCheckModel = onCheckEmbeddingModel,
                onDownloadModel = onDownloadEmbeddingModel,
                onDeleteModel = onDeleteEmbeddingModel,
                modifier = Modifier.fillMaxWidth()
            )

            DevResetCard(
                onReset = onDevResetRagData,
                modifier = Modifier.fillMaxWidth()
            )

            // 에러 메시지 표시
            errorMessage?.let { error ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.errorContainer
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = error,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        IconButton(onClick = onClearError) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = "닫기",
                                tint = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }
            }

            // 인덱싱 진행 중 표시
            if (isIndexing) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "문서 인덱싱 중...",
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.fedOpsStatusColors.info
                )
            }

            // 문서 목록
            if (documentNames.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "인덱싱된 문서가 없습니다",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "+ 버튼을 눌러 PDF를 추가하세요",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                    contentPadding = PaddingValues(0.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(documentNames) { documentName ->
                        DocumentItem(
                            documentName = documentName,
                            onDelete = { onDeleteDocument(documentName) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun DevResetCard(
    onReset: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showResetDialog by remember { mutableStateOf(false) }
    FedOpsCard(
        modifier = modifier,
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "개발용 초기화",
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    text = "시드/사용자 RAG DB를 초기화하고 시드 데이터를 다시 로드합니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            OutlinedButton(onClick = { showResetDialog = true }, modifier = Modifier.align(Alignment.End)) {
                Text("초기화")
            }
        }
    }

    if (showResetDialog) {
        AlertDialog(
            onDismissRequest = { showResetDialog = false },
            title = { Text("RAG 초기화") },
            text = { Text("시드/사용자 RAG 데이터를 모두 초기화합니다. 계속할까요?") },
            confirmButton = {
                Button(
                    onClick = {
                        onReset()
                        showResetDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("초기화")
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetDialog = false }) {
                    Text("취소")
                }
            }
        )
    }
}

@Composable
fun DocumentItem(
    documentName: String,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    FedOpsCard(
        modifier = modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = documentName,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f)
            )

            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "삭제",
                    tint = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
fun EmbeddingModelStatusCard(
    isDownloaded: Boolean,
    downloadState: com.example.llamacppondevice.data.DownloadState,
    onCheckModel: () -> Unit,
    onDownloadModel: () -> Unit,
    onDeleteModel: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showDeleteDialog by remember { mutableStateOf(false) }
    FedOpsCard(
        modifier = modifier,
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "임베딩 모델 상태",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column {
                    Text(
                        text = if (isDownloaded) "✓ 다운로드 완료" else "✗ 다운로드 필요",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (isDownloaded)
                            MaterialTheme.fedOpsStatusColors.success
                        else
                            MaterialTheme.colorScheme.error
                    )
                    Text(
                        text = "Qwen3-Embedding-0.6B (451MB)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(
                    horizontalAlignment = Alignment.Start,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onCheckModel,
                            enabled = downloadState !is com.example.llamacppondevice.data.DownloadState.Downloading
                        ) {
                            Text("확인")
                        }

                        if (!isDownloaded) {
                            Button(
                                onClick = onDownloadModel,
                                enabled = downloadState !is com.example.llamacppondevice.data.DownloadState.Downloading,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary
                                )
                            ) {
                                Text("다운로드")
                            }
                        }
                    }

                    if (isDownloaded) {
                        Button(
                            onClick = { showDeleteDialog = true },
                            enabled = downloadState !is com.example.llamacppondevice.data.DownloadState.Downloading,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError
                            )
                        ) {
                            Text("삭제")
                        }
                    }
                }
            }

            // 다운로드 진행 상태 표시
            when (downloadState) {
                is com.example.llamacppondevice.data.DownloadState.Downloading -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        LinearProgressIndicator(
                            progress = { downloadState.progress },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = "다운로드 중... ${(downloadState.progress * 100).toInt()}%",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.fedOpsStatusColors.info
                        )
                    }
                }
                is com.example.llamacppondevice.data.DownloadState.Failed -> {
                    Text(
                        text = "다운로드 실패: ${downloadState.error}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                is com.example.llamacppondevice.data.DownloadState.Success -> {
                    Text(
                        text = "다운로드 완료!",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.fedOpsStatusColors.success
                    )
                }
                else -> {}
            }
        }
    }

    // 삭제 확인 다이얼로그
    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text("임베딩 모델 삭제") },
            text = { Text("임베딩 모델을 삭제하시겠습니까? 삭제 후 RAG 기능을 사용하려면 다시 다운로드해야 합니다.") },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteModel()
                        showDeleteDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("삭제")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text("취소")
                }
            }
        )
    }
}
