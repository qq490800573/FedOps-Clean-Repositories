package com.example.healthcollector

import android.app.Application
import androidx.health.connect.client.HealthConnectClient
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.sqlite.db.SimpleSQLiteQuery
import com.example.healthcollector.aidl.PredictionInputRepository
import com.example.healthcollector.database.AppDatabase
import com.example.healthcollector.environment.EnvironmentSyncService
import com.example.healthcollector.wearable.MitBihReplayDataSource
import com.example.healthcollector.health.HealthConnectSyncService
import com.example.healthcollector.health.HealthSyncRange
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime

class HealthCollectorViewModel(app: Application) : AndroidViewModel(app) {

    private val application = app

    private val db = AppDatabase.getInstance(app)

    private val healthConnectSyncService =
        HealthConnectSyncService(app, db)

    private val environmentSyncService =
        EnvironmentSyncService(
            app,
            db,
            BuildConfig.OPENWEATHER_API_KEY
        )

    private val predictionInputRepository =
        PredictionInputRepository(db)

    /*
     * MIT-BIH Replay source.
     *
     * It reads mitbih_demo.json from assets and writes normalized
     * ECG beat records into Room through EcgBeatDao.
     */
    private val mitBihReplayDataSource =
        MitBihReplayDataSource(
            context = app,
            db = db
        )

    private val _healthConnectStatus =
        MutableStateFlow("Health Connect 상태 확인 전")

    val healthConnectStatus: StateFlow<String> =
        _healthConnectStatus.asStateFlow()

    private val _healthSyncStatus =
        MutableStateFlow("동기화 전")

    val healthSyncStatus: StateFlow<String> =
        _healthSyncStatus.asStateFlow()

    private val _healthSyncRange =
        MutableStateFlow(HealthSyncRange.RECENT_30_DAYS)

    val healthSyncRange: StateFlow<HealthSyncRange> =
        _healthSyncRange.asStateFlow()

    private val _environmentSyncStatus =
        MutableStateFlow("환경 정보 동기화 전")

    val environmentSyncStatus: StateFlow<String> =
        _environmentSyncStatus.asStateFlow()

    /*
     * MIT-BIH import status.
     *
     * This will later be observed by the Compose UI.
     */
    private val _mitBihImportStatus =
        MutableStateFlow("MIT-BIH 데이터 미가져옴")

    val mitBihImportStatus: StateFlow<String> =
        _mitBihImportStatus.asStateFlow()

    private val _dbBrowserState =
        MutableStateFlow(DbBrowserState())

    val dbBrowserState: StateFlow<DbBrowserState> =
        _dbBrowserState.asStateFlow()

    private val _predictionInputState =
        MutableStateFlow(PredictionInputState())

    val predictionInputState: StateFlow<PredictionInputState> =
        _predictionInputState.asStateFlow()

    /*
     * ECG waveform viewer state.
     *
     * Data is read from Room (ecg_beat_records), not directly from assets.
     */
    private val _ecgViewerState =
        MutableStateFlow(EcgViewerState())

