package com.example.healthcollector.database

import androidx.room.*
import kotlinx.coroutines.flow.Flow

/**
 * 湲곕낯吏꾨떒 DAO
 */
@Dao
interface BasicTreatDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(record: BasicTreatEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(records: List<BasicTreatEntity>)

    @Query("SELECT * FROM basic_treat_records WHERE recordedAt >= :startDate AND recordedAt <= :endDate ORDER BY recordedAt DESC")
    suspend fun getByDateRange(startDate: String, endDate: String): List<BasicTreatEntity>

    @Query("SELECT * FROM basic_treat_records ORDER BY recordedAt DESC LIMIT :limit OFFSET :offset")
    suspend fun getPaged(limit: Int, offset: Int): List<BasicTreatEntity>

    @Query("SELECT * FROM basic_treat_records WHERE hospitalName LIKE '%' || :hospitalName || '%' ORDER BY recordedAt DESC")
    suspend fun getByHospitalName(hospitalName: String): List<BasicTreatEntity>

    @Query("SELECT COUNT(*) FROM basic_treat_records")
    suspend fun getCount(): Int

    @Query("SELECT * FROM basic_treat_records ORDER BY recordedAt DESC LIMIT 1")
    suspend fun getLatest(): BasicTreatEntity?

    @Query("SELECT * FROM basic_treat_records WHERE id = :id")
    suspend fun getById(id: Int): BasicTreatEntity?

    @Query("DELETE FROM basic_treat_records")
    suspend fun deleteAll()

    @Query("SELECT * FROM basic_treat_records ORDER BY recordedAt DESC LIMIT :limit")
    fun observe(limit: Int): Flow<List<BasicTreatEntity>>

    @Query("SELECT department as name, COUNT(*) as count FROM basic_treat_records WHERE recordedAt >= :startDate AND recordedAt <= :endDate AND department IS NOT NULL AND department != '' GROUP BY department ORDER BY count DESC LIMIT :limit")
    suspend fun getTopDepartments(
        startDate: String,
        endDate: String,
        limit: Int
    ): List<NameCountResult>

    @Query("SELECT diseaseName as name, COUNT(*) as count FROM basic_treat_records WHERE recordedAt >= :startDate AND recordedAt <= :endDate AND diseaseName IS NOT NULL AND diseaseName != '' AND diseaseName != '?대떦?놁쓬' GROUP BY diseaseName ORDER BY count DESC LIMIT :limit")
    suspend fun getTopDiseaseNames(
        startDate: String,
        endDate: String,
        limit: Int
    ): List<NameCountResult>

    @Query("SELECT hospitalName as name, COUNT(*) as count FROM basic_treat_records WHERE recordedAt >= :startDate AND recordedAt <= :endDate AND hospitalName IS NOT NULL AND hospitalName != '' GROUP BY hospitalName ORDER BY count DESC LIMIT :limit")
    suspend fun getTopHospitalNames(
        startDate: String,
        endDate: String,
        limit: Int
    ): List<NameCountResult>
}

/**
 * 泥섎갑議곗젣 DAO
 */
@Dao
interface PrescribeDrugDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(record: PrescribeDrugEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(records: List<PrescribeDrugEntity>)

    @Query("SELECT * FROM prescribe_drug_records ORDER BY recordedAt DESC LIMIT :limit OFFSET :offset")
    suspend fun getPaged(limit: Int, offset: Int): List<PrescribeDrugEntity>

    @Query("SELECT * FROM prescribe_drug_records WHERE drugName LIKE '%' || :drugName || '%' ORDER BY recordedAt DESC")
    suspend fun getByDrugName(drugName: String): List<PrescribeDrugEntity>

    @Query("SELECT COUNT(*) FROM prescribe_drug_records")
    suspend fun getCount(): Int

    @Query("SELECT * FROM prescribe_drug_records ORDER BY recordedAt DESC LIMIT 1")
    suspend fun getLatest(): PrescribeDrugEntity?

    @Query("DELETE FROM prescribe_drug_records")
    suspend fun deleteAll()

    @Query("SELECT * FROM prescribe_drug_records ORDER BY recordedAt DESC LIMIT :limit")
    fun observe(limit: Int): Flow<List<PrescribeDrugEntity>>

    @Query("SELECT drugName as name, COUNT(*) as count FROM prescribe_drug_records WHERE recordedAt >= :startDate AND recordedAt <= :endDate AND drugName IS NOT NULL AND drugName != '' GROUP BY drugName ORDER BY count DESC LIMIT :limit")
    suspend fun getTopDrugNames(
        startDate: String,
        endDate: String,
        limit: Int
    ): List<NameCountResult>
}

