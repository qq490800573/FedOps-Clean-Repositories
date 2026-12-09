package com.example.healthcollector.database

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

fun nowIso(): String = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)

@Entity(tableName = "basic_treat_records", indices = [Index(value = ["recordedAt"]), Index(value = ["hospitalName"]), Index(value = ["createdAt"])])
data class BasicTreatEntity(@PrimaryKey val id: Int, val treatType: String, val visitDays: String, val department: String, val diseaseCode: String, val diseaseName: String, val totalAmount: String, val hospitalCode: String, val hospitalName: String, val publicCharge: String, val deductibleAmt: String, val recordedAt: String, val createdAt: String = nowIso())

@Entity(tableName = "prescribe_drug_records", indices = [Index(value = ["recordedAt"]), Index(value = ["hospitalName"]), Index(value = ["drugName"]), Index(value = ["createdAt"])])
data class PrescribeDrugEntity(@PrimaryKey val id: Int, val oneDose: String, val drugName: String, val treatType: String, val ingredients: String, val hospitalName: String, val totalDosingDays: String, val dailyDosesNumber: String, val recordedAt: String, val createdAt: String = nowIso())

@Entity(tableName = "health_checkup_records", indices = [Index(value = ["recordedAt"]), Index(value = ["createdAt"])])
data class HealthCheckupEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val organizationName: String = "", val checkupType: String = "", val summary: String, val recordedAt: String, val createdAt: String = nowIso())

@Entity(tableName = "health_checkup_detail_records", indices = [Index(value = ["recordedAt"]), Index(value = ["hospitalName"]), Index(value = ["createdAt"])])
data class HealthCheckupDetailEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val obesityMeasurementJson: String, val hypertensionJson: String, val diabetesJson: String, val dyslipidemiaJson: String, val kidneyDiseaseJson: String, val anemiaJson: String, val liverDiseaseJson: String, val imagingStudyResultJson: String, val sensoryFunctionTestJson: String, val overallAssessment: String, val hospitalName: String, val recordedAt: String, val createdAt: String = nowIso())

@Entity(tableName = "hourly_steps", primaryKeys = ["recordedAt", "hour", "source"], indices = [Index(value = ["recordedAt", "source"]), Index(value = ["createdAt"])])
data class HourlyStepEntity(val recordedAt: String, val hour: Int, val steps: Int, val source: String, val createdAt: String = nowIso())

@Entity(tableName = "weight_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["recordedAt"]), Index(value = ["createdAt"])])
data class WeightEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String? = null, val sourcePackageName: String? = null, val value: String, val recordedAt: String, val createdAt: String = nowIso())

@Entity(tableName = "height_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["recordedAt"]), Index(value = ["createdAt"])])
data class HeightEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String? = null, val sourcePackageName: String? = null, val value: String, val recordedAt: String, val createdAt: String = nowIso())

@Entity(tableName = "sleep_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["startAt"]), Index(value = ["endAt"]), Index(value = ["createdAt"])])
data class SleepEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String? = null, val sourcePackageName: String? = null, val startAt: String, val endAt: String, val createdAt: String = nowIso())

@Entity(tableName = "environment_records", indices = [Index(value = ["recordedAt"]), Index(value = ["createdAt"])])
data class EnvironmentEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val serverId: Int, val region1DepthName: String, val region2DepthName: String, val region3DepthName: String, val x: Double, val y: Double, val pm10: Int?, val pm25: Int?, val o3: Double?, val no2: Double?, val co2: Double?, val so2: Double?, val pm10Grade: Int?, val pm25Grade: Int?, val o3Grade: Int?, val no2Grade: Int?, val co2Grade: Int?, val so2Grade: Int?, val temperature: Double?, val humidity: Double?, val recordedAt: String, val createdAt: String = nowIso())

data class HourlyData(val hour: Int, val steps: Int)
data class NameCountResult(val name: String, val count: Int)

