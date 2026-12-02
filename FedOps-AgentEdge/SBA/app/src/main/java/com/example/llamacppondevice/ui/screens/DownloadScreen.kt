package com.example.llamacppondevice.ui.screens

import com.example.llamacppondevice.ui.theme.fedOpsStatusColors

import com.example.llamacppondevice.ui.components.FedOpsButton as Button
import com.example.llamacppondevice.ui.components.FedOpsTextField as OutlinedTextField
import com.example.llamacppondevice.ui.components.FedOpsPage
import com.example.llamacppondevice.ui.components.FedOpsFormPanel

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.llamacppondevice.data.DownloadState
import com.example.llamacppondevice.manager.ModelDownloadManager

@Composable
fun DownloadScreen(
    downloadState: DownloadState,
    onDownloadClick: (String?) -> Unit,
    onCancelClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var urlInput by remember { mutableStateOf("") }

    FedOpsPage(modifier = modifier, scrollable = true) {
        Text(
            text = "모델 다운로드",
            style = MaterialTheme.typography.headlineMedium
        )

        FedOpsFormPanel {
            OutlinedTextField(
                value = urlInput,
                onValueChange = { urlInput = it },
                label = { Text("모델 URL (선택사항)") },
                placeholder = { Text("비워두면 기본 모델이 다운로드됩니다") },
                modifier = Modifier.fillMaxWidth(),
                enabled = downloadState is DownloadState.Idle
            )

            Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                when (downloadState) {
                    is DownloadState.Idle -> {
                        Button(
                            onClick = {
                                val url = urlInput.trim().takeIf { it.isNotEmpty() }
                                onDownloadClick(url)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("다운로드 시작")
                        }
                    }

                    is DownloadState.Preparing -> {
                        CircularProgressIndicator()
                        Spacer(modifier = Modifier.height(16.dp))
                        Text("다운로드 준비 중...")
                    }

                    is DownloadState.Downloading -> {
                        LinearProgressIndicator(
                            progress = { downloadState.progress },
                            modifier = Modifier.fillMaxWidth()
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        Text(
                            text = "${(downloadState.progress * 100).toInt()}%",
                            style = MaterialTheme.typography.titleLarge
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        Text(
                            text = "${formatBytes(downloadState.downloadedBytes)} / ${formatBytes(downloadState.totalBytes)}",
                            style = MaterialTheme.typography.bodyMedium
                        )

                        if (downloadState.speedBytesPerSec > 0) {
                            Text(
                                text = "${formatBytes(downloadState.speedBytesPerSec)}/s",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        Button(
                            onClick = onCancelClick,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("취소")
                        }
                    }

                    is DownloadState.Success -> {
                        Text(
                            text = "✓ 다운로드 완료!",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.fedOpsStatusColors.success
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        Text(
                            text = "파일: ${downloadState.modelInfo.name}",
                            style = MaterialTheme.typography.bodyMedium
                        )

                        Text(
                            text = "크기: ${downloadState.modelInfo.getFormattedSize()}",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }

                    is DownloadState.Failed -> {
                        Text(
                            text = "다운로드 실패",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.error
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        Text(
                            text = downloadState.error,
                            style = MaterialTheme.typography.bodyMedium
                        )

                        Spacer(modifier = Modifier.height(16.dp))

                        Button(
                            onClick = {
                                val url = urlInput.trim().takeIf { it.isNotEmpty() }
                                onDownloadClick(url)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("다시 시도")
                        }
                    }

                    is DownloadState.Cancelled -> {
                        Text(
                            text = "다운로드 취소됨",
                            style = MaterialTheme.typography.titleLarge
                        )
                    }
                }
            }
        }
    }
}

private fun formatBytes(bytes: Long): String {
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0

    return when {
        gb >= 1.0 -> String.format("%.2f GB", gb)
        mb >= 1.0 -> String.format("%.2f MB", mb)
        kb >= 1.0 -> String.format("%.2f KB", kb)
        else -> "$bytes B"
    }
}
