package com.example.llamacppondevice.ui.screens

import com.example.llamacppondevice.ui.theme.fedOpsStatusColors
import com.example.llamacppondevice.deviceagent.DeviceAgentDescriptor

import com.example.llamacppondevice.ui.components.FedOpsButton as Button
import com.example.llamacppondevice.ui.components.FedOpsOutlinedButton as OutlinedButton
import com.example.llamacppondevice.ui.components.FedOpsTextField as OutlinedTextField
import androidx.compose.foundation.BorderStroke

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.FilterChip
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import android.os.SystemClock
import com.example.llamacppondevice.data.ModelInfo
import com.example.llamacppondevice.llama.InferenceEngine
import com.example.llamacppondevice.llama.isModelLoaded
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

data class Message(
    val text: String,
    val isUser: Boolean,
    val timestamp: Long = System.currentTimeMillis()
)

@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun ChatScreen(
    currentModel: ModelInfo?,
    availableDeviceAgents: List<DeviceAgentDescriptor>,
    selectedDeviceAgentId: String?,
    onSelectDeviceAgent: (String?) -> Unit,
    engineState: InferenceEngine.State,
    messages: List<Message>,
    isRagEnabled: Boolean,
    isMemoryEnabled: Boolean,
    isServerMemoryEnabled: Boolean,
    isAgentEnabled: Boolean,
    isThinkingEnabled: Boolean,
    isThinkingControlSupported: Boolean,
    showReActLog: Boolean,
    reactLogText: String,
    isResponding: Boolean,
    responseStartMs: Long,
    onSendMessage: (String) -> Unit,
    onLoadModel: () -> Unit,
    onUnloadModel: () -> Unit,
    onStopGeneration: () -> Unit,
    onClearChat: () -> Unit,
    onToggleRag: () -> Unit,
    onToggleMemory: () -> Unit,
    onToggleServerMemory: () -> Unit,
    onToggleAgent: () -> Unit,
    onToggleThinking: () -> Unit,
    onToggleReActLog: () -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    var elapsedText by remember { mutableStateOf("") }
    var showOptionsSheet by remember { mutableStateOf(false) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    LaunchedEffect(isResponding, responseStartMs) {
        if (!isResponding) {
            elapsedText = ""
            return@LaunchedEffect
        }
        val start = responseStartMs
        while (true) {
            val ms = SystemClock.elapsedRealtime() - start
            elapsedText = formatElapsed(ms)
            delay(100L)
        }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            coroutineScope.launch {
                listState.animateScrollToItem(messages.size - 1)
            }
        }
    }

    Column(
        modifier = modifier.fillMaxSize().imePadding()
    ) {
        // 상태 표시
        StatusBar(
            currentModel = currentModel,
            engineState = engineState,
            onLoadModel = onLoadModel,
            onUnloadModel = onUnloadModel,
            onStopGeneration = onStopGeneration,
            onClearChat = onClearChat,
            isThinkingEnabled = isThinkingEnabled,
            isThinkingControlSupported = isThinkingControlSupported,
            onToggleThinking = onToggleThinking,
            onOpenOptions = { showOptionsSheet = true }
        )

        // Device Agents are independent of the local GGUF/LLM model.
        if (availableDeviceAgents.isNotEmpty()) {
            var expanded by remember { mutableStateOf(false) }
            val chosen = availableDeviceAgents.firstOrNull { it.id == selectedDeviceAgentId }
            Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                OutlinedButton(onClick = { expanded = true }) {
                    Text(chosen?.displayName ?: "Local LLM / Chat")
                }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    DropdownMenuItem(text = { Text("Local LLM / Chat") }, onClick = {
                        onSelectDeviceAgent(null); expanded = false
                    })
                    availableDeviceAgents.forEach { descriptor ->
                        DropdownMenuItem(text = { Text(descriptor.displayName) }, onClick = {
                            onSelectDeviceAgent(descriptor.id); expanded = false
                        })
                    }
                }
            }
        }

        // 메시지 목록
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            state = listState,
            contentPadding = PaddingValues(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            itemsIndexed(messages) { index, message ->
                val isLast = index == messages.lastIndex
                val showIndicator = isResponding && isLast && !message.isUser
                MessageBubble(
                    message = message,
                    showGenerating = showIndicator,
                    elapsedText = elapsedText
                )
            }
        }

        if (isAgentEnabled && showReActLog) {
            ReActLogPanel(
                text = reactLogText,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            )
        }

        // 입력창
        ChatInput(
            enabled = !isResponding && (selectedDeviceAgentId != null || (engineState.isModelLoaded && engineState !is InferenceEngine.State.Generating)),
            onSendMessage = onSendMessage
        )
    }

    if (showOptionsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showOptionsSheet = false },
            sheetState = sheetState
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "옵션",
                    style = MaterialTheme.typography.titleMedium
                )

                OptionRow(
                    title = "RAG 활성화",
                    checked = isRagEnabled,
                    enabled = engineState.isModelLoaded,
                    onToggle = onToggleRag
                )

                OptionRow(
                    title = "로컬 Memory 활성화",
                    checked = isMemoryEnabled,
                    enabled = engineState.isModelLoaded,
                    onToggle = onToggleMemory
                )

                OptionRow(
                    title = "서버 Memory 활성화",
                    checked = isServerMemoryEnabled,
                    enabled = engineState.isModelLoaded,
                    onToggle = onToggleServerMemory
                )

                OptionRow(
                    title = "Agent 모드",
                    checked = isAgentEnabled,
                    enabled = engineState.isModelLoaded,
                    onToggle = onToggleAgent
                )

                OptionRow(
                    title = "ReAct 로그 표시",
                    checked = showReActLog,
                    enabled = engineState.isModelLoaded && isAgentEnabled,
                    onToggle = onToggleReActLog
                )

                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}