/**
 * 嫄닿컯寃吏?DAO
 */
@Dao
interface HealthCheckupDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(record: HealthCheckupEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(records: List<HealthCheckupEntity>)

    @Query("SELECT * FROM health_checkup_records WHERE recordedAt >= :startDate AND recordedAt <= :endDate ORDER BY recordedAt DESC")
    suspend fun getByDateRange(startDate: String, endDate: String): List<HealthCheckupEntity>

    @Query("SELECT * FROM health_checkup_records ORDER BY recordedAt DESC LIMIT :limit OFFSET :offset")
    suspend fun getPaged(limit: Int, offset: Int): List<HealthCheckupEntity>

    @Query("SELECT COUNT(*) FROM health_checkup_records")
    suspend fun getCount(): Int

    @Query("SELECT * FROM health_checkup_records ORDER BY recordedAt DESC LIMIT 1")
    suspend fun getLatest(): HealthCheckupEntity?

    @Query("SELECT * FROM health_checkup_records WHERE id = :id")
    suspend fun getById(id: Long): HealthCheckupEntity?

    @Query("DELETE FROM health_checkup_records")
    suspend fun deleteAll()

    @Query("SELECT * FROM health_checkup_records ORDER BY recordedAt DESC LIMIT :limit")
    fun observe(limit: Int): Flow<List<HealthCheckupEntity>>
}

/**
 * 嫄닿컯寃吏??곸꽭 DAO
 */
@Dao
interface HealthCheckupDetailDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(record: HealthCheckupDetailEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(records: List<HealthCheckupDetailEntity>)

    @Query("SELECT * FROM health_checkup_detail_records ORDER BY recordedAt DESC LIMIT :limit OFFSET :offset")
    suspend fun getPaged(limit: Int, offset: Int): List<HealthCheckupDetailEntity>

    @Query("SELECT COUNT(*) FROM health_checkup_detail_records")
    suspend fun getCount(): Int

    @Query("SELECT * FROM health_checkup_detail_records ORDER BY recordedAt DESC LIMIT 1")
    suspend fun getLatest(): HealthCheckupDetailEntity?

    @Query("SELECT * FROM health_checkup_detail_records WHERE id = :id")
    suspend fun getById(id: Long): HealthCheckupDetailEntity?

    @Query("DELETE FROM health_checkup_detail_records")
    suspend fun deleteAll()

    @Query("SELECT * FROM health_checkup_detail_records ORDER BY recordedAt DESC LIMIT :limit")
    fun observe(limit: Int): Flow<List<HealthCheckupDetailEntity>>
}

/**
 * 嫄몄쓬??DAO
 */
