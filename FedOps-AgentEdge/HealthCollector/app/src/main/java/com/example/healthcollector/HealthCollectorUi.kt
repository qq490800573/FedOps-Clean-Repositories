package com.example.healthcollector

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.healthcollector.health.HealthSyncRange

private enum class AppTab(val label: String) {
    COLLECT("수집"),
    DATABASE("DB 조회"),
    PREDICTION("예측 데이터"),
    ECG("ECG")
}

private data class DbTableGroup(
    val label: String,
    val tables: List<DbTableSummary>
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HealthCollectorScreen(
    healthConnectStatus: String,
    healthSyncStatus: String,
    healthSyncRange: HealthSyncRange,
    environmentSyncStatus: String,

    // MIT-BIH
    mitBihImportStatus: String,

    dbBrowserState: DbBrowserState,
    predictionInputState: PredictionInputState,

    // ECG waveform viewer
    ecgViewerState: EcgViewerState,

    onSelectHealthSyncRange: (HealthSyncRange) -> Unit,
    onSyncHealthConnectData: () -> Unit,
    onRequestLocationAndSyncEnvironment: () -> Unit,

    // MIT-BIH
    onImportMitBihDemo: () -> Unit,

    onDeleteAllDatabaseRows: () -> Unit,
    onRefreshDatabase: () -> Unit,
    onSelectDatabaseTable: (String) -> Unit,
    onPreviousDatabasePage: () -> Unit,
    onNextDatabasePage: () -> Unit,
    onRefreshPredictionInputs: () -> Unit,

    // ECG waveform viewer
    onLoadFirstEcg: () -> Unit,
    onPreviousEcg: () -> Unit,
    onNextEcg: () -> Unit
) {
    var selectedTab by remember {
        mutableStateOf(AppTab.COLLECT)
    }

    MaterialTheme {
        Surface(
            modifier = Modifier.fillMaxSize()
        ) {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = {
                            Text("SBA HealthCollector")
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor =
                                MaterialTheme.colorScheme.surface
                        )
                    )
                },
                bottomBar = {
                    NavigationBar(
                        modifier =
                            Modifier.navigationBarsPadding()
                    ) {
                        AppTab.entries.forEach { tab ->
                            NavigationBarItem(
                                selected =
                                    selectedTab == tab,
                                onClick = {
                                    selectedTab = tab

                                    if (
                                        tab ==
                                        AppTab.DATABASE
                                    ) {
                                        onRefreshDatabase()
                                    }

                                    if (
                                        tab ==
                                        AppTab.PREDICTION
                                    ) {
                                        onRefreshPredictionInputs()
                                    }

                                    if (
                                        tab ==
                                        AppTab.ECG
                                    ) {
                                        onLoadFirstEcg()
                                    }
                                },
                                label = {
                                    Text(tab.label)
                                },
                                icon = {}
                            )
                        }
                    }
                }
            ) { innerPadding ->

                when (selectedTab) {

                    AppTab.COLLECT ->
                        CollectorPage(
                            modifier =
                                Modifier.padding(
                                    innerPadding
                                ),

                            healthConnectStatus =
                                healthConnectStatus,

                            healthSyncStatus =
                                healthSyncStatus,

                            healthSyncRange =
                                healthSyncRange,

                            environmentSyncStatus =
                                environmentSyncStatus,

                            mitBihImportStatus =
                                mitBihImportStatus,

                            onSelectHealthSyncRange =
                                onSelectHealthSyncRange,

                            onSyncHealthConnectData =
                                onSyncHealthConnectData,

                            onRequestLocationAndSyncEnvironment =
                                onRequestLocationAndSyncEnvironment,

                            onImportMitBihDemo =
                                onImportMitBihDemo
                        )

                    AppTab.DATABASE ->
                        DatabasePage(
                            modifier =
                                Modifier.padding(
                                    innerPadding
                                ),

                            state =
                                dbBrowserState,

                            onDeleteAllRows =
                                onDeleteAllDatabaseRows,

                            onRefresh =
                                onRefreshDatabase,

                            onSelectTable =
                                onSelectDatabaseTable,

                            onPreviousPage =
                                onPreviousDatabasePage,

                            onNextPage =
                                onNextDatabasePage
                        )

                    AppTab.PREDICTION ->
                        PredictionDataPage(
                            modifier =
                                Modifier.padding(
                                    innerPadding
                                ),

                            state =
                                predictionInputState,

                            onRefresh =
                                onRefreshPredictionInputs
                        )

                    AppTab.ECG ->
                        EcgViewerPage(
                            modifier =
                                Modifier.padding(
                                    innerPadding
                                ),

                            state =
                                ecgViewerState,

                            onPrevious =
                                onPreviousEcg,

                            onNext =
                                onNextEcg
                        )
                }
            }
        }
    }
}

