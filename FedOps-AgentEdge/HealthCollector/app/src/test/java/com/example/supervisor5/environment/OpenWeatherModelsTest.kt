package com.example.healthcollector.environment

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OpenWeatherModelsTest {
    @Test
    fun parsesCurrentWeather() {
        val result = OpenWeatherParsers.parseCurrentWeather("""
            {"main":{"temp":23.4,"humidity":61}}
        """.trimIndent())

        assertEquals(23.4, result.temperature!!, 0.001)
        assertEquals(61.0, result.humidity!!, 0.001)
    }

    @Test
    fun parsesAirPollution() {
        val result = OpenWeatherParsers.parseAirPollution("""
            {"list":[{"components":{"pm10":42.2,"pm2_5":18.7,"o3":55.0,"no2":22.0,"co":300.0,"so2":7.0}}]}
        """.trimIndent())

        assertEquals(42.2, result.pm10!!, 0.001)
        assertEquals(18.7, result.pm25!!, 0.001)
        assertEquals(55.0, result.o3!!, 0.001)
        assertEquals(22.0, result.no2!!, 0.001)
        assertEquals(300.0, result.co!!, 0.001)
        assertEquals(7.0, result.so2!!, 0.001)
    }

    @Test
    fun handlesMissingValues() {
        val weather = OpenWeatherParsers.parseCurrentWeather("{}")
        val air = OpenWeatherParsers.parseAirPollution("{\"list\":[]}")

        assertNull(weather.temperature)
        assertNull(weather.humidity)
        assertNull(air.pm10)
    }

    @Test
    fun mapsPollutantGrades() {
        assertEquals(1, PollutantGrades.pm10(30))
        assertEquals(2, PollutantGrades.pm10(80))
        assertEquals(3, PollutantGrades.pm10(150))
        assertEquals(4, PollutantGrades.pm10(151))
        assertEquals(19, 18.7.roundedInt())
    }
}