@Composable
fun ReActLogPanel(
    text: String,
    modifier: Modifier = Modifier
) {
    val scrollState = rememberScrollState()
    LaunchedEffect(text) {
        scrollState.animateScrollTo(scrollState.maxValue)
    }

    Surface(
        modifier = modifier,
        tonalElevation = 0.dp,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 120.dp, max = 200.dp)
                .padding(12.dp)
        ) {
            Text(
                text = "ReAct 로그",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
            ) {
                Text(
                    text = if (text.isBlank()) "대기 중..." else text,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun StatusBar(
    currentModel: ModelInfo?,
    engineState: InferenceEngine.State,
    onLoadModel: () -> Unit,
    onUnloadModel: () -> Unit,
    onStopGeneration: () -> Unit,
    onClearChat: () -> Unit,
    isThinkingEnabled: Boolean,
    isThinkingControlSupported: Boolean,
    onToggleThinking: () -> Unit,
    onOpenOptions: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // 상단: 모델 정보 및 버튼
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = currentModel?.name ?: "모델 없음",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    Text(
                        text = getStateText(engineState),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.fedOpsStatusColors.info
                    )
                }

                // 생성 중일 때는 중지 버튼 표시
                if (engineState is InferenceEngine.State.Generating) {
                    Button(
                        onClick = onStopGeneration,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        )
                    ) {
                        Text("중지")
                    }
                }
                // 모델이 로드되지 않았을 때는 로드 버튼 표시
                else if (currentModel != null && !engineState.isModelLoaded) {
                    Button(
                        onClick = onLoadModel,
                        enabled = engineState is InferenceEngine.State.Initialized
                    ) {
                        Text("모델 로드")
                    }
                }
                // 모델이 로드되어 있을 때는 언로드 버튼 표시
                else if (engineState.isModelLoaded) {
                    Column(horizontalAlignment = Alignment.End) {
                        Button(
                            onClick = onUnloadModel,
                            enabled = engineState is InferenceEngine.State.ModelReady,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.secondary,
                                contentColor = MaterialTheme.colorScheme.onSecondary
                            )
                        ) {
                            Text("모델 언로드")
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        OutlinedButton(
                            onClick = onClearChat,
                            enabled = engineState !is InferenceEngine.State.Generating
                        ) {
                            Text("대화 초기화")
                        }
                    }
                }

                Column(horizontalAlignment = Alignment.End) {
                    if (engineState.isModelLoaded && isThinkingControlSupported) {
                        FilterChip(
                            selected = isThinkingEnabled,
                            onClick = onToggleThinking,
                            enabled = engineState is InferenceEngine.State.ModelReady,
                            label = {
                                Text(
                                    text = if (isThinkingEnabled) "Think On" else "Think Off",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                    }

                    IconButton(
                        onClick = onOpenOptions,
                        enabled = engineState.isModelLoaded
                    ) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = "옵션",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OptionRow(
    title: String,
    checked: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium
        )
        Switch(
            checked = checked,
            onCheckedChange = { onToggle() },
            enabled = enabled
        )
    }
}

@Composable
fun MessageBubble(
    message: Message,
    showGenerating: Boolean,
    elapsedText: String,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = if (message.isUser) Arrangement.End else Arrangement.Start
    ) {
        Column(horizontalAlignment = if (message.isUser) Alignment.End else Alignment.Start) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                color = if (message.isUser) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.surface
                },
                modifier = Modifier.widthIn(max = 300.dp)
            ) {
                Text(
                    text = message.text,
                    modifier = Modifier.padding(12.dp),
                    color = if (message.isUser) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            if (showGenerating) {
                Row(
                    modifier = Modifier
                        .padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(12.dp),
                        strokeWidth = 2.dp
                    )
                    Text(
                        text = "Generating... $elapsedText",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
fun ChatInput(
    enabled: Boolean,
    onSendMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var input by remember { mutableStateOf("") }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("메시지를 입력하세요...") },
                enabled = enabled,
                maxLines = 4
            )

            IconButton(
                onClick = {
                    if (input.isNotBlank()) {
                        onSendMessage(input.trim())
                        input = ""
                    }
                },
                enabled = enabled && input.isNotBlank()
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Send,
                    contentDescription = "전송",
                    tint = if (enabled && input.isNotBlank()) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.fedOpsStatusColors.disabledText
                    }
                )
            }
        }
    }
}

private fun getStateText(state: InferenceEngine.State): String {
    return when (state) {
        is InferenceEngine.State.Uninitialized -> "초기화 전"
        is InferenceEngine.State.Initializing -> "초기화 중..."
        is InferenceEngine.State.Initialized -> "준비됨"
        is InferenceEngine.State.LoadingModel -> "모델 로딩 중..."
        is InferenceEngine.State.UnloadingModel -> "모델 언로드 중..."
        is InferenceEngine.State.ModelReady -> "모델 준비됨"
        is InferenceEngine.State.Benchmarking -> "벤치마크 실행 중..."
        is InferenceEngine.State.ProcessingSystemPrompt -> "시스템 프롬프트 처리 중..."
        is InferenceEngine.State.ProcessingUserPrompt -> "사용자 메시지 처리 중..."
        is InferenceEngine.State.Generating -> "응답 생성 중..."
        is InferenceEngine.State.Error -> "오류: ${state.exception.message}"
    }
}

private fun formatElapsed(ms: Long): String {
    val totalSeconds = ms / 1000.0
    return String.format("%.1fs", totalSeconds)
}
