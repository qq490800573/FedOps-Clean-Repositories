# SBA HealthCollector 데이터베이스 가이드

> 현재 앱의 Room 로컬 DB 구조 정리 문서  
> 기준 코드: `app/src/main/java/com/example/healthcollector/database`  
> 최종 업데이트: 2026-06-24

---

## 개요

| 항목 | 값 |
|---|---|
| DB 이름 | `health_data.db` |
| DB 버전 | `7` |
| 라이브러리 | Room |
| Android 패키지 | `com.example.healthcollector` |
| 마이그레이션 | `4 -> 5`, `5 -> 6`, `6 -> 7` |
| 마이그레이션 실패 정책 | `fallbackToDestructiveMigration()` |

## 데이터 출처

| 출처 | 설명 | 저장 테이블 |
|---|---|---|
| Health Connect | 삼성 헬스, Google Health/Fitbit 등 Health Connect 제공 앱에서 읽어온 건강 데이터 | 대부분의 `*_records` 테이블 |
| OpenWeatherMap + 기기 위치 | 현재 위치 기반 날씨/대기질 | `environment_records` |
| 외부 행정/검진 데이터 | 진료/처방/검진 데이터 저장용 테이블. 현재 앱에서는 자동 수집 또는 자동 생성하지 않음 | `basic_treat_records`, `prescribe_drug_records`, `health_checkup_records`, `health_checkup_detail_records` |

## 공통 규칙

### 시간 컬럼

모든 시간 값은 문자열(`String`)로 저장한다. 앱에서는 `DateTimeFormatter.ISO_LOCAL_DATE_TIME` 형식을 사용한다.

| 컬럼 | 의미 | 예시 |
|---|---|---|
| `recordedAt` | 단일 시점 측정 시간 | `2026-06-24T14:30:00` |
| `startAt` | 구간 데이터 시작 시간 | `2026-06-24T09:00:00` |
| `endAt` | 구간 데이터 종료 시간 | `2026-06-24T10:00:00` |
| `createdAt` | 로컬 DB 저장 시각 | `2026-06-24T14:31:00` |
| `updatedAt` | 요약 데이터 갱신 시각 | `2026-06-24T14:31:00` |

### Health Connect 공통 컬럼

Health Connect에서 가져오는 원천 데이터 테이블은 중복 저장을 줄이기 위해 대부분 아래 컬럼을 가진다.

| 컬럼 | 타입 | 의미 |
|---|---|---|
| `id` | Long | 로컬 DB 자동 증가 PK |
| `sourceRecordId` | String | Health Connect 원본 record ID. 없으면 앱에서 `데이터종류:시간:패키지명` 형태로 생성 |
| `sourcePackageName` | String | 원본 데이터를 제공한 앱 패키지명 |
| `createdAt` | String | 로컬 DB 저장 시각 |

`sourceRecordId`에는 unique index가 걸려 있어 같은 원본 record가 다시 동기화되어도 중복 row가 쌓이지 않도록 설계되어 있다.

대표 패키지명:

| 패키지명 | 의미 |
|---|---|
| `com.sec.android.app.shealth` | Samsung Health |
| 기타 패키지명 | Google Health/Fitbit 등 Health Connect에 연결된 다른 제공 앱 |

---

## 전체 테이블 목록