@Composable
private fun CollectorPage(
    modifier: Modifier,

    healthConnectStatus: String,
    healthSyncStatus: String,
    healthSyncRange: HealthSyncRange,

    environmentSyncStatus: String,

    mitBihImportStatus: String,

    onSelectHealthSyncRange:
        (HealthSyncRange) -> Unit,

    onSyncHealthConnectData:
        () -> Unit,

    onRequestLocationAndSyncEnvironment:
        () -> Unit,

    onImportMitBihDemo:
        () -> Unit
) {

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .verticalScroll(
                    rememberScrollState()
                )
                .padding(16.dp),

        verticalArrangement =
            Arrangement.spacedBy(
                12.dp
            )
    ) {

        HealthConnectCard(
            status =
                healthConnectStatus,

            syncStatus =
                healthSyncStatus,

            syncRange =
                healthSyncRange,

            onSelectSyncRange =
                onSelectHealthSyncRange,

            onSync =
                onSyncHealthConnectData
        )

        EnvironmentCard(
            status =
                environmentSyncStatus,

            onSync =
                onRequestLocationAndSyncEnvironment
        )

        MitBihReplayCard(
            status =
                mitBihImportStatus,

            onImport =
                onImportMitBihDemo
        )
    }
}

@Composable
private fun MitBihReplayCard(
    status: String,
    onImport: () -> Unit
) {

    SectionCard(
        title =
            "MIT-BIH ECG Demo"
    ) {

        Text(
            "MIT-BIH Arrhythmia Database의 실제 ECG 데이터를 " +
                    "Virtual Wearable 데이터로 재생하여 휴대폰의 " +
                    "로컬 Room DB에 저장합니다.",
            style =
                MaterialTheme.typography.bodyMedium
        )

        Text(
            "데이터 흐름",
            style =
                MaterialTheme.typography.titleSmall,
            fontWeight =
                FontWeight.SemiBold
        )

        Text(
            "MIT-BIH → Virtual Wearable → Room DB → ECG Training Data",
            style =
                MaterialTheme.typography.bodySmall
        )

        Text(
            "상태",
            style =
                MaterialTheme.typography.titleSmall,
            fontWeight =
                FontWeight.SemiBold
        )

        Text(
            status,
            style =
                MaterialTheme.typography.bodyMedium
        )

        Button(
            onClick =
                onImport,

            modifier =
                Modifier.fillMaxWidth()
        ) {
            Text(
                "MIT-BIH 데이터 가져오기"
            )
        }
    }
}

@Composable
private fun EcgViewerPage(
    modifier: Modifier,
    state: EcgViewerState,
    onPrevious: () -> Unit,
    onNext: () -> Unit
) {
    Column(
        modifier =
            modifier
                .fillMaxSize()
                .verticalScroll(
                    rememberScrollState()
                )
                .padding(16.dp),

        verticalArrangement =
            Arrangement.spacedBy(
                12.dp
            )
    ) {
        SectionCard(
            title =
                "ECG Waveform"
        ) {
            if (!state.available) {
                Text(
                    state.errorMessage
                        ?: "ECG 데이터를 불러오는 중입니다.",
                    style =
                        MaterialTheme.typography.bodyMedium
                )
            } else {
                Text(
                    "Device: ${state.deviceId}",
                    style =
                        MaterialTheme.typography.bodyMedium
                )

                Text(
                    "Record: ${state.recordId}",
                    style =
                        MaterialTheme.typography.bodyMedium
                )

                Text(
                    "Beat: ${state.beatIndex}",
                    style =
                        MaterialTheme.typography.bodyMedium
                )

                Text(
                    "Class: ${state.labelName} (${state.label})",
                    style =
                        MaterialTheme.typography.bodyMedium,
                    fontWeight =
                        FontWeight.SemiBold
                )

                Text(
                    "Source: ${state.sourceType}",
                    style =
                        MaterialTheme.typography.bodySmall
                )

                Text(
                    "${state.currentIndex + 1} / ${state.totalCount}",
                    style =
                        MaterialTheme.typography.bodySmall
                )

                EcgWaveform(
                    signal =
                        state.signal
                )

                Row(
                    modifier =
                        Modifier.fillMaxWidth(),

                    horizontalArrangement =
                        Arrangement.SpaceBetween
                ) {
                    OutlinedButton(
                        onClick =
                            onPrevious,

                        enabled =
                            state.currentIndex > 0
                    ) {
                        Text("이전")
                    }

                    OutlinedButton(
                        onClick =
                            onNext,

                        enabled =
                            state.currentIndex <
                                    state.totalCount - 1
                    ) {
                        Text("다음")
                    }
                }
            }
        }
    }
}