@Dao
interface StepCountDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHourlyStep(step: HourlyStepEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHourlySteps(steps: List<HourlyStepEntity>)

    @Query("SELECT hour, SUM(steps) as steps FROM hourly_steps WHERE recordedAt = :date AND source = :source GROUP BY hour ORDER BY hour")
    suspend fun getHourlyStepsForDate(
        date: String,
        source: String
    ): List<HourlyData>

    @Query("SELECT COALESCE(SUM(steps), 0) FROM hourly_steps WHERE recordedAt = :date AND source = :source")
    suspend fun getTotalStepsForDate(
        date: String,
        source: String
    ): Int

    @Query("DELETE FROM hourly_steps WHERE recordedAt = :date AND source = :source")
    suspend fun deleteHourlyStepsForDateAndSource(
        date: String,
        source: String
    )

    @Query("SELECT COALESCE(SUM(steps), 0) FROM hourly_steps WHERE recordedAt = :date AND source = :source")
    fun observeTotalStepsForDate(
        date: String,
        source: String
    ): Flow<Int>

    @Query("SELECT hour, SUM(steps) as steps FROM hourly_steps WHERE recordedAt = :date AND source = :source GROUP BY hour ORDER BY hour")
    fun observeHourlyStepsForDate(
        date: String,
        source: String
    ): Flow<List<HourlyData>>

    @Query("SELECT * FROM hourly_steps WHERE recordedAt BETWEEN :startDate AND :endDate AND source IN (:sources) ORDER BY recordedAt, hour")
    suspend fun getStepsForSync(
        startDate: String,
        endDate: String,
        sources: List<String>
    ): List<HourlyStepEntity>

    @Query("SELECT DISTINCT recordedAt FROM hourly_steps WHERE source = :source ORDER BY recordedAt DESC LIMIT :limit")
    suspend fun getRecentDates(
        source: String,
        limit: Int
    ): List<String>

    @Query("SELECT * FROM hourly_steps WHERE source = :source ORDER BY recordedAt DESC, hour DESC LIMIT 1")
    suspend fun getLatestHourlyStep(
        source: String
    ): HourlyStepEntity?

    @Query("DELETE FROM hourly_steps WHERE recordedAt < :beforeDate")
    suspend fun deleteOldSteps(
        beforeDate: String
    )

    @Query("DELETE FROM hourly_steps")
    suspend fun clearHourlySteps()
}

/**
 * 泥댁쨷 DAO
 */
@Dao
interface WeightDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWeight(entity: WeightEntity): Long

    @Query("SELECT * FROM weight_records WHERE recordedAt >= :startTime AND recordedAt <= :endTime ORDER BY recordedAt DESC")
    suspend fun getWeightsByDateRange(
        startTime: String,
        endTime: String
    ): List<WeightEntity>

    @Query("SELECT * FROM weight_records ORDER BY recordedAt DESC LIMIT :limit OFFSET :offset")
    suspend fun getWeightsPaged(
        limit: Int,
        offset: Int
    ): List<WeightEntity>

    @Query("SELECT COUNT(*) FROM weight_records")
    suspend fun getWeightCount(): Int

    @Query("SELECT * FROM weight_records ORDER BY recordedAt DESC LIMIT 1")
    suspend fun getLatestWeight(): WeightEntity?

    @Query("SELECT * FROM weight_records ORDER BY recordedAt DESC LIMIT :limit")
    suspend fun getLatestWeights(
        limit: Int
    ): List<WeightEntity>

    @Query("DELETE FROM weight_records WHERE id = :id")
    suspend fun deleteWeightById(
        id: Long
    )

    @Query("SELECT * FROM weight_records ORDER BY recordedAt DESC LIMIT :limit")
    fun observeWeights(
        limit: Int
    ): Flow<List<WeightEntity>>

    @Query("DELETE FROM weight_records")
    suspend fun deleteAll()
}

/**
 * ??DAO
 */