| # | 테이블 | 엔티티 | 데이터 | 출처 |
|---:|---|---|---|---|
| 1 | `basic_treat_records` | `BasicTreatEntity` | 진료 기록 | 외부 행정 데이터 |
| 2 | `prescribe_drug_records` | `PrescribeDrugEntity` | 처방/조제 기록 | 외부 행정 데이터 |
| 3 | `health_checkup_records` | `HealthCheckupEntity` | 건강검진 요약 | 외부 검진 데이터 |
| 4 | `health_checkup_detail_records` | `HealthCheckupDetailEntity` | 건강검진 상세 | 외부 검진 데이터 |
| 5 | `hourly_steps` | `HourlyStepEntity` | 시간별 걸음수 | Health Connect 가공 |
| 6 | `height_records` | `HeightEntity` | 키 | Health Connect |
| 7 | `weight_records` | `WeightEntity` | 체중 | Health Connect |
| 8 | `sleep_records` | `SleepEntity` | 수면 세션 | Health Connect |
| 9 | `environment_records` | `EnvironmentEntity` | 날씨/대기질 | OpenWeatherMap |
| 10 | `basal_metabolic_rate_records` | `BasalMetabolicRateEntity` | 기초대사율 | Health Connect |
| 11 | `blood_glucose_records` | `BloodGlucoseEntity` | 혈당 | Health Connect |
| 12 | `blood_pressure_records` | `BloodPressureEntity` | 혈압 | Health Connect |
| 13 | `body_fat_records` | `BodyFatEntity` | 체지방률 | Health Connect |
| 14 | `distance_records` | `DistanceEntity` | 거리 원본 | Health Connect |
| 15 | `daily_distance_summary` | `DailyDistanceSummaryEntity` | 일별 거리 요약 | Health Connect 가공 |
| 16 | `exercise_session_records` | `ExerciseSessionEntity` | 운동 세션 | Health Connect |
| 17 | `heart_rate_records` | `HeartRateEntity` | 심박수 샘플 | Health Connect |
| 18 | `nutrition_records` | `NutritionEntity` | 영양 | Health Connect |
| 19 | `oxygen_saturation_records` | `OxygenSaturationEntity` | 산소포화도 | Health Connect |
| 20 | `active_calories_burned_records` | `ActiveCaloriesBurnedEntity` | 활동 칼로리 | Health Connect |
| 21 | `power_records` | `PowerEntity` | 운동 파워 | Health Connect |
| 22 | `speed_records` | `SpeedEntity` | 속도 샘플 | Health Connect |
| 23 | `total_calories_burned_records` | `TotalCaloriesBurnedEntity` | 총 칼로리 소모량 | Health Connect |
| 24 | `vo2_max_records` | `Vo2MaxEntity` | 최대 산소 섭취량 | Health Connect |
| 25 | `step_records` | `StepEntity` | 걸음수 원본 구간 | Health Connect |
| 26 | `body_temperature_records` | `BodyTemperatureEntity` | 체온 | Health Connect |
| 27 | `elevation_gained_records` | `ElevationGainedEntity` | 올라간 고도 | Health Connect |
| 28 | `floors_climbed_records` | `FloorsClimbedEntity` | 올라간 층수 | Health Connect |
| 29 | `heart_rate_variability_records` | `HeartRateVariabilityEntity` | 심박 변이도 RMSSD | Health Connect |
| 30 | `hydration_records` | `HydrationEntity` | 수분 섭취 | Health Connect |
| 31 | `intermenstrual_bleeding_records` | `IntermenstrualBleedingEntity` | 부정 출혈 | Health Connect |
| 32 | `menstruation_period_records` | `MenstruationPeriodEntity` | 월경 기간 | Health Connect |
| 33 | `menstruation_flow_records` | `MenstruationFlowEntity` | 월경량 | Health Connect |
| 34 | `respiratory_rate_records` | `RespiratoryRateEntity` | 호흡수 | Health Connect |
| 35 | `resting_heart_rate_records` | `RestingHeartRateEntity` | 안정 시 심박수 | Health Connect |
| 36 | `skin_temperature_records` | `SkinTemperatureEntity` | 피부 온도 기준값 | Health Connect |
| 37 | `skin_temperature_delta_records` | `SkinTemperatureDeltaEntity` | 피부 온도 변화량 | Health Connect |

---

## 외부 행정/검진 데이터 테이블

### `basic_treat_records`

진료 기록 테이블이다. 현재 앱에서는 자동 수집하거나 앱 시작 시 데이터를 자동 생성하지 않는다.

| 컬럼 | 타입 | 설명 |
|---|---|---|
| `id` | Int | 서버/원본 기준 ID, PK |
| `treatType` | String | 진료 구분 |
| `visitDays` | String | 내원/요양 일수 |
| `department` | String | 진료과 |
| `diseaseCode` | String | 질병 코드 |
| `diseaseName` | String | 질병명 |
| `totalAmount` | String | 총 진료비 |
| `hospitalCode` | String | 의료기관 코드 |
| `hospitalName` | String | 의료기관명 |
| `publicCharge` | String | 공단 부담금 |
| `deductibleAmt` | String | 본인 부담금 |
| `recordedAt` | String | 진료일 |
| `createdAt` | String | 저장 시각 |

### `prescribe_drug_records`