@Composable
private fun EcgWaveform(
    signal: List<Float>
) {
    if (signal.size < 2) {
        Text(
            "ECG waveform unavailable",
            style =
                MaterialTheme.typography.bodySmall
        )
        return
    }

    val minValue =
        signal.minOrNull()
            ?: 0f

    val maxValue =
        signal.maxOrNull()
            ?: 1f

    val range =
        (maxValue - minValue)
            .takeIf {
                it > 0f
            }
            ?: 1f

    val waveformColor =
        MaterialTheme.colorScheme.primary

    val gridColor =
        MaterialTheme.colorScheme.outline.copy(
            alpha = 0.22f
        )

    Canvas(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(220.dp)
    ) {
        val canvasWidth =
            size.width

        val canvasHeight =
            size.height

        // Simple ECG-style reference grid.
        val verticalLines = 8
        val horizontalLines = 6

        for (i in 0..verticalLines) {
            val x =
                canvasWidth *
                        i /
                        verticalLines

            drawLine(
                color =
                    gridColor,

                start =
                    Offset(
                        x,
                        0f
                    ),

                end =
                    Offset(
                        x,
                        canvasHeight
                    ),

                strokeWidth =
                    1f
            )
        }

        for (i in 0..horizontalLines) {
            val y =
                canvasHeight *
                        i /
                        horizontalLines

            drawLine(
                color =
                    gridColor,

                start =
                    Offset(
                        0f,
                        y
                    ),

                end =
                    Offset(
                        canvasWidth,
                        y
                    ),

                strokeWidth =
                    1f
            )
        }

        val horizontalPadding =
            8f

        val verticalPadding =
            12f

        val drawableWidth =
            (canvasWidth -
                    horizontalPadding * 2f)
                .coerceAtLeast(1f)

        val drawableHeight =
            (canvasHeight -
                    verticalPadding * 2f)
                .coerceAtLeast(1f)

        val stepX =
            drawableWidth /
                    (signal.size - 1)

        for (
        i in 0 until
                signal.size - 1
        ) {
            val normalized1 =
                (signal[i] -
                        minValue) /
                        range

            val normalized2 =
                (signal[i + 1] -
                        minValue) /
                        range

            val x1 =
                horizontalPadding +
                        i * stepX

            val x2 =
                horizontalPadding +
                        (i + 1) * stepX

            val y1 =
                verticalPadding +
                        (1f - normalized1) *
                        drawableHeight

            val y2 =
                verticalPadding +
                        (1f - normalized2) *
                        drawableHeight

            drawLine(
                color =
                    waveformColor,

                start =
                    Offset(
                        x1,
                        y1
                    ),

                end =
                    Offset(
                        x2,
                        y2
                    ),

                strokeWidth =
                    2.5f
            )
        }
    }
}

