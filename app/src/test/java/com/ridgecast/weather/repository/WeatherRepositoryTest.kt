package com.ridgecast.weather.repository

import com.ridgecast.weather.data.local.database.WeatherDao
import com.ridgecast.weather.data.local.database.WeatherEntity
import com.ridgecast.weather.data.remote.WeatherRemoteDataSource
import com.ridgecast.weather.model.HourlyForecast
import com.ridgecast.weather.model.HourlyValue
import com.ridgecast.weather.model.WeatherResponse
import com.ridgecast.weather.model.WeatherResult
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import com.squareup.moshi.Moshi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WeatherRepositoryTest {

    private lateinit var remoteDataSource: WeatherRemoteDataSource
    private lateinit var weatherDao: WeatherDao
    private lateinit var repository: WeatherRepository

    @Before
    fun setup() {
        remoteDataSource = mockk()
        weatherDao = mockk()
        repository = WeatherRepository(remoteDataSource, weatherDao, Moshi.Builder().build())
    }

    @Test
    fun `getWeather returns success when API returns ok status`() = runTest {
        val mockResponse = WeatherResponse(status = "ok")
        coEvery {
            remoteDataSource.getWeather(116.4074, 39.9042, false)
        } returns Result.success(mockResponse)

        val result = repository.getWeather(116.4074, 39.9042)

        assertTrue(result.isSuccess)
        assertEquals("ok", result.getOrNull()?.status)
    }

    @Test
    fun `getWeather returns failure when API returns non-ok status`() = runTest {
        val mockResponse = WeatherResponse(status = "error")
        coEvery {
            remoteDataSource.getWeather(116.4074, 39.9042, false)
        } returns Result.failure(Exception("API error: ${mockResponse.status}"))

        val result = repository.getWeather(116.4074, 39.9042)

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message?.contains("API error") == true)
    }

    @Test
    fun `getWeather returns failure when API throws exception`() = runTest {
        coEvery {
            remoteDataSource.getWeather(116.4074, 39.9042, false)
        } returns Result.failure(RuntimeException("Network error"))

        val result = repository.getWeather(116.4074, 39.9042)

        assertTrue(result.isFailure)
    }

    @Test
    fun `getWeather requests wrapper history and trims past hourly values`() = runTest {
        val mockResponse = WeatherResponse(
            status = "ok",
            server_time = 1781326800,
            tzshift = 8 * 60 * 60,
            result = WeatherResult(
                hourly = HourlyForecast(
                    temperature = listOf(
                        HourlyValue(datetime = "2026-06-12T23:00+08:00", value = 24.0),
                        HourlyValue(datetime = "2026-06-13T13:00+08:00", value = 28.0),
                        HourlyValue(datetime = "2026-06-13T14:00+08:00", value = 29.0)
                    )
                )
            )
        )
        coEvery {
            remoteDataSource.getWeather(116.4074, 39.9042, true)
        } returns Result.success(mockResponse)

        val result = repository.getWeather(116.4074, 39.9042, includeYesterday = true)

        assertTrue(result.isSuccess)
        val temperatures = result.getOrNull()?.result?.hourly?.temperature.orEmpty()
        assertEquals(2, temperatures.size)
        assertEquals("2026-06-13T13:00+08:00", temperatures.first().datetime)
        coVerify(exactly = 1) {
            remoteDataSource.getWeather(116.4074, 39.9042, true)
        }
    }

    @Test
    fun `parseWeatherEntity caches parsed response by cityId and lastUpdated`() {
        val entity = WeatherEntity(
            cityId = "city_cache_test",
            responseJson = """{"status":"ok"}""",
            lastUpdated = 1_000L
        )

        val first = repository.parseWeatherEntity(entity)
        // Corrupt JSON with same lastUpdated should still return cached parsed instance
        val cachedHit = repository.parseWeatherEntity(entity.copy(responseJson = "not-valid-json"))
        // Updated timestamp invalidates cache and re-parses
        val updated = repository.parseWeatherEntity(entity.copy(responseJson = """{"status":"updated"}""", lastUpdated = 2_000L))

        assertEquals("ok", first?.status)
        assertTrue(first === cachedHit)
        assertEquals("updated", updated?.status)
    }
}