    val ecgViewerState: StateFlow<EcgViewerState> =
        _ecgViewerState.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            refreshDatabaseBrowser()
            refreshPredictionInputs()
        }
    }

    fun healthConnectPermissionContract() =
        androidx.health.connect.client.PermissionController
            .createRequestPermissionResultContract()

    fun healthConnectPermissions(): Set<String> =
        healthConnectSyncService.permissionsFor(
            _healthSyncRange.value
        )

    fun canRequestHealthConnectPermissions(): Boolean =
        healthConnectSyncService.availabilityStatus() ==
                HealthConnectClient.SDK_AVAILABLE

    fun markHealthConnectPermissionRequestUnavailable(
        reason: String
    ) {
        _healthConnectStatus.value =
            "Health Connect 권한 요청 불가: $reason"
    }

    fun syncHealthConnectDataWithPermissionGate(
        requestPermissions: (Set<String>) -> Unit
    ) {
        viewModelScope.launch {

            if (!canRequestHealthConnectPermissions()) {
                _healthConnectStatus.value =
                    "Health Connect 사용 불가 또는 설치/업데이트 필요"

                return@launch
            }

            val missing =
                missingHealthConnectPermissions()

            if (missing.isEmpty()) {

                syncHealthConnectData()

            } else {

                _healthConnectStatus.value =
                    _healthSyncRange.value.permissionBlockedMessage

                _healthSyncStatus.value =
                    "권한 허용 후 동기화가 진행됩니다"

                requestPermissions(
                    healthConnectPermissions()
                )
            }
        }
    }

    fun syncHealthConnectDataIfPermissionsGranted() {

        viewModelScope.launch {

            val missing =
                missingHealthConnectPermissions()

            if (missing.isEmpty()) {

                syncHealthConnectData()

            } else {

                _healthConnectStatus.value =
                    _healthSyncRange.value.permissionBlockedMessage

                _healthSyncStatus.value =
                    _healthSyncRange.value.permissionBlockedMessage
            }
        }
    }

    fun refreshHealthConnectStatus() {

        viewModelScope.launch {

            if (!canRequestHealthConnectPermissions()) {

                _healthConnectStatus.value =
                    "Health Connect 사용 불가 또는 설치/업데이트 필요"

                return@launch
            }

            val missing =
                missingHealthConnectPermissions()

            _healthConnectStatus.value =
                if (missing.isEmpty()) {

                    "Health Connect 권한 허용됨"

                } else {

                    _healthSyncRange.value.permissionBlockedMessage
                }
        }
    }

    private suspend fun missingHealthConnectPermissions(): Set<String> =
        runCatching {

            healthConnectSyncService
                .missingPermissions(
                    _healthSyncRange.value
                )

        }.getOrDefault(
            healthConnectPermissions()
        )

    fun syncHealthConnectData() {

        viewModelScope.launch {

            val range =
                _healthSyncRange.value

            _healthSyncStatus.value =
                "Health Connect 동기화 중 (${range.label})"

            val result =
                healthConnectSyncService.syncRecent(range)

            _healthSyncStatus.value =
                result.fold(

                    onSuccess = {
                        it.toDisplayText()
                    },

                    onFailure = {
                        "Health Connect 동기화 실패: " +
                                (it.message ?: "unknown error")
                    }
                )

            refreshHealthConnectStatus()
        }
    }

    fun selectHealthSyncRange(
        range: HealthSyncRange
    ) {

        _healthSyncRange.value = range

        refreshHealthConnectStatus()
    }

    fun syncEnvironmentData() {

        viewModelScope.launch {

            _environmentSyncStatus.value =
                "환경 정보 동기화 중"

            val result =
                environmentSyncService
                    .syncCurrentLocation()

            _environmentSyncStatus.value =
                result.fold(

                    onSuccess = {

                        "환경 정보 저장 완료: " +
                                "${it.recordedAt} " +
                                "${it.temperature ?: "-"}°C / " +
                                "PM10 ${it.pm10 ?: "-"}"
                    },

                    onFailure = {

                        "환경 정보 동기화 실패: " +
                                (it.message ?: "unknown error")
                    }
                )
        }
    }

    fun hasLocationPermission(): Boolean =
        environmentSyncService
            .hasLocationPermission()

    /*
     * Import the MIT-BIH demo JSON into Room.
     *
     * Current flow:
     *
     * assets/mitbih_demo.json
     *        ↓
     * MitBihReplayDataSource
     *        ↓
     * EcgBeatEntity
     *        ↓
     * EcgBeatDao
     *        ↓
     * ecg_beat_records
     */
    fun importMitBihDemo() {

        viewModelScope.launch(Dispatchers.IO) {

            try {

                _mitBihImportStatus.value =
                    "MIT-BIH 데이터 가져오는 중..."

                val connected =
                    mitBihReplayDataSource.connect()

                if (!connected) {

                    _mitBihImportStatus.value =
                        "MIT-BIH 연결 실패"

                    return@launch
                }

                val importedCount =
                    mitBihReplayDataSource
                        .syncToLocalDatabase()

                _mitBihImportStatus.value =
                    "MIT-BIH ${importedCount}개 샘플 가져오기 완료"

                /*
                 * Refresh the internal DB browser immediately so the new
                 * ecg_beat_records count becomes visible in the app.
                 */
                refreshDatabaseBrowser()

                /*
                 * No ECG prediction input exists yet, but keeping the
                 * general prediction state refreshed is harmless and
                 * consistent with the existing app workflow.
                 */
                refreshPredictionInputs()

            } catch (e: Exception) {

                _mitBihImportStatus.value =
                    "MIT-BIH 가져오기 실패: " +
                            (e.message ?: "unknown error")
            }
        }
    }

    /*
     * ECG waveform viewer
     *
     * Flow:
     * Room ecg_beat_records
     *      ↓
     * EcgBeatDao.getBeatAt(offset)
     *      ↓
     * signalJson
     *      ↓
     * List<Float>
     *      ↓
     * EcgViewerState
     */
    fun loadFirstEcgBeat() {
        loadEcgBeat(0)
    }

    fun loadPreviousEcgBeat() {
        val state = _ecgViewerState.value

        if (state.available && state.currentIndex > 0) {
            loadEcgBeat(state.currentIndex - 1)
        }
    }

    fun loadNextEcgBeat() {
        val state = _ecgViewerState.value

        if (
            state.available &&
            state.currentIndex < state.totalCount - 1
        ) {
            loadEcgBeat(state.currentIndex + 1)
        }
    }

    private fun loadEcgBeat(index: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val dao = db.ecgBeatDao()
                val totalCount = dao.getCount()

                if (totalCount <= 0) {
                    _ecgViewerState.value =
                        EcgViewerState(
                            available = false,
                            currentIndex = 0,
                            totalCount = 0,
                            errorMessage = "ECG 데이터가 없습니다."
                        )
                    return@launch
                }

                val safeIndex =
                    index.coerceIn(
                        0,
                        totalCount - 1
                    )

                val beat =
                    dao.getBeatAt(safeIndex)

                if (beat == null) {
                    _ecgViewerState.value =
                        EcgViewerState(
                            available = false,
                            currentIndex = safeIndex,
                            totalCount = totalCount,
                            errorMessage = "ECG 데이터를 불러올 수 없습니다."
                        )
                    return@launch
                }

                val signalArray =
                    JSONArray(beat.signalJson)

                val signal =
                    List(signalArray.length()) { signalIndex ->
                        signalArray
                            .optDouble(signalIndex)
                            .toFloat()
                    }

                _ecgViewerState.value =
                    EcgViewerState(
                        available = true,
                        currentIndex = safeIndex,
                        totalCount = totalCount,
                        sampleId = beat.sampleId,
                        deviceId = beat.deviceId,
                        recordId = beat.recordId,
                        beatIndex = beat.beatIndex,
                        recordedAt = beat.recordedAt,
                        label = beat.label,
                        labelName = beat.labelName,
                        sourceType = beat.sourceType,
                        signal = signal,
                        errorMessage = null
                    )

            } catch (e: Exception) {
                _ecgViewerState.value =
                    _ecgViewerState.value.copy(
                        available = false,
                        errorMessage =
                            e.message ?: "ECG load failed"
                    )
            }
        }
    }

    fun refreshDatabaseBrowser() {

        viewModelScope.launch(
            Dispatchers.IO
        ) {

            runCatching {

                val tables =
                    loadTableSummaries()

                val selected =
                    _dbBrowserState.value
                        .selectedTable
                        ?.takeIf { table ->
                            tables.any {
                                it.name == table
                            }
                        }
                        ?: defaultSelectedTable(
                            tables
                        )

                val totalRows =
                    selected
                        ?.let(::countRows)
                        ?: 0

                val pageIndex =
                    _dbBrowserState.value
                        .pageIndex
                        .coerceIn(
                            0,
                            lastPageIndex(
                                totalRows
                            )
                        )

                DbBrowserState(

                    tables = tables,

                    selectedTable = selected,

                    selectedRows =
                        selected
                            ?.let {
                                loadTableRows(
                                    it,
                                    pageIndex
                                )
                            }
                            .orEmpty(),

                    selectedTotalRows =
                        totalRows,

                    pageIndex =
                        pageIndex,

                    pageSize =
                        DB_PAGE_SIZE,

                    databaseSizeBytes =
                        databaseSizeBytes()
                )

            }.onSuccess { state ->

                _dbBrowserState.value =
                    state

            }.onFailure { error ->

                _dbBrowserState.value =
                    _dbBrowserState.value
                        .copy(
                            errorMessage =
                                error.message
                                    ?: "DB 조회 실패"
                        )
            }
        }
    }

    fun selectDatabaseTable(
        tableName: String
    ) {

        if (!isSafeIdentifier(tableName)) {
            return
        }

        viewModelScope.launch(
            Dispatchers.IO
        ) {

            runCatching {

                val totalRows =
                    countRows(
                        tableName
                    )

                _dbBrowserState.value
                    .copy(

                        selectedTable =
                            tableName,

                        selectedRows =
                            loadTableRows(
                                tableName,
                                pageIndex = 0
                            ),

                        selectedTotalRows =
                            totalRows,

                        pageIndex = 0,

                        pageSize =
                            DB_PAGE_SIZE,

                        databaseSizeBytes =
                            databaseSizeBytes(),

                        errorMessage = null
                    )

            }.onSuccess { state ->

                _dbBrowserState.value =
                    state

            }.onFailure { error ->

                _dbBrowserState.value =
                    _dbBrowserState.value
                        .copy(
                            errorMessage =
                                error.message
                                    ?: "테이블 조회 실패"
                        )
            }
        }
    }

    fun goToPreviousDatabasePage() {

        val tableName =
            _dbBrowserState.value
                .selectedTable
                ?: return

        val targetPage =
            (_dbBrowserState.value.pageIndex - 1)
                .coerceAtLeast(0)

        loadDatabasePage(
            tableName,
            targetPage
        )
    }

    fun goToNextDatabasePage() {

        val tableName =
            _dbBrowserState.value
                .selectedTable
                ?: return

        val targetPage =
            (_dbBrowserState.value.pageIndex + 1)
                .coerceAtMost(
                    lastPageIndex(
                        _dbBrowserState.value
                            .selectedTotalRows
                    )
                )

        loadDatabasePage(
            tableName,
            targetPage
        )
    }

    fun deleteAllDatabaseRows() {

        viewModelScope.launch(
            Dispatchers.IO
        ) {

            runCatching {

                val tables =
                    loadTableNames()

                val database =
                    db.openHelper
                        .writableDatabase

                database.beginTransaction()

                try {

                    tables.forEach { table ->

                        database.execSQL(
                            "DELETE FROM $table"
                        )
                    }

                    runCatching {

                        database.execSQL(
                            "DELETE FROM sqlite_sequence " +
                                    "WHERE name IN (" +
                                    tables.joinToString(
                                        ","
                                    ) {
                                        "'$it'"
                                    } +
                                    ")"
                        )
                    }

                    database.setTransactionSuccessful()

                } finally {

                    database.endTransaction()
                }

                val summaries =
                    loadTableSummaries()

                val selected =
                    _dbBrowserState.value
                        .selectedTable
                        ?.takeIf { table ->
                            summaries.any {
                                it.name == table
                            }
                        }
                        ?: defaultSelectedTable(
                            summaries
                        )

                DbBrowserState(

                    tables =
                        summaries,

                    selectedTable =
                        selected,

                    selectedRows =
                        emptyList(),

                    selectedTotalRows =
                        0,

                    pageIndex =
                        0,

                    pageSize =
                        DB_PAGE_SIZE,

                    databaseSizeBytes =
                        databaseSizeBytes()
                )

            }.onSuccess { state ->

                _dbBrowserState.value =
                    state

            }.onFailure { error ->

                _dbBrowserState.value =
                    _dbBrowserState.value
                        .copy(
                            errorMessage =
                                error.message
                                    ?: "DB delete failed"
                        )
            }
        }
    }

    fun refreshPredictionInputs() {

        viewModelScope.launch(
            Dispatchers.IO
        ) {

            runCatching {

                val weightPayload =
                    predictionInputRepository
                        .buildWeightPredictionInputJson()

                val stepsPayload =
                    predictionInputRepository
                        .buildStepsPredictionInputJson()

                PredictionInputState(

                    weight =
                        buildWeightPredictionState(
                            weightPayload
                        ),

                    steps =
                        buildStepsPredictionState(
                            stepsPayload
                        )
                )

            }.onSuccess { state ->

                _predictionInputState.value =
                    state

            }.onFailure { error ->

                _predictionInputState.value =
                    _predictionInputState.value
                        .copy(
                            errorMessage =
                                error.message
                                    ?: "Prediction input load failed"
                        )
            }
        }
    }

    private fun loadDatabasePage(
        tableName: String,
        pageIndex: Int
    ) {

        if (!isSafeIdentifier(tableName)) {
            return
        }

        viewModelScope.launch(
            Dispatchers.IO
        ) {

            runCatching {

                val totalRows =
                    countRows(
                        tableName
                    )

                val safePageIndex =
                    pageIndex.coerceIn(
                        0,
                        lastPageIndex(
                            totalRows
                        )
                    )

                _dbBrowserState.value
                    .copy(

                        selectedTable =
                            tableName,

                        selectedRows =
                            loadTableRows(
                                tableName,
                                safePageIndex
                            ),

                        selectedTotalRows =
                            totalRows,

                        pageIndex =
                            safePageIndex,

                        pageSize =
                            DB_PAGE_SIZE,

                        databaseSizeBytes =
                            databaseSizeBytes(),

                        errorMessage = null
                    )

            }.onSuccess { state ->

                _dbBrowserState.value =
                    state

            }.onFailure { error ->

                _dbBrowserState.value =
                    _dbBrowserState.value
                        .copy(
                            errorMessage =
                                error.message
                                    ?: "DB page load failed"
                        )
            }
        }
    }

    private fun loadTableSummaries():
            List<DbTableSummary> {

        return loadTableNames()
            .map { table ->

                DbTableSummary(
                    name = table,
                    rowCount =
                        countRows(
                            table
                        )
                )
            }
    }

    private fun loadTableNames():
            List<String> {

        val database =
            db.openHelper
                .readableDatabase

        return database.query(

            SimpleSQLiteQuery(
                """
                SELECT name
                FROM sqlite_master
                WHERE type = 'table'
                  AND name NOT LIKE 'sqlite_%'
                  AND name NOT IN (
                      'android_metadata',
                      'room_master_table'
                  )
                ORDER BY name
                """.trimIndent()
            )

        ).use { cursor ->

            buildList {

                while (
                    cursor.moveToNext()
                ) {

                    val name =
                        cursor.getString(0)

                    if (
                        isSafeIdentifier(
                            name
                        )
                    ) {

                        add(name)
                    }
                }
            }
        }
    }

    private fun countRows(
        tableName: String
    ): Int {

        return db.openHelper
            .readableDatabase
            .query(
                SimpleSQLiteQuery(
                    "SELECT COUNT(*) " +
                            "FROM $tableName"
                )
            )
            .use { cursor ->

                if (
                    cursor.moveToFirst()
                ) {

                    cursor.getInt(0)

                } else {

                    0
                }
            }
    }

    private fun databaseSizeBytes():
            Long {

        val names =
            listOf(
                DATABASE_NAME,
                "$DATABASE_NAME-wal",
                "$DATABASE_NAME-shm"
            )

        return names.sumOf { name ->

            application
                .getDatabasePath(
                    name
                )
                .takeIf {
                    it.exists()
                }
                ?.length()
                ?: 0L
        }
    }

    private fun loadTableRows(
        tableName: String,
        pageIndex: Int
    ): List<DbTableRow> {

        require(
            isSafeIdentifier(
                tableName
            )
        ) {
            "Invalid table name"
        }

        val database =
            db.openHelper
                .readableDatabase

        val offset =
            pageIndex *
                    DB_PAGE_SIZE

        return database.query(

            SimpleSQLiteQuery(
                "SELECT * FROM $tableName " +
                        "ORDER BY rowid DESC " +
                        "LIMIT $DB_PAGE_SIZE " +
                        "OFFSET $offset"
            )

        ).use { cursor ->

            val columnNames =
                cursor.columnNames
                    .toList()

            buildList {

                while (
                    cursor.moveToNext()
                ) {

                    val values =
                        columnNames
                            .mapIndexed {
                                    index,
                                    columnName ->

                                columnName to
                                        cursor.valueAt(
                                            index
                                        )
                            }

                    add(
                        DbTableRow(
                            values
                        )
                    )
                }
            }
        }
    }

    private fun isSafeIdentifier(
        value: String
    ): Boolean =
        value.matches(
            Regex(
                "[A-Za-z_][A-Za-z0-9_]*"
            )
        )

    private fun lastPageIndex(
        totalRows: Int
    ): Int =
        if (totalRows <= 0) {

            0

        } else {

            (totalRows - 1) /
                    DB_PAGE_SIZE
        }

    private fun defaultSelectedTable(
        tables: List<DbTableSummary>
    ): String? {

        val tableNames =
            tables
                .map {
                    it.name
                }
                .toSet()

        return DB_DEFAULT_TABLE_ORDER
            .firstOrNull {
                it in tableNames
            }
            ?: tables
                .firstOrNull()
                ?.name
    }

    private fun android.database.Cursor
            .valueAt(
        index: Int
    ): String {

        return when (
            getType(index)
        ) {

            android.database.Cursor
                .FIELD_TYPE_NULL ->
                "NULL"

            android.database.Cursor
                .FIELD_TYPE_INTEGER ->
                getLong(index)
                    .toString()

            android.database.Cursor
                .FIELD_TYPE_FLOAT ->
                getDouble(index)
                    .toString()

            android.database.Cursor
                .FIELD_TYPE_STRING ->
                getString(index)

            android.database.Cursor
                .FIELD_TYPE_BLOB ->
                "<BLOB ${
                    getBlob(index)
                        ?.size
                        ?: 0
                } bytes>"

            else ->
                ""
        }
    }

    private fun buildWeightPredictionState(
        payloadJson: String
    ): PredictionModelInputState {

        val json =
            JSONObject(
                payloadJson
            )

        val available =
            json.optBoolean(
                "available",
                false
            )

        val required =
            json.optInt(
                "required",
                PredictionInputRepository
                    .DEFAULT_WEIGHT_SEQUENCE_LENGTH
            )

        val count =
            json.optInt(
                "count",
                0
            )

        val fields =
            if (available) {

                listOf(

                    "최근 체중 측정일" to
                            previewEpochDayArray(
                                json.optJSONArray(
                                    "dates"
                                )
                            ),

                    "최근 체중 값" to
                            previewJsonArray(
                                json.optJSONArray(
                                    "weights"
                                ),
                                suffix = "kg"
                            ),

                    "키와 체중으로 계산한 BMI" to
                            previewJsonArray(
                                json.optJSONArray(
                                    "bmis"
                                )
                            )
                )

            } else {

                listOf(
                    "부족한 데이터" to
                            missingDataMessage(
                                json.optString(
                                    "message",
                                    "Not enough data"
                                )
                            )
                )
            }

        return PredictionModelInputState(

            title =
                "체중 예측 모델",

            purpose =
                "최근 체중 기록 5건과 최신 키 1건을 사용해 BMI를 계산하여, " +
                        "이 값들을 바탕으로 체중 변화를 예측합니다.",

            sourceTables =
                listOf(
                    "체중(weight_records)",
                    "키(height_records)"
                ),

            available =
                available,

            statusText =
                availabilityText(
                    available,
                    count,
                    required
                ),

            fields =
                fields,

            detailSections =
                listOf(

                    PredictionDetailSection(

                        tableName =
                            "weight_records",

                        rows =
                            loadLatestTableRows(
                                "weight_records",
                                limit = 5
                            )
                    ),

                    PredictionDetailSection(

                        tableName =
                            "height_records",

                        rows =
                            loadLatestTableRows(
                                "height_records",
                                limit = 1
                            )
                    )
                ),

            payloadJson =
                payloadJson
        )
    }

    private fun buildStepsPredictionState(
        payloadJson: String
    ): PredictionModelInputState {

        val json =
            JSONObject(
                payloadJson
            )

        val available =
            json.optBoolean(
                "available",
                false
            )

        val required =
            json.optInt(
                "required",
                PredictionInputRepository
                    .DEFAULT_STEPS_WINDOW_HOURS
            )

        val count =
            json.optInt(
                "count",
                0
            )

        val fields =
            if (available) {

                listOf(

                    "최근 48시간 시간별 걸음 수" to
                            previewJsonArray(
                                json.optJSONArray(
                                    "stepsWindow"
                                ),
                                suffix = "걸음"
                            ),

                    "가져오는 기간" to
                            formatDateTimeRange(
                                json.optString(
                                    "windowStart",
                                    ""
                                ),
                                json.optString(
                                    "windowEnd",
                                    ""
                                )
                            )
                )

            } else {

                listOf(
                    "부족한 데이터" to
                            missingDataMessage(
                                json.optString(
                                    "message",
                                    "Not enough data"
                                )
                            )
                )
            }

        return PredictionModelInputState(

            title =
                "걸음 수 예측 모델",

            purpose =
                "최근 48시간 동안의 시간별 걸음 수를 가져옵니다. " +
                        "빠진 시간은 0 걸음으로 채워서 같은 형태의 예측 정보를 만듭니다.",

            sourceTables =
                listOf(
                    "시간별 걸음 수(hourly_steps)"
                ),

            available =
                available,

            statusText =
                availabilityText(
                    available,
                    count,
                    required
                ),

            fields =
                fields,

            detailSections =
                listOf(

                    PredictionDetailSection(

                        tableName =
                            "hourly_steps",

                        rows =
                            loadLatestTableRows(
                                "hourly_steps",
                                limit = 48
                            )
                    )
                ),

            payloadJson =
                payloadJson
        )
    }

    private fun loadLatestTableRows(
        tableName: String,
        limit: Int
    ): List<DbTableRow> {

        require(
            isSafeIdentifier(
                tableName
            )
        ) {
            "Invalid table name"
        }

        val safeLimit =
            limit.coerceIn(
                1,
                100
            )

        val database =
            db.openHelper
                .readableDatabase

        return database.query(

            SimpleSQLiteQuery(
                "SELECT * FROM $tableName " +
                        "ORDER BY rowid DESC " +
                        "LIMIT $safeLimit"
            )

        ).use { cursor ->

            val columnNames =
                cursor.columnNames
                    .toList()

            buildList {

                while (
                    cursor.moveToNext()
                ) {

                    val values =
                        columnNames
                            .mapIndexed {
                                    index,
                                    columnName ->

                                columnName to
                                        cursor.valueAt(
                                            index
                                        )
                            }

                    add(
                        DbTableRow(
                            values
                        )
                    )
                }
            }
        }
    }
}

