package com.example.llamacppondevice.ui.screens

import com.example.llamacppondevice.ui.components.FedOpsButton as Button
import com.example.llamacppondevice.ui.components.FedOpsOutlinedButton as OutlinedButton
import com.example.llamacppondevice.ui.components.FedOpsTextField as OutlinedTextField

import com.example.llamacppondevice.ui.components.FedOpsCard
import com.example.llamacppondevice.ui.components.FedOpsPage
import com.example.llamacppondevice.ui.components.FedOpsFormPanel
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.llamacppondevice.memory.data.ChatMessageEntity
import com.example.llamacppondevice.memory.server.ServerMemoryHit
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MemoryManageScreen(
    isLoading: Boolean,
    message: String?,
    localCount: Int,
    localItems: List<ChatMessageEntity>,
    serverSummary: String?,
    serverProfile: String?,
    serverHits: List<ServerMemoryHit>,
    onRefresh: (String) -> Unit,
    onClearLocal: () -> Unit,
    onClearServer: () -> Unit,
    modifier: Modifier = Modifier
) {
    var query by rememberSaveable { mutableStateOf("name") }
    val timeFormat = rememberSaveable { SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()) }
    LaunchedEffect(Unit) { onRefresh(query) }

    FedOpsPage(modifier = modifier, scrollable = true) {
        Text("Memory 관리", style = MaterialTheme.typography.headlineMedium)
        FedOpsFormPanel {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("서버 조회 쿼리") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onRefresh(query) }, enabled = !isLoading) { Text("새로고침") }
                OutlinedButton(onClick = onClearLocal, enabled = !isLoading) { Text("로컬 전체 삭제") }
                OutlinedButton(onClick = onClearServer, enabled = !isLoading) { Text("서버 삭제 요청") }
            }
        }
        if (message != null) {
            Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
        if (isLoading) {
            Text("로딩 중...", style = MaterialTheme.typography.bodyMedium)
        }

        FedOpsCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("로컬 메모리", style = MaterialTheme.typography.titleMedium)
                Text("총 ${localCount}개")
                LazyColumn(modifier = Modifier.height(180.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(localItems) { item ->
                        Text(
                            text = "[${item.role}] ${item.text}",
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            text = "id=${item.id}, ${timeFormat.format(Date(item.createdAt))}, embedded=${!item.needsEmbedding}",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }
        }

        FedOpsCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("서버 메모리", style = MaterialTheme.typography.titleMedium)
                Text("hits ${serverHits.size}개", style = MaterialTheme.typography.bodySmall)
                if (serverHits.isEmpty()) {
                    Text(
                        text = "조회된 hit가 없습니다. 서버 조회 쿼리를 바꿔 다시 시도해보세요.",
                        style = MaterialTheme.typography.labelSmall
                    )
                } else {
                    LazyColumn(modifier = Modifier.height(180.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(serverHits) { hit ->
                            Text(
                                text = "[${hit.type}] ${hit.text}",
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = "id=${hit.memoryId}, score=${"%.4f".format(hit.score)}",
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    "canonical summary: ${serverSummary ?: "(없음)"}",
                    style = MaterialTheme.typography.labelSmall
                )
                Text(
                    "canonical profile: ${serverProfile ?: "(없음)"}",
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }
    }
}
