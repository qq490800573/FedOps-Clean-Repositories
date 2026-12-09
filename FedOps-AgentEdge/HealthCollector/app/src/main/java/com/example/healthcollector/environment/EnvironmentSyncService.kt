package com.example.healthcollector.environment

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import androidx.core.content.ContextCompat
import com.example.healthcollector.database.AppDatabase
import com.example.healthcollector.database.EnvironmentEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.coroutines.resume

class EnvironmentSyncService(
    private val context: Context,
    private val db: AppDatabase,
    private val apiKey: String
) {
    suspend fun syncCurrentLocation(): Result<EnvironmentEntity> = runCatching {
        require(apiKey.isNotBlank()) { "OpenWeatherMap API key is not configured" }
        require(hasLocationPermission()) { "Location permission is required" }

        val location = getLastKnownLocation()
            ?: error("Current location is unavailable")
        val currentWeather = OpenWeatherParsers.parseCurrentWeather(
            getJson("https://api.openweathermap.org/data/2.5/weather?lat=${location.latitude}&lon=${location.longitude}&units=metric&appid=$apiKey")
        )
        val airPollution = OpenWeatherParsers.parseAirPollution(
            getJson("https://api.openweathermap.org/data/2.5/air_pollution?lat=${location.latitude}&lon=${location.longitude}&appid=$apiKey")
        )
        val entity = EnvironmentRecordMapper.toEntity(
            latitude = location.latitude,
            longitude = location.longitude,
            address = resolveAddress(location),
            currentWeather = currentWeather,
            airPollution = airPollution,
            recordedAt = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME),
            serverId = (System.currentTimeMillis() % Int.MAX_VALUE).toInt()
        )
        db.environmentDao().insert(entity)
        entity
    }

    fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    private suspend fun getLastKnownLocation(): Location? = suspendCancellableCoroutine { continuation ->
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val location = manager.getProviders(true)
            .mapNotNull { provider -> runCatching { manager.getLastKnownLocation(provider) }.getOrNull() }
            .maxByOrNull { it.time }
        continuation.resume(location)
    }

    private suspend fun getJson(url: String): String = withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 10_000
        connection.requestMethod = "GET"
        try {
            val stream = if (connection.responseCode in 200..299) connection.inputStream else connection.errorStream
            val body = stream.bufferedReader().use { it.readText() }
            if (connection.responseCode !in 200..299) {
                val message = runCatching { JSONObject(body).optString("message") }.getOrDefault("")
                error("OpenWeatherMap request failed: HTTP ${connection.responseCode} $message")
            }
            body
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun resolveAddress(location: Location): AddressParts = withContext(Dispatchers.IO) {
        val geocoder = Geocoder(context, Locale.KOREA)
        val address = runCatching {
            @Suppress("DEPRECATION")
            geocoder.getFromLocation(location.latitude, location.longitude, 1)?.firstOrNull()
        }.getOrNull()
        AddressParts(
            region1 = address?.adminArea.orEmpty().ifBlank { "Unknown" },
            region2 = address?.subAdminArea.orEmpty().ifBlank { address?.locality.orEmpty().ifBlank { "Unknown" } },
            region3 = address?.thoroughfare.orEmpty().ifBlank { address?.subLocality.orEmpty().ifBlank { "Unknown" } }
        )
    }
}

data class AddressParts(
    val region1: String,
    val region2: String,
    val region3: String
)

object EnvironmentRecordMapper {
    fun toEntity(
        latitude: Double,
        longitude: Double,
        address: AddressParts,
        currentWeather: CurrentWeatherValues,
        airPollution: AirPollutionValues,
        recordedAt: String,
        serverId: Int
    ): EnvironmentEntity {
        val pm10 = airPollution.pm10.roundedInt()
        val pm25 = airPollution.pm25.roundedInt()
        return EnvironmentEntity(
            serverId = serverId,
            region1DepthName = address.region1,
            region2DepthName = address.region2,
            region3DepthName = address.region3,
            x = longitude,
            y = latitude,
            pm10 = pm10,
            pm25 = pm25,
            o3 = airPollution.o3,
            no2 = airPollution.no2,
            co2 = airPollution.co,
            so2 = airPollution.so2,
            pm10Grade = PollutantGrades.pm10(pm10),
            pm25Grade = PollutantGrades.pm25(pm25),
            o3Grade = PollutantGrades.o3(airPollution.o3),
            no2Grade = PollutantGrades.no2(airPollution.no2),
            co2Grade = PollutantGrades.co(airPollution.co),
            so2Grade = PollutantGrades.so2(airPollution.so2),
            temperature = currentWeather.temperature,
            humidity = currentWeather.humidity,
            recordedAt = recordedAt
        )
    }
}