@Composable
private fun DatabasePage(
    modifier: Modifier,
    state: DbBrowserState,
    onDeleteAllRows: () -> Unit,
    onRefresh: () -> Unit,
    onSelectTable: (String) -> Unit,
    onPreviousPage: () -> Unit,
    onNextPage: () -> Unit
) {

    var showDeleteConfirmDialog by
    remember {
        mutableStateOf(false)
    }

    val tableGroups =
        remember(
            state.tables
        ) {
            buildTableGroups(
                state.tables
            )
        }

    var selectedGroupLabel by
    remember(
        tableGroups
    ) {
        mutableStateOf(
            tableGroups
                .firstOrNull()
                ?.label
                .orEmpty()
        )
    }

    val selectedGroup =
        tableGroups
            .firstOrNull {
                it.label ==
                        selectedGroupLabel
            }
            ?: tableGroups
                .firstOrNull()

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .verticalScroll(
                    rememberScrollState()
                )
                .padding(16.dp),

        verticalArrangement =
            Arrangement.spacedBy(
                12.dp
            )
    ) {

        com.example.healthcollector.fedops.ImportedDatasetsCard()

        SectionCard(
            title =
                "테이블 선택"
        ) {

            Text(
                "데이터베이스 용량: " +
                        state.databaseSizeText,

                style =
                    MaterialTheme.typography
                        .bodyMedium
            )

            Row(
                horizontalArrangement =
                    Arrangement.spacedBy(
                        8.dp
                    )
            ) {

                OutlinedButton(
                    onClick = {
                        showDeleteConfirmDialog =
                            true
                    },
                    colors =
                        ButtonDefaults
                            .outlinedButtonColors(
                                contentColor =
                                    MaterialTheme
                                        .colorScheme
                                        .error
                            )
                ) {
                    Text("전체 삭제")
                }

                Button(
                    onClick =
                        onRefresh
                ) {
                    Text("새로고침")
                }

                Text(
                    "총 ${state.tables.size}개 테이블",
                    style =
                        MaterialTheme.typography
                            .bodyMedium
                )
            }

            state.errorMessage?.let {
                Text(
                    it,
                    color =
                        MaterialTheme
                            .colorScheme
                            .error
                )
            }

            Text(
                "그룹",
                style =
                    MaterialTheme.typography
                        .titleSmall,
                fontWeight =
                    FontWeight.SemiBold
            )

            Row(
                modifier =
                    Modifier.horizontalScroll(
                        rememberScrollState()
                    ),
                horizontalArrangement =
                    Arrangement.spacedBy(
                        8.dp
                    )
            ) {

                tableGroups.forEach {
                        group ->

                    FilterChip(
                        selected =
                            selectedGroup
                                ?.label ==
                                    group.label,

                        onClick = {
                            selectedGroupLabel =
                                group.label
                        },

                        label = {
                            Text(
                                "${group.label} " +
                                        "(${group.tables.size})"
                            )
                        }
                    )
                }
            }

            selectedGroup?.let {
                    group ->

                Text(
                    "테이블",
                    style =
                        MaterialTheme.typography
                            .titleSmall,
                    fontWeight =
                        FontWeight.SemiBold
                )

                Column(
                    verticalArrangement =
                        Arrangement.spacedBy(
                            6.dp
                        )
                ) {

                    group.tables.forEach {
                            table ->

                        TableButton(
                            table =
                                table,

                            selected =
                                state.selectedTable ==
                                        table.name,

                            onClick = {
                                onSelectTable(
                                    table.name
                                )
                            }
                        )
                    }
                }
            }
        }

        SectionCard(
            title =
                state.selectedTable
                    ?: "선택된 테이블 없음"
        ) {

            if (
                state.selectedTotalRows ==
                0
            ) {

                Text(
                    "표시할 row가 없습니다.",
                    style =
                        MaterialTheme.typography
                            .bodyMedium
                )

            } else {

                Row(
                    modifier =
                        Modifier.fillMaxWidth(),

                    horizontalArrangement =
                        Arrangement.spacedBy(
                            8.dp
                        )
                ) {

                    OutlinedButton(
                        onClick =
                            onPreviousPage,

                        enabled =
                            state.canGoPrevious
                    ) {
                        Text("이전")
                    }

                    OutlinedButton(
                        onClick =
                            onNextPage,

                        enabled =
                            state.canGoNext
                    ) {
                        Text("다음")
                    }
                }

                Text(
                    "${state.pageStartRow}-" +
                            "${state.pageEndRow} / " +
                            "${state.selectedTotalRows} rows",

                    style =
                        MaterialTheme.typography
                            .bodyMedium
                )

                state.selectedRows
                    .forEachIndexed {
                            index,
                            row ->

                        DbRowCard(
                            index =
                                state.pageStartRow +
                                        index,

                            row =
                                row
                        )
                    }
            }
        }
    }

    if (
        showDeleteConfirmDialog
    ) {

        AlertDialog(
            onDismissRequest = {
                showDeleteConfirmDialog =
                    false
            },

            title = {
                Text(
                    "전체 DB 데이터 삭제"
                )
            },

            text = {
                Text(
                    "정말로 모든 테이블의 모든 row를 삭제할까요? " +
                            "이 작업은 되돌릴 수 없습니다."
                )
            },

            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirmDialog =
                            false

                        onDeleteAllRows()
                    }
                ) {
                    Text("삭제")
                }
            },

            dismissButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirmDialog =
                            false
                    }
                ) {
                    Text("취소")
                }
            }
        )
    }
}