data class EcgViewerState(
    val available: Boolean = false,
    val currentIndex: Int = 0,
    val totalCount: Int = 0,

    val sampleId: String = "",
    val deviceId: String = "",
    val recordId: String = "",
    val beatIndex: Int = 0,
    val recordedAt: String = "",

    val label: Int = 0,
    val labelName: String = "",
    val sourceType: String = "",

    val signal: List<Float> = emptyList(),

    val errorMessage: String? = null
)

private const val DB_PAGE_SIZE =
    20

private const val DATABASE_NAME =
    "health_data.db"

private val DB_DEFAULT_TABLE_ORDER =
    listOf(
        "basic_treat_records",
        "prescribe_drug_records",
        "health_checkup_records",
        "health_checkup_detail_records",
        "height_records",
        "weight_records",
        "sleep_records",
        "hourly_steps",
        "step_records"
    )

data class DbBrowserState(

    val tables:
    List<DbTableSummary> =
        emptyList(),

    val selectedTable:
    String? =
        null,

    val selectedRows:
    List<DbTableRow> =
        emptyList(),

    val selectedTotalRows:
    Int =
        0,

    val pageIndex:
    Int =
        0,

    val pageSize:
    Int =
        DB_PAGE_SIZE,

    val databaseSizeBytes:
    Long =
        0,

    val errorMessage:
    String? =
        null
) {

    val pageStartRow:
            Int

        get() =
            if (
                selectedTotalRows == 0
            ) {

                0

            } else {

                pageIndex *
                        pageSize +
                        1
            }

    val pageEndRow:
            Int

        get() =
            minOf(
                selectedTotalRows,
                (pageIndex + 1) *
                        pageSize
            )

    val canGoPrevious:
            Boolean

        get() =
            pageIndex > 0

    val canGoNext:
            Boolean

        get() =
            pageEndRow <
                    selectedTotalRows

    val databaseSizeText:
            String

        get() =
            formatBytes(
                databaseSizeBytes
            )
}

