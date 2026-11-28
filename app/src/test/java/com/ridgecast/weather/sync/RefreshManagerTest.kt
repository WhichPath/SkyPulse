package com.ridgecast.weather.sync

import com.ridgecast.weather.model.City
import com.ridgecast.weather.model.WeatherResponse
import com.ridgecast.weather.repository.CityRepository
import com.ridgecast.weather.repository.WeatherRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class RefreshManagerTest {

    private lateinit var syncManager: WeatherSyncManager
    private lateinit var cityRepository: CityRepository
    private lateinit var weatherRepository: WeatherRepository
    private lateinit var refreshManager: RefreshManager

    private val currentCity = City(
        id = WeatherSyncManager.CURRENT_LOCATION_ID,
        name = "上海市黄浦区",
        longitude = 121.4737,
        latitude = 31.2304,
        isCurrentLocation = true
    )

    @Before
    fun setUp() {
        syncManager = mockk()
        cityRepository = mockk()
        weatherRepository = mockk()
        refreshManager = RefreshManager(syncManager, cityRepository, weatherRepository)
    }

    @Test
    fun `requestSync refreshes current location weather with allowInitialLocation false`() = runTest {
        coEvery { cityRepository.getCurrentLocationCity() } returns currentCity
        coEvery { weatherRepository.isCacheStale(currentCity.id, RefreshPolicy.WEATHER_TTL_MS) } returns true
        coEvery {
            syncManager.refreshCurrentLocationWeather(
                allowInitialLocation = false,
                force = false,
                forWidget = true
            )
        } returns SyncResult.Success(WeatherResponse(status = "ok"))

        val result = refreshManager.requestSync(SyncReason.PERIODIC, force = false, forWidget = true)

        assertTrue(result is SyncResult.Success)
        coVerify(exactly = 1) {
            syncManager.refreshCurrentLocationWeather(
                allowInitialLocation = false,
                force = false,
                forWidget = true
            )
        }
    }

    @Test
    fun `requestSync skips network sync when cache is fresh`() = runTest {
        coEvery { cityRepository.getCurrentLocationCity() } returns currentCity
        coEvery { weatherRepository.isCacheStale(currentCity.id, RefreshPolicy.WEATHER_TTL_MS) } returns false

        val result = refreshManager.requestSync(SyncReason.PERIODIC, force = false, forWidget = false)

        assertEquals(SyncResult.RateLimited, result)
        coVerify(exactly = 0) { syncManager.refreshCurrentLocationWeather(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `requestSync refreshes manual primary city directly when no current location city exists`() = runTest {
        val manualCity = City(
            id = "city_manual",
            name = "深圳市",
            longitude = 114.0579,
            latitude = 22.5431,
            isCurrentLocation = false
        )
        coEvery { cityRepository.getCurrentLocationCity() } returns null
        coEvery { cityRepository.getCities() } returns listOf(manualCity)
        coEvery { weatherRepository.isCacheStale(manualCity.id, RefreshPolicy.WEATHER_TTL_MS) } returns true
        coEvery { syncManager.refreshWeather(manualCity.id, manualCity.longitude, manualCity.latitude) } returns
            SyncResult.Success(WeatherResponse(status = "ok"))

        val result = refreshManager.requestSync(SyncReason.PERIODIC)

        assertTrue(result is SyncResult.Success)
        coVerify(exactly = 1) { syncManager.refreshWeather(manualCity.id, manualCity.longitude, manualCity.latitude) }
    }

    @Test
    fun `requestSync rate limits subsequent non-forced sync right after success`() = runTest {
        coEvery { cityRepository.getCurrentLocationCity() } returns currentCity
        coEvery { weatherRepository.isCacheStale(currentCity.id, RefreshPolicy.WEATHER_TTL_MS) } returns true
        coEvery {
            syncManager.refreshCurrentLocationWeather(
                allowInitialLocation = false,
                force = false,
                forWidget = false
            )
        } returns SyncResult.Success(WeatherResponse(status = "ok"))

        val first = refreshManager.requestSync(SyncReason.PERIODIC)
        val second = refreshManager.requestSync(SyncReason.PERIODIC)

        assertTrue(first is SyncResult.Success)
        assertEquals(SyncResult.RateLimited, second)
        coVerify(exactly = 1) {
            syncManager.refreshCurrentLocationWeather(
                allowInitialLocation = false,
                force = false,
                forWidget = false
            )
        }
    }
}
