package com.example.healthcollector.health

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.BasalMetabolicRateRecord
import androidx.health.connect.client.records.BloodGlucoseRecord
import androidx.health.connect.client.records.BloodPressureRecord
import androidx.health.connect.client.records.BodyFatRecord
import androidx.health.connect.client.records.BodyTemperatureRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ElevationGainedRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.FloorsClimbedRecord
import androidx.health.connect.client.records.HeightRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HydrationRecord
import androidx.health.connect.client.records.IntermenstrualBleedingRecord
import androidx.health.connect.client.records.MenstruationFlowRecord
import androidx.health.connect.client.records.MenstruationPeriodRecord
import androidx.health.connect.client.records.NutritionRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.PowerRecord
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SkinTemperatureRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.SpeedRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.Vo2MaxRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import com.example.healthcollector.database.ActiveCaloriesBurnedEntity
import com.example.healthcollector.database.AppDatabase
import com.example.healthcollector.database.BasalMetabolicRateEntity
import com.example.healthcollector.database.BloodGlucoseEntity
import com.example.healthcollector.database.BloodPressureEntity
import com.example.healthcollector.database.BodyFatEntity
import com.example.healthcollector.database.BodyTemperatureEntity
import com.example.healthcollector.database.DailyDistanceSummaryEntity
import com.example.healthcollector.database.DistanceEntity
import com.example.healthcollector.database.ElevationGainedEntity
import com.example.healthcollector.database.ExerciseSessionEntity
import com.example.healthcollector.database.FloorsClimbedEntity
import com.example.healthcollector.database.HeightEntity
import com.example.healthcollector.database.HeartRateVariabilityEntity
import com.example.healthcollector.database.HeartRateEntity
import com.example.healthcollector.database.HydrationEntity
import com.example.healthcollector.database.IntermenstrualBleedingEntity
import com.example.healthcollector.database.MenstruationFlowEntity
import com.example.healthcollector.database.MenstruationPeriodEntity
import com.example.healthcollector.database.HourlyStepEntity
import com.example.healthcollector.database.NutritionEntity
import com.example.healthcollector.database.OxygenSaturationEntity
import com.example.healthcollector.database.PowerEntity
import com.example.healthcollector.database.RespiratoryRateEntity
import com.example.healthcollector.database.RestingHeartRateEntity
import com.example.healthcollector.database.SkinTemperatureDeltaEntity
import com.example.healthcollector.database.SkinTemperatureEntity
import com.example.healthcollector.database.SleepEntity
import com.example.healthcollector.database.SpeedEntity
import com.example.healthcollector.database.StepEntity
import com.example.healthcollector.database.TotalCaloriesBurnedEntity
import com.example.healthcollector.database.Vo2MaxEntity
import com.example.healthcollector.database.WeightEntity
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.reflect.KClass