@Entity(tableName = "basal_metabolic_rate_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["recordedAt"])])
data class BasalMetabolicRateEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String, val sourcePackageName: String, val kcalPerDay: Double, val recordedAt: String, val createdAt: String = nowIso())

@Entity(tableName = "blood_glucose_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["recordedAt"])])
data class BloodGlucoseEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String, val sourcePackageName: String, val milligramsPerDeciliter: Double, val millimolesPerLiter: Double, val specimenSource: Int, val mealType: Int, val relationToMeal: Int, val recordedAt: String, val createdAt: String = nowIso())

@Entity(tableName = "blood_pressure_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["recordedAt"])])
data class BloodPressureEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String, val sourcePackageName: String, val systolicMmHg: Double, val diastolicMmHg: Double, val bodyPosition: Int, val measurementLocation: Int, val recordedAt: String, val createdAt: String = nowIso())

@Entity(tableName = "body_fat_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["recordedAt"])])
data class BodyFatEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String, val sourcePackageName: String, val percentage: Double, val recordedAt: String, val createdAt: String = nowIso())

@Entity(tableName = "distance_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["startAt"]), Index(value = ["endAt"])])
data class DistanceEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String, val sourcePackageName: String, val meters: Double, val startAt: String, val endAt: String, val createdAt: String = nowIso())

@Entity(tableName = "daily_distance_summary", primaryKeys = ["date"])
data class DailyDistanceSummaryEntity(val date: String, val sourcePackageName: String, val meters: Double, val recordCount: Int, val createdAt: String = nowIso(), val updatedAt: String = nowIso())

@Entity(tableName = "exercise_session_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["startAt"]), Index(value = ["endAt"])])
data class ExerciseSessionEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String, val sourcePackageName: String, val exerciseType: Int, val title: String?, val notes: String?, val routeJson: String?, val startAt: String, val endAt: String, val createdAt: String = nowIso())

@Entity(tableName = "heart_rate_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["recordedAt"])])
data class HeartRateEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String, val sourcePackageName: String, val beatsPerMinute: Long, val recordedAt: String, val createdAt: String = nowIso())

@Entity(tableName = "nutrition_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["startAt"]), Index(value = ["endAt"])])
data class NutritionEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String, val sourcePackageName: String, val name: String?, val mealType: Int, val energyKcal: Double?, val proteinGrams: Double?, val totalCarbohydrateGrams: Double?, val totalFatGrams: Double?, val sugarGrams: Double?, val sodiumMilligrams: Double?, val dietaryFiberGrams: Double?, val startAt: String, val endAt: String, val createdAt: String = nowIso())

@Entity(tableName = "oxygen_saturation_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["recordedAt"])])
data class OxygenSaturationEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String, val sourcePackageName: String, val percentage: Double, val recordedAt: String, val createdAt: String = nowIso())

@Entity(tableName = "active_calories_burned_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["startAt"]), Index(value = ["endAt"])])
data class ActiveCaloriesBurnedEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String, val sourcePackageName: String, val kilocalories: Double, val startAt: String, val endAt: String, val createdAt: String = nowIso())

@Entity(tableName = "power_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["recordedAt"])])
data class PowerEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String, val sourcePackageName: String, val watts: Double, val recordedAt: String, val createdAt: String = nowIso())

@Entity(tableName = "speed_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["recordedAt"])])
data class SpeedEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String, val sourcePackageName: String, val metersPerSecond: Double, val recordedAt: String, val createdAt: String = nowIso())

@Entity(tableName = "total_calories_burned_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["startAt"]), Index(value = ["endAt"])])
data class TotalCaloriesBurnedEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String, val sourcePackageName: String, val kilocalories: Double, val startAt: String, val endAt: String, val createdAt: String = nowIso())