@Dao
interface HeightDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHeight(entity: HeightEntity): Long

    @Query("SELECT * FROM height_records WHERE recordedAt >= :startTime AND recordedAt <= :endTime ORDER BY recordedAt DESC")
    suspend fun getHeightsByDateRange(
        startTime: String,
        endTime: String
    ): List<HeightEntity>

    @Query("SELECT * FROM height_records ORDER BY recordedAt DESC LIMIT :limit OFFSET :offset")
    suspend fun getHeightsPaged(
        limit: Int,
        offset: Int
    ): List<HeightEntity>

    @Query("SELECT COUNT(*) FROM height_records")
    suspend fun getHeightCount(): Int

    @Query("SELECT * FROM height_records ORDER BY recordedAt DESC LIMIT 1")
    suspend fun getLatestHeight(): HeightEntity?

    @Query("DELETE FROM height_records WHERE id = :id")
    suspend fun deleteHeightById(
        id: Long
    )

    @Query("SELECT * FROM height_records ORDER BY recordedAt DESC LIMIT :limit")
    fun observeHeights(
        limit: Int
    ): Flow<List<HeightEntity>>

    @Query("DELETE FROM height_records")
    suspend fun deleteAll()
}

/**
 * ?섎㈃ DAO
 */
@Dao
interface SleepDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSleep(entity: SleepEntity): Long

    @Query("SELECT * FROM sleep_records WHERE endAt >= :startTime AND endAt <= :endTime ORDER BY endAt DESC")
    suspend fun getSleepsByDateRange(
        startTime: String,
        endTime: String
    ): List<SleepEntity>

    @Query("SELECT * FROM sleep_records ORDER BY endAt DESC LIMIT :limit OFFSET :offset")
    suspend fun getSleepsPaged(
        limit: Int,
        offset: Int
    ): List<SleepEntity>

    @Query("SELECT COUNT(*) FROM sleep_records")
    suspend fun getSleepCount(): Int

    @Query("SELECT * FROM sleep_records ORDER BY endAt DESC LIMIT 1")
    suspend fun getLatestSleep(): SleepEntity?

    @Query("DELETE FROM sleep_records WHERE id = :id")
    suspend fun deleteSleepById(
        id: Long
    )

    @Query("SELECT * FROM sleep_records ORDER BY endAt DESC LIMIT :limit")
    fun observeSleeps(
        limit: Int
    ): Flow<List<SleepEntity>>

    @Query("DELETE FROM sleep_records")
    suspend fun deleteAll()
}

/**
 * ?섍꼍?뺣낫 DAO
 */
@Dao
interface EnvironmentDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: EnvironmentEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entities: List<EnvironmentEntity>)

    @Query("SELECT * FROM environment_records WHERE recordedAt >= :startDate AND recordedAt <= :endDate ORDER BY recordedAt DESC")
    suspend fun getByDateRange(
        startDate: String,
        endDate: String
    ): List<EnvironmentEntity>

    @Query("SELECT * FROM environment_records ORDER BY recordedAt DESC LIMIT :limit OFFSET :offset")
    suspend fun getPaged(
        limit: Int,
        offset: Int
    ): List<EnvironmentEntity>

    @Query("SELECT COUNT(*) FROM environment_records")
    suspend fun getCount(): Int

    @Query("SELECT * FROM environment_records ORDER BY recordedAt DESC LIMIT 1")
    suspend fun getLatest(): EnvironmentEntity?

    @Query("DELETE FROM environment_records")
    suspend fun deleteAll()

    @Query("SELECT * FROM environment_records ORDER BY recordedAt DESC LIMIT :limit")
    fun observe(
        limit: Int
    ): Flow<List<EnvironmentEntity>>
}

