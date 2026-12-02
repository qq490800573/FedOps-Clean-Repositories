package com.example.healthcollector.environment

import org.json.JSONObject
import kotlin.math.roundToInt

data class CurrentWeatherValues(
    val temperature: Double?,
    val humidity: Double?
)

data class AirPollutionValues(
    val pm10: Double?,
    val pm25: Double?,
    val o3: Double?,
    val no2: Double?,
    val co: Double?,
    val so2: Double?
)

object OpenWeatherParsers {
    fun parseCurrentWeather(rawJson: String): CurrentWeatherValues {
        val main = JSONObject(rawJson).optJSONObject("main")
        return CurrentWeatherValues(
            temperature = main?.optNullableDouble("temp"),
            humidity = main?.optNullableDouble("humidity")
        )
    }

    fun parseAirPollution(rawJson: String): AirPollutionValues {
        val components = JSONObject(rawJson)
            .optJSONArray("list")
            ?.optJSONObject(0)
            ?.optJSONObject("components")
        return AirPollutionValues(
            pm10 = components?.optNullableDouble("pm10"),
            pm25 = components?.optNullableDouble("pm2_5"),
            o3 = components?.optNullableDouble("o3"),
            no2 = components?.optNullableDouble("no2"),
            co = components?.optNullableDouble("co"),
            so2 = components?.optNullableDouble("so2")
        )
    }
}

object PollutantGrades {
    fun pm10(value: Int?) = value?.let { when { it <= 30 -> 1; it <= 80 -> 2; it <= 150 -> 3; else -> 4 } }
    fun pm25(value: Int?) = value?.let { when { it <= 15 -> 1; it <= 35 -> 2; it <= 75 -> 3; else -> 4 } }
    fun o3(value: Double?) = value?.let { when { it <= 30.0 -> 1; it <= 90.0 -> 2; it <= 150.0 -> 3; else -> 4 } }
    fun no2(value: Double?) = value?.let { when { it <= 30.0 -> 1; it <= 60.0 -> 2; it <= 200.0 -> 3; else -> 4 } }
    fun co(value: Double?) = value?.let { when { it <= 4400.0 -> 1; it <= 9400.0 -> 2; it <= 12400.0 -> 3; else -> 4 } }
    fun so2(value: Double?) = value?.let { when { it <= 20.0 -> 1; it <= 80.0 -> 2; it <= 250.0 -> 3; else -> 4 } }
}

fun Double?.roundedInt(): Int? = this?.roundToInt()

private fun JSONObject.optNullableDouble(name: String): Double? {
    return if (has(name) && !isNull(name)) optDouble(name) else null
}