@Entity(tableName = "vo2_max_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["recordedAt"])])
data class Vo2MaxEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String, val sourcePackageName: String, val vo2MillilitersPerMinuteKilogram: Double, val measurementMethod: Int, val recordedAt: String, val createdAt: String = nowIso())

@Entity(tableName = "step_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["startAt"]), Index(value = ["endAt"])])
data class StepEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String, val sourcePackageName: String, val count: Long, val startAt: String, val endAt: String, val createdAt: String = nowIso())

@Entity(tableName = "body_temperature_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["recordedAt"])])
data class BodyTemperatureEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String, val sourcePackageName: String, val celsius: Double, val measurementLocation: Int, val recordedAt: String, val createdAt: String = nowIso())

@Entity(tableName = "elevation_gained_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["startAt"]), Index(value = ["endAt"])])
data class ElevationGainedEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String, val sourcePackageName: String, val meters: Double, val startAt: String, val endAt: String, val createdAt: String = nowIso())

@Entity(tableName = "floors_climbed_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["startAt"]), Index(value = ["endAt"])])
data class FloorsClimbedEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String, val sourcePackageName: String, val floors: Double, val startAt: String, val endAt: String, val createdAt: String = nowIso())

@Entity(tableName = "heart_rate_variability_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["recordedAt"])])
data class HeartRateVariabilityEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String, val sourcePackageName: String, val rmssdMillis: Double, val recordedAt: String, val createdAt: String = nowIso())

@Entity(tableName = "hydration_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["startAt"]), Index(value = ["endAt"])])
data class HydrationEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String, val sourcePackageName: String, val liters: Double, val startAt: String, val endAt: String, val createdAt: String = nowIso())

@Entity(tableName = "intermenstrual_bleeding_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["recordedAt"])])
data class IntermenstrualBleedingEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String, val sourcePackageName: String, val recordedAt: String, val createdAt: String = nowIso())

@Entity(tableName = "menstruation_period_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["startAt"]), Index(value = ["endAt"])])
data class MenstruationPeriodEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String, val sourcePackageName: String, val startAt: String, val endAt: String, val createdAt: String = nowIso())

@Entity(tableName = "menstruation_flow_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["recordedAt"])])
data class MenstruationFlowEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String, val sourcePackageName: String, val flow: Int, val recordedAt: String, val createdAt: String = nowIso())

@Entity(tableName = "respiratory_rate_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["recordedAt"])])
data class RespiratoryRateEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String, val sourcePackageName: String, val rate: Double, val recordedAt: String, val createdAt: String = nowIso())

@Entity(tableName = "resting_heart_rate_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["recordedAt"])])
data class RestingHeartRateEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String, val sourcePackageName: String, val beatsPerMinute: Long, val recordedAt: String, val createdAt: String = nowIso())

@Entity(tableName = "skin_temperature_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["startAt"]), Index(value = ["endAt"])])
data class SkinTemperatureEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String, val sourcePackageName: String, val baselineCelsius: Double?, val measurementLocation: Int, val startAt: String, val endAt: String, val createdAt: String = nowIso())

@Entity(tableName = "skin_temperature_delta_records", indices = [Index(value = ["sourceRecordId"], unique = true), Index(value = ["recordedAt"])])
data class SkinTemperatureDeltaEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sourceRecordId: String, val sourcePackageName: String, val deltaCelsius: Double, val recordedAt: String, val createdAt: String = nowIso())

@Entity(
    tableName = "ecg_beat_records",
    indices = [
        Index(value = ["recordedAt"]),
        Index(value = ["recordId"]),
        Index(value = ["deviceId"]),
        Index(value = ["sourceType"])
    ]
)
data class EcgBeatEntity(
    @PrimaryKey
    val sampleId: String,

    val deviceId: String,

    val recordId: String,

    val beatIndex: Int,

    val recordedAt: String,

    val signalJson: String,

    val label: Int,

    val labelName: String,

    val sourceType: String,

    val createdAt: String = nowIso()
)