@Dao
interface AdditionalHealthDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBasalMetabolicRates(records: List<BasalMetabolicRateEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBloodGlucose(records: List<BloodGlucoseEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBloodPressure(records: List<BloodPressureEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBodyFat(records: List<BodyFatEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDistances(records: List<DistanceEntity>)

    @Query("DELETE FROM daily_distance_summary WHERE date >= :startDate AND date <= :endDate")
    suspend fun deleteDailyDistanceSummaries(
        startDate: String,
        endDate: String
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDailyDistanceSummaries(
        records: List<DailyDistanceSummaryEntity>
    )

    @Query("SELECT * FROM distance_records WHERE startAt >= :startAt AND startAt <= :endAt ORDER BY startAt")
    suspend fun getDistancesForSummary(
        startAt: String,
        endAt: String
    ): List<DistanceEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertExerciseSessions(
        records: List<ExerciseSessionEntity>
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHeartRates(
        records: List<HeartRateEntity>
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertNutrition(
        records: List<NutritionEntity>
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOxygenSaturations(
        records: List<OxygenSaturationEntity>
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertActiveCalories(
        records: List<ActiveCaloriesBurnedEntity>
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPowers(
        records: List<PowerEntity>
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSpeeds(
        records: List<SpeedEntity>
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTotalCalories(
        records: List<TotalCaloriesBurnedEntity>
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertVo2Max(
        records: List<Vo2MaxEntity>
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSteps(
        records: List<StepEntity>
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBodyTemperatures(
        records: List<BodyTemperatureEntity>
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertElevationGained(
        records: List<ElevationGainedEntity>
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFloorsClimbed(
        records: List<FloorsClimbedEntity>
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHeartRateVariability(
        records: List<HeartRateVariabilityEntity>
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHydration(
        records: List<HydrationEntity>
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertIntermenstrualBleeding(
        records: List<IntermenstrualBleedingEntity>
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMenstruationPeriods(
        records: List<MenstruationPeriodEntity>
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMenstruationFlows(
        records: List<MenstruationFlowEntity>
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRespiratoryRates(
        records: List<RespiratoryRateEntity>
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRestingHeartRates(
        records: List<RestingHeartRateEntity>
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSkinTemperatures(
        records: List<SkinTemperatureEntity>
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSkinTemperatureDeltas(
        records: List<SkinTemperatureDeltaEntity>
    )
}

@Dao
interface EcgBeatDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(record: EcgBeatEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(records: List<EcgBeatEntity>)

    @Query(
        """
        SELECT *
        FROM ecg_beat_records
        ORDER BY recordedAt DESC, beatIndex DESC
        """
    )
    suspend fun getAll(): List<EcgBeatEntity>

    @Query(
        """
        SELECT *
        FROM ecg_beat_records
        ORDER BY recordedAt DESC, beatIndex DESC
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun getPaged(
        limit: Int,
        offset: Int
    ): List<EcgBeatEntity>

    /*
     * ECG waveform viewer:
     * return one beat according to its UI position.
     *
     * recordId + beatIndex gives a stable MIT-BIH playback order.
     */
    @Query(
        """
        SELECT *
        FROM ecg_beat_records
        ORDER BY recordId ASC, beatIndex ASC
        LIMIT 1 OFFSET :offset
        """
    )
    suspend fun getBeatAt(
        offset: Int
    ): EcgBeatEntity?

    @Query(
        """
        SELECT *
        FROM ecg_beat_records
        WHERE sampleId = :sampleId
        LIMIT 1
        """
    )
    suspend fun getBySampleId(
        sampleId: String
    ): EcgBeatEntity?

    @Query(
        """
        SELECT *
        FROM ecg_beat_records
        WHERE recordId = :recordId
        ORDER BY beatIndex
        """
    )
    suspend fun getByRecordId(
        recordId: String
    ): List<EcgBeatEntity>

    @Query(
        "SELECT COUNT(*) FROM ecg_beat_records"
    )
    suspend fun getCount(): Int

    @Query(
        """
        SELECT *
        FROM ecg_beat_records
        ORDER BY recordedAt DESC, beatIndex DESC
        LIMIT 1
        """
    )
    suspend fun getLatest(): EcgBeatEntity?

    @Query(
        """
        SELECT *
        FROM ecg_beat_records
        ORDER BY recordedAt DESC, beatIndex DESC
        LIMIT :limit
        """
    )
    fun observe(
        limit: Int
    ): Flow<List<EcgBeatEntity>>

    @Query(
        "DELETE FROM ecg_beat_records"
    )
    suspend fun deleteAll()
}