private fun formatBytes(
    bytes: Long
): String {

    if (
        bytes < 1024
    ) {

        return "$bytes B"
    }

    val kib =
        bytes / 1024.0

    if (
        kib < 1024
    ) {

        return String.format(
            "%.1f KB",
            kib
        )
    }

    val mib =
        kib / 1024.0

    return String.format(
        "%.1f MB",
        mib
    )
}

data class DbTableSummary(

    val name:
    String,

    val rowCount:
    Int
)

data class DbTableRow(

    val values:
    List<Pair<String, String>>
)

data class PredictionInputState(

    val weight:
    PredictionModelInputState =
        defaultWeightPredictionModelInput(),

    val steps:
    PredictionModelInputState =
        defaultStepsPredictionModelInput(),

    val errorMessage:
    String? =
        null
)

data class PredictionModelInputState(

    val title:
    String,

    val purpose:
    String,

    val sourceTables:
    List<String>,

    val available:
    Boolean,

    val statusText:
    String,

    val fields:
    List<Pair<String, String>>,

    val detailSections:
    List<PredictionDetailSection>,

    val payloadJson:
    String
)

data class PredictionDetailSection(

    val tableName:
    String,

    val rows:
    List<DbTableRow>
)

private fun defaultWeightPredictionModelInput():
        PredictionModelInputState =

    PredictionModelInputState(

        title =
            "체중 예측 모델",

        purpose =
            "최근 체중 기록과 최신 키를 사용해 BMI 시계열을 만들고 체중 예측 입력으로 전달합니다.",

        sourceTables =
            listOf(
                "weight_records",
                "height_records"
            ),

        available =
            false,

        statusText =
            "대기 중",

        fields =
            emptyList(),

        detailSections =
            emptyList(),

        payloadJson =
            ""
    )