처방/조제 기록 테이블이다. 현재 앱에서는 자동 수집하거나 앱 시작 시 데이터를 자동 생성하지 않는다.

| 컬럼 | 타입 | 설명 |
|---|---|---|
| `id` | Int | 서버/원본 기준 ID, PK |
| `oneDose` | String | 1회 투약량 |
| `drugName` | String | 약품명 |
| `treatType` | String | 진료 구분 |
| `ingredients` | String | 성분 |
| `hospitalName` | String | 조제/처방 기관명 |
| `totalDosingDays` | String | 총 투약 일수 |
| `dailyDosesNumber` | String | 1일 투약 횟수 |
| `recordedAt` | String | 처방/조제일 |
| `createdAt` | String | 저장 시각 |

### `health_checkup_records`

건강검진 요약 테이블이다. 현재 앱에서는 자동 수집하거나 앱 시작 시 데이터를 자동 생성하지 않는다.

| 컬럼 | 타입 | 설명 |
|---|---|---|
| `id` | Long | 로컬 자동 증가 PK |
| `organizationName` | String | 검진 기관명 |
| `checkupType` | String | 검진 유형 |
| `summary` | String | 검진 요약 |
| `recordedAt` | String | 검진일 |
| `createdAt` | String | 저장 시각 |

### `health_checkup_detail_records`

건강검진 상세 테이블이다. 항목별 상세 결과는 JSON 문자열로 저장한다.

| 컬럼 | 타입 | 설명 |
|---|---|---|
| `id` | Long | 로컬 자동 증가 PK |
| `obesityMeasurementJson` | String | 비만 측정 JSON |
| `hypertensionJson` | String | 고혈압 검사 JSON |
| `diabetesJson` | String | 당뇨 검사 JSON |
| `dyslipidemiaJson` | String | 이상지질혈증 JSON |
| `kidneyDiseaseJson` | String | 신장질환 JSON |
| `anemiaJson` | String | 빈혈 JSON |
| `liverDiseaseJson` | String | 간질환 JSON |
| `imagingStudyResultJson` | String | 영상검사 결과 JSON |
| `sensoryFunctionTestJson` | String | 감각기능 검사 JSON |
| `overallAssessment` | String | 종합 소견 |
| `hospitalName` | String | 검진 기관명 |
| `recordedAt` | String | 검진일 |
| `createdAt` | String | 저장 시각 |

---

## 핵심 수집 테이블

### `height_records`

| 컬럼 | 타입 | 설명 |
|---|---|---|
| `id` | Long | 로컬 자동 증가 PK |
| `sourceRecordId` | String? | Health Connect 원본 ID |
| `sourcePackageName` | String? | 원본 앱 패키지명 |
| `value` | String | 키(cm) |
| `recordedAt` | String | 측정 시각 |
| `createdAt` | String | 저장 시각 |

### `weight_records`

| 컬럼 | 타입 | 설명 |
|---|---|---|
| `id` | Long | 로컬 자동 증가 PK |
| `sourceRecordId` | String? | Health Connect 원본 ID |
| `sourcePackageName` | String? | 원본 앱 패키지명 |
| `value` | String | 체중(kg) |
| `recordedAt` | String | 측정 시각 |
| `createdAt` | String | 저장 시각 |

### `hourly_steps`

시간별 걸음수 집계 테이블이다. Health Connect의 `StepsRecord`를 시간 단위로 가공해 저장한다.

| 컬럼 | 타입 | 설명 |
|---|---|---|
| `recordedAt` | String | 날짜, PK 일부 |
| `hour` | Int | 시간(0-23), PK 일부 |
| `steps` | Int | 걸음수 |
| `source` | String | 데이터 출처, PK 일부. 예: `HEALTH_CONNECT` |
| `createdAt` | String | 저장 시각 |

PK: `(recordedAt, hour, source)`

### `step_records`

Health Connect에서 읽은 원본 걸음수 구간 데이터다.

| 컬럼 | 타입 | 설명 |
|---|---|---|
| `id` | Long | 로컬 자동 증가 PK |
| `sourceRecordId` | String | Health Connect 원본 ID |
| `sourcePackageName` | String | 원본 앱 패키지명 |
| `count` | Long | 구간 걸음수 |
| `startAt` | String | 시작 시각 |
| `endAt` | String | 종료 시각 |
| `createdAt` | String | 저장 시각 |

### `sleep_records`