class HealthConnectSyncService(
    private val context: Context,
    private val db: AppDatabase
) {
    private val basePermissions: Set<String> = setOf(
        HealthPermission.getReadPermission(HeightRecord::class),
        HealthPermission.getReadPermission(WeightRecord::class),
        HealthPermission.getReadPermission(StepsRecord::class),
        HealthPermission.getReadPermission(SleepSessionRecord::class),
        HealthPermission.getReadPermission(BasalMetabolicRateRecord::class),
        HealthPermission.getReadPermission(BloodGlucoseRecord::class),
        HealthPermission.getReadPermission(BloodPressureRecord::class),
        HealthPermission.getReadPermission(BodyFatRecord::class),
        HealthPermission.getReadPermission(DistanceRecord::class),
        HealthPermission.getReadPermission(ExerciseSessionRecord::class),
        HealthPermission.getReadPermission(HeartRateRecord::class),
        HealthPermission.getReadPermission(NutritionRecord::class),
        HealthPermission.getReadPermission(OxygenSaturationRecord::class),
        HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class),
        HealthPermission.getReadPermission(PowerRecord::class),
        HealthPermission.getReadPermission(SpeedRecord::class),
        HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class),
        HealthPermission.getReadPermission(Vo2MaxRecord::class),
        HealthPermission.getReadPermission(BodyTemperatureRecord::class),
        HealthPermission.getReadPermission(ElevationGainedRecord::class),
        HealthPermission.getReadPermission(FloorsClimbedRecord::class),
        HealthPermission.getReadPermission(HeartRateVariabilityRmssdRecord::class),
        HealthPermission.getReadPermission(HydrationRecord::class),
        HealthPermission.getReadPermission(IntermenstrualBleedingRecord::class),
        HealthPermission.getReadPermission(MenstruationPeriodRecord::class),
        HealthPermission.getReadPermission(MenstruationFlowRecord::class),
        HealthPermission.getReadPermission(RespiratoryRateRecord::class),
        HealthPermission.getReadPermission(RestingHeartRateRecord::class),
        HealthPermission.getReadPermission(SkinTemperatureRecord::class)
    )

    val permissions: Set<String>
        get() = permissionsFor(HealthSyncRange.RECENT_30_DAYS)

    fun permissionsFor(range: HealthSyncRange): Set<String> =
        basePermissions + historyPermissionFor(range)

    fun availabilityStatus(): Int = HealthConnectClient.getSdkStatus(context)

    fun isAvailable(): Boolean = availabilityStatus() == HealthConnectClient.SDK_AVAILABLE

    fun permissionRequestContract() = androidx.health.connect.client.PermissionController.createRequestPermissionResultContract()

    suspend fun missingPermissions(range: HealthSyncRange = HealthSyncRange.RECENT_30_DAYS): Set<String> {
        val requestedPermissions = permissionsFor(range)
        if (availabilityStatus() != HealthConnectClient.SDK_AVAILABLE) return requestedPermissions
        val granted = HealthConnectClient.getOrCreate(context).permissionController.getGrantedPermissions()
        return requestedPermissions - granted
    }

    suspend fun syncRecent(range: HealthSyncRange = HealthSyncRange.RECENT_30_DAYS): Result<HealthSyncSummary> = runCatching {
        require(availabilityStatus() == HealthConnectClient.SDK_AVAILABLE) { "Health Connect is unavailable" }
        val missing = missingPermissions(range)
        require(missing.isEmpty()) { "Health Connect permissions are missing" }

        val client = HealthConnectClient.getOrCreate(context)
        val now = Instant.now()
        val start = now.minusSeconds(range.days * 24L * 60L * 60L)
        val timeRange = TimeRangeFilter.between(start, now)
        val zone = ZoneId.systemDefault()
        val additionalDao = db.additionalHealthDao()

        val heights = client.readAllRecords(HeightRecord::class, timeRange)
        heights.sortedByDescending { it.time }.forEach { record ->
            db.heightDao().insertHeight(
                HeightEntity(
                    sourceRecordId = record.metadata.recordId("height", record.time.toString()),
                    sourcePackageName = record.metadata.sourcePackageName(),
                    value = String.format("%.1f", record.height.inMeters * 100.0),
                    recordedAt = record.time.iso(zone)
                )
            )
        }

        val weights = client.readAllRecords(WeightRecord::class, timeRange)
        weights.sortedByDescending { it.time }.forEach { record ->
            db.weightDao().insertWeight(
                WeightEntity(
                    sourceRecordId = record.metadata.recordId("weight", record.time.toString()),
                    sourcePackageName = record.metadata.sourcePackageName(),
                    value = String.format("%.1f", record.weight.inKilograms),
                    recordedAt = record.time.iso(zone)
                )
            )
        }

        val steps = client.readAllRecords(StepsRecord::class, timeRange)
        val rawSteps = steps.map { record ->
            StepEntity(
                sourceRecordId = record.metadata.recordId("steps", "${record.startTime}-${record.endTime}"),
                sourcePackageName = record.metadata.sourcePackageName(),
                count = record.count,
                startAt = record.startTime.iso(zone),
                endAt = record.endTime.iso(zone)
            )
        }
        additionalDao.insertSteps(rawSteps)
        var stepHours = 0
        steps.forEach { record ->
            val zonedStart = record.startTime.atZone(zone)
            db.stepCountDao().insertHourlyStep(
                HourlyStepEntity(
                    recordedAt = zonedStart.toLocalDate().toString(),
                    hour = zonedStart.hour,
                    steps = record.count.toInt(),
                    source = "HEALTH_CONNECT"
                )
            )
            stepHours += 1
        }

        val sleeps = client.readAllRecords(SleepSessionRecord::class, timeRange)
        sleeps.forEach { record ->
            db.sleepDao().insertSleep(
                SleepEntity(
                    sourceRecordId = record.metadata.recordId("sleep", "${record.startTime}-${record.endTime}"),
                    sourcePackageName = record.metadata.sourcePackageName(),
                    startAt = record.startTime.iso(zone),
                    endAt = record.endTime.iso(zone)
                )
            )
        }

        val basalMetabolicRates = client.readAllRecords(BasalMetabolicRateRecord::class, timeRange)
            .map { record ->
                BasalMetabolicRateEntity(
                    sourceRecordId = record.metadata.recordId("bmr", record.time.toString()),
                    sourcePackageName = record.metadata.sourcePackageName(),
                    kcalPerDay = record.basalMetabolicRate.inKilocaloriesPerDay,
                    recordedAt = record.time.iso(zone)
                )
            }
        additionalDao.insertBasalMetabolicRates(basalMetabolicRates)

        val bloodGlucose = client.readAllRecords(BloodGlucoseRecord::class, timeRange)
            .map { record ->
                BloodGlucoseEntity(
                    sourceRecordId = record.metadata.recordId("blood_glucose", record.time.toString()),
                    sourcePackageName = record.metadata.sourcePackageName(),
                    milligramsPerDeciliter = record.level.inMilligramsPerDeciliter,
                    millimolesPerLiter = record.level.inMillimolesPerLiter,
                    specimenSource = record.specimenSource,
                    mealType = record.mealType,
                    relationToMeal = record.relationToMeal,
                    recordedAt = record.time.iso(zone)
                )
            }
        additionalDao.insertBloodGlucose(bloodGlucose)

        val bloodPressure = client.readAllRecords(BloodPressureRecord::class, timeRange)
            .map { record ->
                BloodPressureEntity(
                    sourceRecordId = record.metadata.recordId("blood_pressure", record.time.toString()),
                    sourcePackageName = record.metadata.sourcePackageName(),
                    systolicMmHg = record.systolic.inMillimetersOfMercury,
                    diastolicMmHg = record.diastolic.inMillimetersOfMercury,
                    bodyPosition = record.bodyPosition,
                    measurementLocation = record.measurementLocation,
                    recordedAt = record.time.iso(zone)
                )
            }
        additionalDao.insertBloodPressure(bloodPressure)

        val bodyFat = client.readAllRecords(BodyFatRecord::class, timeRange)
            .map { record ->
                BodyFatEntity(
                    sourceRecordId = record.metadata.recordId("body_fat", record.time.toString()),
                    sourcePackageName = record.metadata.sourcePackageName(),
                    percentage = record.percentage.value,
                    recordedAt = record.time.iso(zone)
                )
            }
        additionalDao.insertBodyFat(bodyFat)

        val distances = client.readAllRecords(DistanceRecord::class, timeRange)
            .map { record ->
                DistanceEntity(
                    sourceRecordId = record.metadata.recordId("distance", "${record.startTime}-${record.endTime}"),
                    sourcePackageName = record.metadata.sourcePackageName(),
                    meters = record.distance.inMeters,
                    startAt = record.startTime.iso(zone),
                    endAt = record.endTime.iso(zone)
                )
            }
        additionalDao.insertDistances(distances)
        recalculateDailyDistanceSummary(
            distances = additionalDao.getDistancesForSummary(start.iso(zone), now.iso(zone)),
            startDate = start.atZone(zone).toLocalDate().toString(),
            endDate = now.atZone(zone).toLocalDate().toString()
        )

        val exerciseSessions = client.readAllRecords(ExerciseSessionRecord::class, timeRange)
            .map { record ->
                ExerciseSessionEntity(
                    sourceRecordId = record.metadata.recordId("exercise", "${record.startTime}-${record.endTime}"),
                    sourcePackageName = record.metadata.sourcePackageName(),
                    exerciseType = record.exerciseType,
                    title = record.title,
                    notes = record.notes,
                    routeJson = record.exerciseRouteResult.toString(),
                    startAt = record.startTime.iso(zone),
                    endAt = record.endTime.iso(zone)
                )
            }
        additionalDao.insertExerciseSessions(exerciseSessions)

        val heartRates = client.readAllRecords(HeartRateRecord::class, timeRange)
            .flatMap { record ->
                record.samples.mapIndexed { index, sample ->
                    HeartRateEntity(
                        sourceRecordId = record.metadata.recordId("heart_rate", "${sample.time}-$index"),
                        sourcePackageName = record.metadata.sourcePackageName(),
                        beatsPerMinute = sample.beatsPerMinute,
                        recordedAt = sample.time.iso(zone)
                    )
                }
            }
        additionalDao.insertHeartRates(heartRates)

        val nutrition = client.readAllRecords(NutritionRecord::class, timeRange)
            .map { record ->
                NutritionEntity(
                    sourceRecordId = record.metadata.recordId("nutrition", "${record.startTime}-${record.endTime}-${record.name.orEmpty()}"),
                    sourcePackageName = record.metadata.sourcePackageName(),
                    name = record.name,
                    mealType = record.mealType,
                    energyKcal = record.energy?.inKilocalories,
                    proteinGrams = record.protein?.inGrams,
                    totalCarbohydrateGrams = record.totalCarbohydrate?.inGrams,
                    totalFatGrams = record.totalFat?.inGrams,
                    sugarGrams = record.sugar?.inGrams,
                    sodiumMilligrams = record.sodium?.inMilligrams,
                    dietaryFiberGrams = record.dietaryFiber?.inGrams,
                    startAt = record.startTime.iso(zone),
                    endAt = record.endTime.iso(zone)
                )
            }
        additionalDao.insertNutrition(nutrition)

        val oxygenSaturations = client.readAllRecords(OxygenSaturationRecord::class, timeRange)
            .map { record ->
                OxygenSaturationEntity(
                    sourceRecordId = record.metadata.recordId("oxygen_saturation", record.time.toString()),
                    sourcePackageName = record.metadata.sourcePackageName(),
                    percentage = record.percentage.value,
                    recordedAt = record.time.iso(zone)
                )
            }
        additionalDao.insertOxygenSaturations(oxygenSaturations)

        val activeCalories = client.readAllRecords(ActiveCaloriesBurnedRecord::class, timeRange)
            .map { record ->
                ActiveCaloriesBurnedEntity(
                    sourceRecordId = record.metadata.recordId("active_calories", "${record.startTime}-${record.endTime}"),
                    sourcePackageName = record.metadata.sourcePackageName(),
                    kilocalories = record.energy.inKilocalories,
                    startAt = record.startTime.iso(zone),
                    endAt = record.endTime.iso(zone)
                )
            }
        additionalDao.insertActiveCalories(activeCalories)

        val powers = client.readAllRecords(PowerRecord::class, timeRange)
            .flatMap { record ->
                record.samples.mapIndexed { index, sample ->
                    PowerEntity(
                        sourceRecordId = record.metadata.recordId("power", "${sample.time}-$index"),
                        sourcePackageName = record.metadata.sourcePackageName(),
                        watts = sample.power.inWatts,
                        recordedAt = sample.time.iso(zone)
                    )
                }
            }
        additionalDao.insertPowers(powers)

        val speeds = client.readAllRecords(SpeedRecord::class, timeRange)
            .flatMap { record ->
                record.samples.mapIndexed { index, sample ->
                    SpeedEntity(
                        sourceRecordId = record.metadata.recordId("speed", "${sample.time}-$index"),
                        sourcePackageName = record.metadata.sourcePackageName(),
                        metersPerSecond = sample.speed.inMetersPerSecond,
                        recordedAt = sample.time.iso(zone)
                    )
                }
            }
        additionalDao.insertSpeeds(speeds)

        val totalCalories = client.readAllRecords(TotalCaloriesBurnedRecord::class, timeRange)
            .map { record ->
                TotalCaloriesBurnedEntity(
                    sourceRecordId = record.metadata.recordId("total_calories", "${record.startTime}-${record.endTime}"),
                    sourcePackageName = record.metadata.sourcePackageName(),
                    kilocalories = record.energy.inKilocalories,
                    startAt = record.startTime.iso(zone),
                    endAt = record.endTime.iso(zone)
                )
            }
        additionalDao.insertTotalCalories(totalCalories)

        val vo2Max = client.readAllRecords(Vo2MaxRecord::class, timeRange)
            .map { record ->
                Vo2MaxEntity(
                    sourceRecordId = record.metadata.recordId("vo2_max", record.time.toString()),
                    sourcePackageName = record.metadata.sourcePackageName(),
                    vo2MillilitersPerMinuteKilogram = record.vo2MillilitersPerMinuteKilogram,
                    measurementMethod = record.measurementMethod,
                    recordedAt = record.time.iso(zone)
                )
            }
        additionalDao.insertVo2Max(vo2Max)

        val bodyTemperatures = client.readAllRecords(BodyTemperatureRecord::class, timeRange)
            .map { record ->
                BodyTemperatureEntity(
                    sourceRecordId = record.metadata.recordId("body_temperature", record.time.toString()),
                    sourcePackageName = record.metadata.sourcePackageName(),
                    celsius = record.temperature.inCelsius,
                    measurementLocation = record.measurementLocation,
                    recordedAt = record.time.iso(zone)
                )
            }
        additionalDao.insertBodyTemperatures(bodyTemperatures)

        val elevationGained = client.readAllRecords(ElevationGainedRecord::class, timeRange)
            .map { record ->
                ElevationGainedEntity(
                    sourceRecordId = record.metadata.recordId("elevation", "${record.startTime}-${record.endTime}"),
                    sourcePackageName = record.metadata.sourcePackageName(),
                    meters = record.elevation.inMeters,
                    startAt = record.startTime.iso(zone),
                    endAt = record.endTime.iso(zone)
                )
            }
        additionalDao.insertElevationGained(elevationGained)

        val floorsClimbed = client.readAllRecords(FloorsClimbedRecord::class, timeRange)
            .map { record ->
                FloorsClimbedEntity(
                    sourceRecordId = record.metadata.recordId("floors", "${record.startTime}-${record.endTime}"),
                    sourcePackageName = record.metadata.sourcePackageName(),
                    floors = record.floors,
                    startAt = record.startTime.iso(zone),
                    endAt = record.endTime.iso(zone)
                )
            }
        additionalDao.insertFloorsClimbed(floorsClimbed)

        val heartRateVariability = client.readAllRecords(HeartRateVariabilityRmssdRecord::class, timeRange)
            .map { record ->
                HeartRateVariabilityEntity(
                    sourceRecordId = record.metadata.recordId("hrv", record.time.toString()),
                    sourcePackageName = record.metadata.sourcePackageName(),
                    rmssdMillis = record.heartRateVariabilityMillis,
                    recordedAt = record.time.iso(zone)
                )
            }
        additionalDao.insertHeartRateVariability(heartRateVariability)

        val hydration = client.readAllRecords(HydrationRecord::class, timeRange)
            .map { record ->
                HydrationEntity(
                    sourceRecordId = record.metadata.recordId("hydration", "${record.startTime}-${record.endTime}"),
                    sourcePackageName = record.metadata.sourcePackageName(),
                    liters = record.volume.inLiters,
                    startAt = record.startTime.iso(zone),
                    endAt = record.endTime.iso(zone)
                )
            }
        additionalDao.insertHydration(hydration)

        val intermenstrualBleeding = client.readAllRecords(IntermenstrualBleedingRecord::class, timeRange)
            .map { record ->
                IntermenstrualBleedingEntity(
                    sourceRecordId = record.metadata.recordId("intermenstrual_bleeding", record.time.toString()),
                    sourcePackageName = record.metadata.sourcePackageName(),
                    recordedAt = record.time.iso(zone)
                )
            }
        additionalDao.insertIntermenstrualBleeding(intermenstrualBleeding)

        val menstruationPeriods = client.readAllRecords(MenstruationPeriodRecord::class, timeRange)
            .map { record ->
                MenstruationPeriodEntity(
                    sourceRecordId = record.metadata.recordId("menstruation_period", "${record.startTime}-${record.endTime}"),
                    sourcePackageName = record.metadata.sourcePackageName(),
                    startAt = record.startTime.iso(zone),
                    endAt = record.endTime.iso(zone)
                )
            }
        additionalDao.insertMenstruationPeriods(menstruationPeriods)

        val menstruationFlows = client.readAllRecords(MenstruationFlowRecord::class, timeRange)
            .map { record ->
                MenstruationFlowEntity(
                    sourceRecordId = record.metadata.recordId("menstruation_flow", record.time.toString()),
                    sourcePackageName = record.metadata.sourcePackageName(),
                    flow = record.flow,
                    recordedAt = record.time.iso(zone)
                )
            }
        additionalDao.insertMenstruationFlows(menstruationFlows)

        val respiratoryRates = client.readAllRecords(RespiratoryRateRecord::class, timeRange)
            .map { record ->
                RespiratoryRateEntity(
                    sourceRecordId = record.metadata.recordId("respiratory_rate", record.time.toString()),
                    sourcePackageName = record.metadata.sourcePackageName(),
                    rate = record.rate,
                    recordedAt = record.time.iso(zone)
                )
            }
        additionalDao.insertRespiratoryRates(respiratoryRates)

        val restingHeartRates = client.readAllRecords(RestingHeartRateRecord::class, timeRange)
            .map { record ->
                RestingHeartRateEntity(
                    sourceRecordId = record.metadata.recordId("resting_heart_rate", record.time.toString()),
                    sourcePackageName = record.metadata.sourcePackageName(),
                    beatsPerMinute = record.beatsPerMinute,
                    recordedAt = record.time.iso(zone)
                )
            }
        additionalDao.insertRestingHeartRates(restingHeartRates)

        val skinTemperatureRecords = client.readAllRecords(SkinTemperatureRecord::class, timeRange)
        val skinTemperatures = skinTemperatureRecords.map { record ->
            SkinTemperatureEntity(
                sourceRecordId = record.metadata.recordId("skin_temperature", "${record.startTime}-${record.endTime}"),
                sourcePackageName = record.metadata.sourcePackageName(),
                baselineCelsius = record.baseline?.inCelsius,
                measurementLocation = record.measurementLocation,
                startAt = record.startTime.iso(zone),
                endAt = record.endTime.iso(zone)
            )
        }
        additionalDao.insertSkinTemperatures(skinTemperatures)
        val skinTemperatureDeltas = skinTemperatureRecords.flatMap { record ->
            record.deltas.mapIndexed { index, delta ->
                SkinTemperatureDeltaEntity(
                    sourceRecordId = record.metadata.recordId("skin_temperature_delta", "${delta.time}-$index"),
                    sourcePackageName = record.metadata.sourcePackageName(),
                    deltaCelsius = delta.delta.inCelsius,
                    recordedAt = delta.time.iso(zone)
                )
            }
        }
        additionalDao.insertSkinTemperatureDeltas(skinTemperatureDeltas)

        HealthSyncSummary(
            heightsInserted = heights.size,
            weightsInserted = weights.size,
            stepHoursInserted = stepHours,
            sleepsInserted = sleeps.size,
            additionalRecordsInserted = listOf(
                basalMetabolicRates.size,
                bloodGlucose.size,
                bloodPressure.size,
                bodyFat.size,
                distances.size,
                exerciseSessions.size,
                heartRates.size,
                nutrition.size,
                oxygenSaturations.size,
                activeCalories.size,
                powers.size,
                speeds.size,
                totalCalories.size,
                vo2Max.size,
                rawSteps.size,
                bodyTemperatures.size,
                elevationGained.size,
                floorsClimbed.size,
                heartRateVariability.size,
                hydration.size,
                intermenstrualBleeding.size,
                menstruationPeriods.size,
                menstruationFlows.size,
                respiratoryRates.size,
                restingHeartRates.size,
                skinTemperatures.size,
                skinTemperatureDeltas.size
            ).sum()
        )
    }

    private fun Instant.iso(zone: ZoneId): String =
        atZone(zone).toLocalDateTime().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)

    private fun Metadata.recordId(prefix: String, fallback: String): String =
        id.takeIf { it.isNotBlank() } ?: "$prefix:$fallback:${dataOrigin.packageName}"

    private fun Metadata.sourcePackageName(): String = dataOrigin.packageName

    private fun historyPermissionFor(range: HealthSyncRange): Set<String> {
        if (!range.requiresHistoryPermission) return emptySet()
        if (availabilityStatus() != HealthConnectClient.SDK_AVAILABLE) return emptySet()
        return runCatching {
            val client = HealthConnectClient.getOrCreate(context)
            val featureStatus = client.features.getFeatureStatus(
                HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_HISTORY
            )
            if (featureStatus == HealthConnectFeatures.FEATURE_STATUS_AVAILABLE) {
                setOf(HealthPermission.PERMISSION_READ_HEALTH_DATA_HISTORY)
            } else {
                emptySet()
            }
        }.getOrDefault(emptySet())
    }

    private suspend fun <T : Record> HealthConnectClient.readAllRecords(
        recordType: KClass<T>,
        timeRange: TimeRangeFilter
    ): List<T> {
        val records = mutableListOf<T>()
        var pageToken: String? = null
        do {
            val response = readRecords(
                ReadRecordsRequest(
                    recordType = recordType,
                    timeRangeFilter = timeRange,
                    pageSize = READ_PAGE_SIZE,
                    pageToken = pageToken
                )
            )
            records += response.records
            pageToken = response.pageToken
        } while (!pageToken.isNullOrBlank())
        return records
    }

    private suspend fun recalculateDailyDistanceSummary(
        distances: List<DistanceEntity>,
        startDate: String,
        endDate: String
    ) {
        val selectedSummaries = distances
            .groupBy { it.startAt.substringBefore("T") }
            .map { (date, dayRecords) ->
                val selectedSource = selectDistanceSource(dayRecords)
                val selectedRecords = dayRecords.filter { it.sourcePackageName == selectedSource }
                DailyDistanceSummaryEntity(
                    date = date,
                    sourcePackageName = selectedSource,
                    meters = selectedRecords.sumOf { it.meters },
                    recordCount = selectedRecords.size
                )
            }
        db.additionalHealthDao().deleteDailyDistanceSummaries(startDate, endDate)
        db.additionalHealthDao().insertDailyDistanceSummaries(selectedSummaries)
    }

    private fun selectDistanceSource(records: List<DistanceEntity>): String {
        return records
            .map { it.sourcePackageName }
            .distinct()
            .minWithOrNull(compareBy<String> { distanceSourcePriority(it) }.thenBy { it })
            ?: UNKNOWN_SOURCE
    }

    private fun distanceSourcePriority(sourcePackageName: String): Int {
        return when (sourcePackageName) {
            SAMSUNG_HEALTH_PACKAGE -> 0
            else -> 1
        }
    }

    companion object {
        private const val SAMSUNG_HEALTH_PACKAGE = "com.sec.android.app.shealth"
        private const val UNKNOWN_SOURCE = "unknown"
        private const val READ_PAGE_SIZE = 1000
    }
}