private fun defaultStepsPredictionModelInput():
        PredictionModelInputState =

    PredictionModelInputState(

        title =
            "걸음 수 예측 모델",

        purpose =
            "Health Connect에서 가져온 시간별 걸음 수를 고정 길이 윈도우로 맞춰 " +
                    "걸음 수 예측 입력으로 전달합니다.",

        sourceTables =
            listOf(
                "hourly_steps"
            ),

        available =
            false,

        statusText =
            "대기 중",

        fields =
            emptyList(),

        detailSections =
            emptyList(),

        payloadJson =
            ""
    )

private fun availabilityText(
    available: Boolean,
    count: Int,
    required: Int
): String =

    if (
        available
    ) {

        "사용 가능 (${required}개 중 ${count}개 준비됨)"

    } else {

        "사용 불가 (${required}개 중 ${count}개 준비됨)"
    }

private fun previewJsonArray(
    array: JSONArray?,
    suffix: String = ""
): String {

    if (
        array == null ||
        array.length() == 0
    ) {

        return "[] (0개)"
    }

    val values =
        (0 until array.length())
            .map { index ->

                val value =
                    array.optDouble(
                        index
                    )

                val formatted =
                    formatNumber(
                        value
                    )

                if (
                    suffix.isBlank()
                ) {

                    formatted

                } else {

                    "$formatted $suffix"
                }
            }

    val preview =
        if (
            values.size <= 14
        ) {

            values.joinToString(
                ", "
            )

        } else {

            values
                .take(8)
                .joinToString(", ") +
                    ", ..., " +
                    values
                        .takeLast(4)
                        .joinToString(", ")
        }

    return "[$preview] (${values.size}개)"
}