| 컬럼 | 타입 | 설명 |
|---|---|---|
| `id` | Long | 로컬 자동 증가 PK |
| `sourceRecordId` | String? | Health Connect 원본 ID |
| `sourcePackageName` | String? | 원본 앱 패키지명 |
| `startAt` | String | 수면 시작 시각 |
| `endAt` | String | 수면 종료 시각 |
| `createdAt` | String | 저장 시각 |

---

## 환경 정보 테이블

### `environment_records`

현재 위치를 기반으로 OpenWeatherMap API에서 날씨와 대기질을 가져와 저장한다.

| 컬럼 | 타입 | 설명 |
|---|---|---|
| `id` | Long | 로컬 자동 증가 PK |
| `serverId` | Int | 로컬 생성 식별값 |
| `region1DepthName` | String | 시/도 |
| `region2DepthName` | String | 시/군/구 |
| `region3DepthName` | String | 읍/면/동 또는 도로명 |
| `x` | Double | 경도 |
| `y` | Double | 위도 |
| `pm10` | Int? | 미세먼지 PM10 |
| `pm25` | Int? | 초미세먼지 PM2.5 |
| `o3` | Double? | 오존 |
| `no2` | Double? | 이산화질소 |
| `co2` | Double? | 코드상 컬럼명은 `co2`지만 실제 저장값은 OpenWeatherMap의 CO |
| `so2` | Double? | 아황산가스 |
| `pm10Grade` | Int? | PM10 등급 |
| `pm25Grade` | Int? | PM2.5 등급 |
| `o3Grade` | Int? | O3 등급 |
| `no2Grade` | Int? | NO2 등급 |
| `co2Grade` | Int? | 코드상 컬럼명은 `co2Grade`지만 실제 저장값은 CO 등급 |
| `so2Grade` | Int? | SO2 등급 |
| `temperature` | Double? | 현재 기온, 섭씨 |
| `humidity` | Double? | 습도, % |
| `recordedAt` | String | 측정/요청 시각 |
| `createdAt` | String | 저장 시각 |

---

## Health Connect 상세 테이블

### 단일 시점 데이터

아래 테이블은 `recordedAt`을 가진 단일 시점 측정 데이터다.

| 테이블 | 값 컬럼 | 단위/의미 |
|---|---|---|
| `basal_metabolic_rate_records` | `kcalPerDay` | 기초대사율, kcal/day |
| `blood_glucose_records` | `milligramsPerDeciliter`, `millimolesPerLiter`, `specimenSource`, `mealType`, `relationToMeal` | 혈당 및 Health Connect 분류값 |
| `blood_pressure_records` | `systolicMmHg`, `diastolicMmHg`, `bodyPosition`, `measurementLocation` | 수축기/이완기 혈압 및 Health Connect 분류값 |
| `body_fat_records` | `percentage` | 체지방률, % |
| `heart_rate_records` | `beatsPerMinute` | 심박수, bpm |
| `oxygen_saturation_records` | `percentage` | 산소포화도, % |
| `power_records` | `watts` | 운동 파워, W |
| `speed_records` | `metersPerSecond` | 속도, m/s |
| `vo2_max_records` | `vo2MillilitersPerMinuteKilogram`, `measurementMethod` | 최대 산소 섭취량 및 측정 방식 |
| `body_temperature_records` | `celsius`, `measurementLocation` | 체온 및 측정 위치 |
| `heart_rate_variability_records` | `rmssdMillis` | 심박 변이도 RMSSD, ms |
| `intermenstrual_bleeding_records` | 없음 | 부정 출혈 발생 시점 |
| `menstruation_flow_records` | `flow` | 월경량 분류값 |
| `respiratory_rate_records` | `rate` | 호흡수, breaths/min |
| `resting_heart_rate_records` | `beatsPerMinute` | 안정 시 심박수, bpm |
| `skin_temperature_delta_records` | `deltaCelsius` | 피부 온도 변화량, 섭씨 |

공통 컬럼:

| 컬럼 | 타입 |
|---|---|
| `id` | Long |
| `sourceRecordId` | String |
| `sourcePackageName` | String |
| `recordedAt` | String |
| `createdAt` | String |

### 구간 데이터

아래 테이블은 `startAt`, `endAt`을 가진 구간 데이터다.