@Composable
private fun PredictionDataPage(
    modifier: Modifier,
    state: PredictionInputState,
    onRefresh: () -> Unit
) {

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .verticalScroll(
                    rememberScrollState()
                )
                .padding(16.dp),

        verticalArrangement =
            Arrangement.spacedBy(
                12.dp
            )
    ) {

        SectionCard(
            title =
                "예측 모델 입력 데이터"
        ) {

            Button(
                onClick =
                    onRefresh
            ) {
                Text("새로고침")
            }

            state.errorMessage
                ?.let {
                    Text(
                        it,
                        color =
                            MaterialTheme
                                .colorScheme
                                .error
                    )
                }
        }

        PredictionModelCard(
            state.weight
        )

        PredictionModelCard(
            state.steps
        )
    }
}

@Composable
private fun PredictionModelCard(
    model: PredictionModelInputState
) {

    var showDetails by
    remember(
        model.title
    ) {
        mutableStateOf(false)
    }

    SectionCard(
        title =
            model.title
    ) {

        Text(
            model.purpose,
            style =
                MaterialTheme.typography
                    .bodyMedium
        )

        Text(
            "데이터 종류",
            style =
                MaterialTheme.typography
                    .titleSmall,
            fontWeight =
                FontWeight.SemiBold
        )

        Text(
            model.sourceTables
                .joinToString(", "),
            style =
                MaterialTheme.typography
                    .bodySmall
        )

        Text(
            "예측에 사용하는 정보",
            style =
                MaterialTheme.typography
                    .titleSmall,
            fontWeight =
                FontWeight.SemiBold
        )

        if (
            model.fields
                .isEmpty()
        ) {

            Text(
                "아직 표시할 데이터가 없습니다.",
                style =
                    MaterialTheme.typography
                        .bodySmall
            )

        } else {

            model.fields
                .forEach {
                        (name, value) ->

                    Text(
                        "$name: $value",
                        style =
                            MaterialTheme.typography
                                .bodySmall
                    )
                }
        }

        OutlinedButton(
            onClick = {
                showDetails =
                    !showDetails
            },

            modifier =
                Modifier.fillMaxWidth(),

            colors =
                ButtonDefaults
                    .outlinedButtonColors(
                        contentColor =
                            if (
                                model.available
                            ) {

                                MaterialTheme
                                    .colorScheme
                                    .primary

                            } else {

                                MaterialTheme
                                    .colorScheme
                                    .error
                            }
                    )
        ) {

            Text(
                model.statusText
            )
        }

        if (
            showDetails
        ) {

            if (
                model.detailSections
                    .isEmpty()
            ) {

                Text(
                    "확인할 데이터가 없습니다.",
                    style =
                        MaterialTheme.typography
                            .bodySmall
                )

            } else {

                model.detailSections
                    .forEach {
                            section ->

                        Text(
                            section.tableName,
                            style =
                                MaterialTheme.typography
                                    .titleSmall,
                            fontWeight =
                                FontWeight.SemiBold
                        )

                        if (
                            section.rows
                                .isEmpty()
                        ) {

                            Text(
                                "표시할 row가 없습니다.",
                                style =
                                    MaterialTheme.typography
                                        .bodySmall
                            )

                        } else {

                            section.rows
                                .forEachIndexed {
                                        index,
                                        row ->

                                    DbRowCard(
                                        index =
                                            index + 1,

                                        row =
                                            row
                                    )
                                }
                        }
                    }
            }
        }
    }
}

