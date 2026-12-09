package com.example.healthcollector.database

import android.content.Context
import androidx.room.Database
import androidx.room.migration.Migration
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        BasicTreatEntity::class,
        PrescribeDrugEntity::class,
        HealthCheckupEntity::class,
        HealthCheckupDetailEntity::class,
        HourlyStepEntity::class,
        WeightEntity::class,
        HeightEntity::class,
        SleepEntity::class,
        EnvironmentEntity::class,
        BasalMetabolicRateEntity::class,
        BloodGlucoseEntity::class,
        BloodPressureEntity::class,
        BodyFatEntity::class,
        DistanceEntity::class,
        ExerciseSessionEntity::class,
        HeartRateEntity::class,
        NutritionEntity::class,
        OxygenSaturationEntity::class,
        ActiveCaloriesBurnedEntity::class,
        PowerEntity::class,
        SpeedEntity::class,
        TotalCaloriesBurnedEntity::class,
        Vo2MaxEntity::class,
        StepEntity::class,
        BodyTemperatureEntity::class,
        DailyDistanceSummaryEntity::class,
        ElevationGainedEntity::class,
        FloorsClimbedEntity::class,
        HeartRateVariabilityEntity::class,
        HydrationEntity::class,
        IntermenstrualBleedingEntity::class,
        MenstruationPeriodEntity::class,
        MenstruationFlowEntity::class,
        RespiratoryRateEntity::class,
        RestingHeartRateEntity::class,
        SkinTemperatureEntity::class,
        SkinTemperatureDeltaEntity::class,
        ImportedDatasetEntity::class,
        ImportedDatasetSampleEntity::class,
        EcgBeatEntity::class
    ],
    version = 9,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun basicTreatDao(): BasicTreatDao
    abstract fun prescribeDrugDao(): PrescribeDrugDao
    abstract fun healthCheckupDao(): HealthCheckupDao
    abstract fun healthCheckupDetailDao(): HealthCheckupDetailDao
    abstract fun stepCountDao(): StepCountDao
    abstract fun weightDao(): WeightDao
    abstract fun heightDao(): HeightDao
    abstract fun sleepDao(): SleepDao
    abstract fun environmentDao(): EnvironmentDao
    abstract fun additionalHealthDao(): AdditionalHealthDao
    abstract fun importedDatasetDao(): ImportedDatasetDao
    abstract fun ecgBeatDao(): EcgBeatDao

    companion object {

        private const val DATABASE_NAME = "health_data.db"

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: buildDatabase(context).also { INSTANCE = it }
            }
        }

        private fun buildDatabase(context: Context): AppDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                DATABASE_NAME
            )
                .addMigrations(
                    MIGRATION_4_5,
                    MIGRATION_5_6,
                    MIGRATION_6_7,
                    MIGRATION_7_8,
                    MIGRATION_8_9
                )
                .build()
        }

        val MIGRATION_8_9 = object:Migration(8,9) {
            override fun migrate(db:SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS imported_dataset_versions (versionId TEXT NOT NULL PRIMARY KEY, datasetId TEXT NOT NULL, filePath TEXT NOT NULL, sha256 TEXT NOT NULL, sampleCount INTEGER NOT NULL, importedAt TEXT NOT NULL, schemaJson TEXT NOT NULL, sourceType TEXT NOT NULL, active INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS imported_dataset_samples (versionId TEXT NOT NULL, rowIndex INTEGER NOT NULL, valuesJson TEXT NOT NULL, PRIMARY KEY(versionId,rowIndex))")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {

            override fun migrate(db: SupportSQLiteDatabase) {

                db.createInstantTable(
                    "basal_metabolic_rate_records",
                    "kcalPerDay REAL NOT NULL"
                )

                db.createInstantTable(
                    "blood_glucose_records",
                    "milligramsPerDeciliter REAL NOT NULL, " +
                            "millimolesPerLiter REAL NOT NULL, " +
                            "specimenSource INTEGER NOT NULL, " +
                            "mealType INTEGER NOT NULL, " +
                            "relationToMeal INTEGER NOT NULL"
                )

                db.createInstantTable(
                    "blood_pressure_records",
                    "systolicMmHg REAL NOT NULL, " +
                            "diastolicMmHg REAL NOT NULL, " +
                            "bodyPosition INTEGER NOT NULL, " +
                            "measurementLocation INTEGER NOT NULL"
                )

                db.createInstantTable(
                    "body_fat_records",
                    "percentage REAL NOT NULL"
                )

                db.createIntervalTable(
                    "distance_records",
                    "meters REAL NOT NULL"
                )

                db.createIntervalTable(
                    "exercise_session_records",
                    "exerciseType INTEGER NOT NULL, title TEXT, notes TEXT"
                )

                db.createInstantTable(
                    "heart_rate_records",
                    "beatsPerMinute INTEGER NOT NULL"
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS nutrition_records (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        sourceRecordId TEXT NOT NULL,
                        sourcePackageName TEXT NOT NULL,
                        name TEXT,
                        mealType INTEGER NOT NULL,
                        energyKcal REAL,
                        proteinGrams REAL,
                        totalCarbohydrateGrams REAL,
                        totalFatGrams REAL,
                        sugarGrams REAL,
                        sodiumMilligrams REAL,
                        dietaryFiberGrams REAL,
                        startAt TEXT NOT NULL,
                        endAt TEXT NOT NULL,
                        createdAt TEXT NOT NULL
                    )
                    """.trimIndent()
                )

                db.createUniqueIndex(
                    "nutrition_records",
                    "sourceRecordId"
                )

                db.createIndex(
                    "nutrition_records",
                    "startAt"
                )

                db.createIndex(
                    "nutrition_records",
                    "endAt"
                )

                db.createInstantTable(
                    "oxygen_saturation_records",
                    "percentage REAL NOT NULL"
                )

                db.createIntervalTable(
                    "active_calories_burned_records",
                    "kilocalories REAL NOT NULL"
                )

                db.createInstantTable(
                    "power_records",
                    "watts REAL NOT NULL"
                )

                db.createInstantTable(
                    "speed_records",
                    "metersPerSecond REAL NOT NULL"
                )

                db.createIntervalTable(
                    "total_calories_burned_records",
                    "kilocalories REAL NOT NULL"
                )

                db.createInstantTable(
                    "vo2_max_records",
                    "vo2MillilitersPerMinuteKilogram REAL NOT NULL, " +
                            "measurementMethod INTEGER NOT NULL"
                )
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {

            override fun migrate(db: SupportSQLiteDatabase) {

                db.addNullableTextColumn(
                    "height_records",
                    "sourceRecordId"
                )

                db.addNullableTextColumn(
                    "height_records",
                    "sourcePackageName"
                )

                db.createUniqueIndex(
                    "height_records",
                    "sourceRecordId"
                )

                db.addNullableTextColumn(
                    "weight_records",
                    "sourceRecordId"
                )

                db.addNullableTextColumn(
                    "weight_records",
                    "sourcePackageName"
                )

                db.createUniqueIndex(
                    "weight_records",
                    "sourceRecordId"
                )

                db.addNullableTextColumn(
                    "sleep_records",
                    "sourceRecordId"
                )

                db.addNullableTextColumn(
                    "sleep_records",
                    "sourcePackageName"
                )

                db.createUniqueIndex(
                    "sleep_records",
                    "sourceRecordId"
                )

                db.addNullableTextColumn(
                    "exercise_session_records",
                    "routeJson"
                )

                db.createIntervalTable(
                    "step_records",
                    "count INTEGER NOT NULL"
                )

                db.createInstantTable(
                    "body_temperature_records",
                    "celsius REAL NOT NULL, measurementLocation INTEGER NOT NULL"
                )

                db.createIntervalTable(
                    "elevation_gained_records",
                    "meters REAL NOT NULL"
                )

                db.createIntervalTable(
                    "floors_climbed_records",
                    "floors REAL NOT NULL"
                )

                db.createInstantTable(
                    "heart_rate_variability_records",
                    "rmssdMillis REAL NOT NULL"
                )

                db.createIntervalTable(
                    "hydration_records",
                    "liters REAL NOT NULL"
                )

                db.createInstantTable(
                    "intermenstrual_bleeding_records",
                    ""
                )

                db.createIntervalTable(
                    "menstruation_period_records",
                    ""
                )

                db.createInstantTable(
                    "menstruation_flow_records",
                    "flow INTEGER NOT NULL"
                )

                db.createInstantTable(
                    "respiratory_rate_records",
                    "rate REAL NOT NULL"
                )

                db.createInstantTable(
                    "resting_heart_rate_records",
                    "beatsPerMinute INTEGER NOT NULL"
                )

                db.createIntervalTable(
                    "skin_temperature_records",
                    "baselineCelsius REAL, measurementLocation INTEGER NOT NULL"
                )

                db.createInstantTable(
                    "skin_temperature_delta_records",
                    "deltaCelsius REAL NOT NULL"
                )
            }
        }

        private val MIGRATION_6_7 = object : Migration(6, 7) {

            override fun migrate(db: SupportSQLiteDatabase) {
                db.createDailyDistanceSummaryTable()
            }
        }

        private val MIGRATION_7_8 = object : Migration(7, 8) {

            override fun migrate(db: SupportSQLiteDatabase) {

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS ecg_beat_records (
                        sampleId TEXT NOT NULL,
                        deviceId TEXT NOT NULL,
                        recordId TEXT NOT NULL,
                        beatIndex INTEGER NOT NULL,
                        recordedAt TEXT NOT NULL,
                        signalJson TEXT NOT NULL,
                        label INTEGER NOT NULL,
                        labelName TEXT NOT NULL,
                        sourceType TEXT NOT NULL,
                        createdAt TEXT NOT NULL,
                        PRIMARY KEY(sampleId)
                    )
                    """.trimIndent()
                )

                db.createIndex(
                    "ecg_beat_records",
                    "recordedAt"
                )

                db.createIndex(
                    "ecg_beat_records",
                    "recordId"
                )

                db.createIndex(
                    "ecg_beat_records",
                    "deviceId"
                )

                db.createIndex(
                    "ecg_beat_records",
                    "sourceType"
                )
            }
        }

        private fun SupportSQLiteDatabase.createInstantTable(
            tableName: String,
            valueColumns: String
        ) {
            execSQL(
                """
                CREATE TABLE IF NOT EXISTS $tableName (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    sourceRecordId TEXT NOT NULL,
                    sourcePackageName TEXT NOT NULL,
                    ${valueColumns.prefixCommaIfNeeded()}
                    recordedAt TEXT NOT NULL,
                    createdAt TEXT NOT NULL
                )
                """.trimIndent()
            )

            createUniqueIndex(
                tableName,
                "sourceRecordId"
            )

            createIndex(
                tableName,
                "recordedAt"
            )
        }

        private fun SupportSQLiteDatabase.createIntervalTable(
            tableName: String,
            valueColumns: String
        ) {
            execSQL(
                """
                CREATE TABLE IF NOT EXISTS $tableName (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    sourceRecordId TEXT NOT NULL,
                    sourcePackageName TEXT NOT NULL,
                    ${valueColumns.prefixCommaIfNeeded()}
                    startAt TEXT NOT NULL,
                    endAt TEXT NOT NULL,
                    createdAt TEXT NOT NULL
                )
                """.trimIndent()
            )

            createUniqueIndex(
                tableName,
                "sourceRecordId"
            )

            createIndex(
                tableName,
                "startAt"
            )

            createIndex(
                tableName,
                "endAt"
            )
        }

        private fun SupportSQLiteDatabase.createUniqueIndex(
            tableName: String,
            column: String
        ) {
            execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS " +
                        "index_${tableName}_$column ON $tableName ($column)"
            )
        }

        private fun SupportSQLiteDatabase.createIndex(
            tableName: String,
            column: String
        ) {
            execSQL(
                "CREATE INDEX IF NOT EXISTS " +
                        "index_${tableName}_$column ON $tableName ($column)"
            )
        }

        private fun SupportSQLiteDatabase.addNullableTextColumn(
            tableName: String,
            column: String
        ) {
            execSQL(
                "ALTER TABLE $tableName ADD COLUMN $column TEXT"
            )
        }

        private fun SupportSQLiteDatabase.createDailyDistanceSummaryTable() {

            execSQL(
                """
                CREATE TABLE IF NOT EXISTS daily_distance_summary (
                    date TEXT NOT NULL,
                    sourcePackageName TEXT NOT NULL,
                    meters REAL NOT NULL,
                    recordCount INTEGER NOT NULL,
                    createdAt TEXT NOT NULL,
                    updatedAt TEXT NOT NULL,
                    PRIMARY KEY(date)
                )
                """.trimIndent()
            )
        }

        private fun String.prefixCommaIfNeeded(): String =
            if (isBlank()) {
                ""
            } else {
                "$this,"
            }
    }
}