private fun previewEpochDayArray(
    array: JSONArray?
): String {

    if (
        array == null ||
        array.length() == 0
    ) {

        return "[] (0개)"
    }

    val values =
        (0 until array.length())
            .map { index ->

                LocalDate.ofEpochDay(
                    array
                        .optDouble(index)
                        .toLong()
                )
                    .toString()
            }

    return "[${values.joinToString(", ")}] (${values.size}개)"
}

private fun missingDataMessage(
    message: String
): String =

    when (
        message
    ) {

        "No height data" ->
            "키 데이터가 없습니다."

        "Not enough weight or height data" ->
            "최근 체중 5건 또는 키 데이터가 부족합니다."

        "No steps data" ->
            "시간별 걸음 수 데이터가 없습니다."

        "Invalid latest steps date" ->
            "최근 걸음 수 날짜를 읽을 수 없습니다."

        else ->
            message
    }

private fun buildWeightDetailRows(
    json: JSONObject
): List<DbTableRow> {

    val dates =
        json.optJSONArray("dates")
            ?: return emptyList()

    val weights =
        json.optJSONArray("weights")
            ?: return emptyList()

    val bmis =
        json.optJSONArray("bmis")
            ?: return emptyList()

    val count =
        minOf(
            dates.length(),
            weights.length(),
            bmis.length()
        )

    return (0 until count)
        .map { index ->

            DbTableRow(

                listOf(

                    "측정일" to
                            formatDate(
                                LocalDate.ofEpochDay(
                                    dates
                                        .optDouble(index)
                                        .toLong()
                                )
                            ),

                    "체중" to
                            "${formatNumber(weights.optDouble(index))} kg",

                    "BMI" to
                            formatNumber(
                                bmis.optDouble(
                                    index
                                )
                            )
                )
            )
        }
}