@Composable
private fun TableButton(
    table: DbTableSummary,
    selected: Boolean,
    onClick: () -> Unit
) {

    val displayName =
        tableDisplayName(
            table.name
        )

    if (
        selected
    ) {

        Button(
            onClick =
                onClick,

            modifier =
                Modifier.fillMaxWidth()
        ) {

            TableButtonLabel(
                displayName =
                    displayName,

                tableName =
                    table.name,

                rowCount =
                    table.rowCount
            )
        }

    } else {

        OutlinedButton(
            onClick =
                onClick,

            modifier =
                Modifier.fillMaxWidth()
        ) {

            TableButtonLabel(
                displayName =
                    displayName,

                tableName =
                    table.name,

                rowCount =
                    table.rowCount
            )
        }
    }
}

@Composable
private fun TableButtonLabel(
    displayName: String,
    tableName: String,
    rowCount: Int
) {

    Column(
        modifier =
            Modifier.fillMaxWidth(),

        verticalArrangement =
            Arrangement.spacedBy(
                2.dp
            )
    ) {

        Text(
            "$displayName  $rowCount rows",

            style =
                MaterialTheme.typography
                    .bodyMedium,

            fontWeight =
                FontWeight.SemiBold
        )

        Text(
            tableName,

            style =
                MaterialTheme.typography
                    .bodySmall
        )
    }
}

@Composable
private fun DbRowCard(
    index: Int,
    row: DbTableRow
) {

    Card(
        modifier =
            Modifier.fillMaxWidth(),

        shape =
            MaterialTheme.shapes
                .small,

        colors =
            CardDefaults.cardColors(
                containerColor =
                    MaterialTheme
                        .colorScheme
                        .surface
            )
    ) {

        Column(
            modifier =
                Modifier.padding(
                    12.dp
                ),

            verticalArrangement =
                Arrangement.spacedBy(
                    4.dp
                )
        ) {

            Text(
                "#$index",
                fontWeight =
                    FontWeight.SemiBold
            )

            row.values.forEach {
                    (column, value) ->

                Text(
                    "$column: $value",

                    style =
                        MaterialTheme.typography
                            .bodySmall
                )
            }
        }
    }
}

@Composable
private fun HealthConnectCard(
    status: String,
    syncStatus: String,
    syncRange: HealthSyncRange,
    onSelectSyncRange: (HealthSyncRange) -> Unit,
    onSync: () -> Unit
) {

    SectionCard(
        title =
            "Health Connect"
    ) {

        Text(
            status,
            style =
                MaterialTheme.typography
                    .bodyMedium
        )

        Text(
            syncStatus,
            style =
                MaterialTheme.typography
                    .bodyMedium
        )

        Text(
            "동기화 기간",

            style =
                MaterialTheme.typography
                    .titleSmall,

            fontWeight =
                FontWeight.SemiBold
        )

        Row(
            modifier =
                Modifier.horizontalScroll(
                    rememberScrollState()
                ),

            horizontalArrangement =
                Arrangement.spacedBy(
                    8.dp
                )
        ) {

            HealthSyncRange.entries
                .forEach {
                        range ->

                    FilterChip(
                        selected =
                            syncRange ==
                                    range,

                        onClick = {
                            onSelectSyncRange(
                                range
                            )
                        },

                        label = {
                            Text(
                                range.label
                            )
                        }
                    )
                }
        }

        Button(
            onClick =
                onSync
        ) {

            Text(
                "동기화"
            )
        }
    }
}