| 테이블 | 값 컬럼 | 단위/의미 |
|---|---|---|
| `distance_records` | `meters` | 이동 거리, m |
| `exercise_session_records` | `exerciseType`, `title`, `notes`, `routeJson` | 운동 종류, 제목, 메모, 경로 정보 |
| `nutrition_records` | `name`, `mealType`, `energyKcal`, `proteinGrams`, `totalCarbohydrateGrams`, `totalFatGrams`, `sugarGrams`, `sodiumMilligrams`, `dietaryFiberGrams` | 식사/영양 정보 |
| `active_calories_burned_records` | `kilocalories` | 활동 칼로리, kcal |
| `total_calories_burned_records` | `kilocalories` | 총 소모 칼로리, kcal |
| `elevation_gained_records` | `meters` | 올라간 고도, m |
| `floors_climbed_records` | `floors` | 올라간 층수 |
| `hydration_records` | `liters` | 수분 섭취량, L |
| `menstruation_period_records` | 없음 | 월경 기간 |
| `skin_temperature_records` | `baselineCelsius`, `measurementLocation` | 피부 온도 기준값 및 측정 위치 |

공통 컬럼:

| 컬럼 | 타입 |
|---|---|
| `id` | Long |
| `sourceRecordId` | String |
| `sourcePackageName` | String |
| `startAt` | String |
| `endAt` | String |
| `createdAt` | String |

---

## 거리 요약 테이블

### `daily_distance_summary`

`distance_records`는 삼성 헬스와 Google Health/Fitbit 등 여러 앱이 서로 다른 단위와 빈도로 기록할 수 있다. 그래서 일별 조회용으로 별도 요약 테이블을 둔다.

현재 source priority는 삼성 헬스 우선이다.

| 우선순위 | 패키지명 |
|---:|---|
| 1 | `com.sec.android.app.shealth` |
| 2 | 그 외 source |

| 컬럼 | 타입 | 설명 |
|---|---|---|
| `date` | String | 날짜, PK |
| `sourcePackageName` | String | 해당 날짜 요약에 사용한 원본 앱 |
| `meters` | Double | 선택된 source의 일별 거리 합계 |
| `recordCount` | Int | 요약에 포함된 원본 record 수 |
| `createdAt` | String | 생성 시각 |
| `updatedAt` | String | 갱신 시각 |

---

## 인덱스 및 중복 처리

| 대상 | 인덱스/키 |
|---|---|
| Health Connect 원본 테이블 대부분 | `sourceRecordId` unique index |
| 단일 시점 테이블 | `recordedAt` index |
| 구간 테이블 | `startAt`, `endAt` index |
| `height_records`, `weight_records`, `sleep_records` | `sourceRecordId` unique index |
| `hourly_steps` | `(recordedAt, hour, source)` composite PK |
| `daily_distance_summary` | `date` PK |

주의:

- Health Connect 원본 데이터는 같은 `sourceRecordId` 기준으로 replace된다.
- `distance_records` 자체는 원본을 보존하고, 실제 일별 조회는 `daily_distance_summary`를 우선 사용하는 것이 중복 합산 위험이 낮다.

---

## 주요 DAO

| DAO | 담당 테이블 |
|---|---|
| `BasicTreatDao` | `basic_treat_records` |
| `PrescribeDrugDao` | `prescribe_drug_records` |
| `HealthCheckupDao` | `health_checkup_records` |
| `HealthCheckupDetailDao` | `health_checkup_detail_records` |
| `StepCountDao` | `hourly_steps` |
| `WeightDao` | `weight_records` |
| `HeightDao` | `height_records` |
| `SleepDao` | `sleep_records` |
| `EnvironmentDao` | `environment_records` |
| `AdditionalHealthDao` | Health Connect 상세 테이블 및 `daily_distance_summary` |

## 관련 구현 파일

| 파일 | 역할 |
|---|---|
| `HealthEntities.kt` | Room Entity 정의 |
| `HealthDao.kt` | DAO 정의 |
| `AppDatabase.kt` | DB 이름, 버전, 마이그레이션 |
| `HealthConnectSyncService.kt` | Health Connect 읽기 및 DB 저장 |
| `EnvironmentSyncService.kt` | 위치 기반 OpenWeatherMap 조회 및 저장 |
| `HealthCollectorViewModel.kt` | 수집/동기화 호출 및 앱 내 DB 조회 상태 |