private fun buildStepsDetailRows(
    json: JSONObject
): List<DbTableRow> {

    val steps =
        json.optJSONArray(
            "stepsWindow"
        )
            ?: return emptyList()

    val start =
        parseDateTime(
            json.optString(
                "windowStart",
                ""
            )
        )
            ?: return emptyList()

    return (0 until steps.length())
        .map { index ->

            val at =
                start.plusHours(
                    index.toLong()
                )

            DbTableRow(

                listOf(

                    "시간" to
                            formatDateTime(
                                at
                            ),

                    "걸음 수" to
                            "${formatNumber(steps.optDouble(index))} 걸음"
                )
            )
        }
}

private fun formatDateTimeRange(
    startRaw: String,
    endRaw: String
): String {

    val start =
        parseDateTime(
            startRaw
        )

    val end =
        parseDateTime(
            endRaw
        )

    return if (
        start != null &&
        end != null
    ) {

        "${formatDateTime(start)} ~ ${formatDateTime(end)}"

    } else {

        "$startRaw ~ $endRaw"
    }
}

private fun parseDateTime(
    raw: String
): LocalDateTime? =

    runCatching {
        LocalDateTime.parse(
            raw
        )
    }
        .getOrNull()

private fun formatDate(
    date: LocalDate
): String =

    "${date.year}." +
            "${date.monthValue.toString().padStart(2, '0')}." +
            "${date.dayOfMonth.toString().padStart(2, '0')} " +
            "(${dayOfWeekText(date)})"

private fun formatDateTime(
    dateTime: LocalDateTime
): String =

    "${formatDate(dateTime.toLocalDate())} " +
            "${dateTime.hour.toString().padStart(2, '0')}시"

private fun dayOfWeekText(
    date: LocalDate
): String =

    when (
        date.dayOfWeek.value
    ) {

        1 -> "월"
        2 -> "화"
        3 -> "수"
        4 -> "목"
        5 -> "금"
        6 -> "토"
        else -> "일"
    }

private fun formatNumber(
    value: Double
): String =

    if (
        value % 1.0 == 0.0
    ) {

        value
            .toInt()
            .toString()

    } else {

        String.format(
            "%.1f",
            value
        )
    }