@Composable
private fun EnvironmentCard(
    status: String,
    onSync: () -> Unit
) {

    SectionCard(
        title =
            "환경 정보"
    ) {

        Text(
            status,

            style =
                MaterialTheme.typography
                    .bodyMedium
        )

        Button(
            onClick =
                onSync
        ) {

            Text(
                "현재 위치로 동기화"
            )
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content:
    @Composable
    ColumnScope.() -> Unit
) {

    Card(
        modifier =
            Modifier.fillMaxWidth(),

        shape =
            MaterialTheme.shapes
                .small,

        colors =
            CardDefaults.cardColors(
                containerColor =
                    MaterialTheme
                        .colorScheme
                        .surfaceVariant
            )
    ) {

        Column(
            modifier =
                Modifier.padding(
                    16.dp
                ),

            verticalArrangement =
                Arrangement.spacedBy(
                    10.dp
                )
        ) {

            Text(
                title,

                style =
                    MaterialTheme.typography
                        .titleMedium,

                fontWeight =
                    FontWeight.SemiBold
            )

            Spacer(
                modifier =
                    Modifier.height(
                        2.dp
                    )
            )

            content()
        }
    }
}

private fun buildTableGroups(
    tables:
    List<DbTableSummary>
): List<DbTableGroup> {

    val tableByName =
        tables.associateBy {
            it.name
        }

    return dbGroupDefinitions
        .mapNotNull {
                (label, names) ->

            val groupTables =
                names.mapNotNull(
                    tableByName::get
                )

            if (
                groupTables.isEmpty()
            ) {

                null

            } else {

                DbTableGroup(
                    label,
                    groupTables
                )
            }
        }
}

private val dbGroupDefinitions =
    listOf(

        "행정/검진" to
                listOf(
                    "basic_treat_records",
                    "prescribe_drug_records",
                    "health_checkup_records",
                    "health_checkup_detail_records"
                ),

        "기본 건강" to
                listOf(
                    "sleep_records",
                    "hourly_steps",
                    "step_records"
                ),

        "체온/신체 측정" to
                listOf(
                    "height_records",
                    "weight_records",
                    "body_fat_records",
                    "body_temperature_records",
                    "skin_temperature_records",
                    "skin_temperature_delta_records"
                ),

        "활동/운동" to
                listOf(
                    "distance_records",
                    "daily_distance_summary",
                    "exercise_session_records",
                    "active_calories_burned_records",
                    "total_calories_burned_records",
                    "power_records",
                    "speed_records",
                    "elevation_gained_records",
                    "floors_climbed_records",
                    "vo2_max_records"
                ),

        "심혈관/호흡" to
                listOf(
                    "blood_pressure_records",
                    "heart_rate_records",
                    "heart_rate_variability_records",
                    "resting_heart_rate_records",
                    "oxygen_saturation_records",
                    "respiratory_rate_records",

                    // ECG
                    "ecg_beat_records"
                ),

        "영양/대사" to
                listOf(
                    "basal_metabolic_rate_records",
                    "blood_glucose_records",
                    "nutrition_records",
                    "hydration_records"
                ),

        "여성 건강" to
                listOf(
                    "intermenstrual_bleeding_records",
                    "menstruation_period_records",
                    "menstruation_flow_records"
                ),

        "환경" to
                listOf(
                    "environment_records"
                )
    )

private fun tableDisplayName(
    tableName: String
): String =
    tableLabels[tableName]
        ?: tableName

private val tableLabels =
    mapOf(

        "basic_treat_records" to
                "진료 기록",

        "prescribe_drug_records" to
                "처방 기록",

        "health_checkup_records" to
                "건강검진 요약",

        "health_checkup_detail_records" to
                "건강검진 상세",

        "height_records" to
                "키",

        "weight_records" to
                "체중",

        "sleep_records" to
                "수면",

        "hourly_steps" to
                "시간별 걸음수",

        "step_records" to
                "걸음수 원본",

        "distance_records" to
                "거리 원본",

        "daily_distance_summary" to
                "일별 거리 요약",

        "exercise_session_records" to
                "운동 세션",

        "active_calories_burned_records" to
                "활동 칼로리",

        "total_calories_burned_records" to
                "총 칼로리",

        "power_records" to
                "파워",

        "speed_records" to
                "속도",

        "elevation_gained_records" to
                "상승 고도",

        "floors_climbed_records" to
                "오른 층수",

        "vo2_max_records" to
                "최대 산소 섭취량",

        "blood_pressure_records" to
                "혈압",

        "heart_rate_records" to
                "심박수",

        "heart_rate_variability_records" to
                "심박 변이도",

        "resting_heart_rate_records" to
                "안정 시 심박수",

        "oxygen_saturation_records" to
                "산소포화도",

        "respiratory_rate_records" to
                "호흡수",

        // ECG
        "ecg_beat_records" to
                "ECG 심박 데이터",

        "basal_metabolic_rate_records" to
                "기초대사율",

        "blood_glucose_records" to
                "혈당",

        "body_fat_records" to
                "체지방",

        "body_temperature_records" to
                "체온",

        "nutrition_records" to
                "영양",

        "hydration_records" to
                "수분 섭취",

        "intermenstrual_bleeding_records" to
                "부정 출혈",

        "menstruation_period_records" to
                "월경 기간",

        "menstruation_flow_records" to
                "월경량",

        "skin_temperature_records" to
                "피부 온도",

        "skin_temperature_delta_records" to
                "피부 온도 변화",

        "environment_records" to
                "환경 정보"
    )