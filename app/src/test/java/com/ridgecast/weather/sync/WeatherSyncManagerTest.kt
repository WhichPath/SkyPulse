package com.ridgecast.weather.sync

import com.ridgecast.weather.data.location.LocationManager
import com.ridgecast.weather.model.City
import com.ridgecast.weather.model.HourlyForecast
import com.ridgecast.weather.model.HourlyValue
import com.ridgecast.weather.model.WeatherResponse
import com.ridgecast.weather.model.WeatherResult
import com.ridgecast.weather.repository.CityRepository
import com.ridgecast.weather.repository.WeatherRepository
import com.ridgecast.weather.widget.WidgetRefreshCoordinator
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

class WeatherSyncManagerTest {

    private lateinit var repository: WeatherRepository
    private lateinit var cityRepository: CityRepository
    private lateinit var locationManager: LocationManager
    private lateinit var widgetRefreshCoordinator: WidgetRefreshCoordinator
    private lateinit var syncManager: WeatherSyncManager

    private val validWeather = WeatherResponse(
        status = "ok",
        result = WeatherResult(
            hourly = HourlyForecast(
                temperature = listOf(HourlyValue(datetime = "2026-11-24T14:00+08:00", value = 18.0))
            )
        )
    )

    @Before
    fun setUp() {
        repository = mockk(relaxed = true)
        cityRepository = mockk(relaxed = true)
        locationManager = mockk(relaxed = true)
        widgetRefreshCoordinator = mockk(relaxed = true)
        every { locationManager.distanceBetween(any(), any(), any(), any()) } returns 0f
        coEvery { repository.saveWeatherToCache(any(), any()) } just runs
        syncManager = WeatherSyncManager(repository, cityRepository, locationManager, widgetRefreshCoordinator)
    }

    @Test
    fun `refreshCurrentLocationWeather uses remembered cache and never triggers location`() = runTest {
        val cached = LocationManager.CachedLocation(
            latitude = 31.2304,
            longitude = 121.4737,
            name = "上海市黄浦区"
        )
        val existingCity = City(
            id = WeatherSyncManager.CURRENT_LOCATION_ID,
            name = "上海市黄浦区",
            longitude = 121.4737,
            latitude = 31.2304,
            isCurrentLocation = true
        )
        every { locationManager.getCachedLocation() } returns cached
        coEvery { cityRepository.getCurrentLocationCity() } returns existingCity
        coEvery { repository.getWeather(121.4737, 31.2304, true) } returns Result.success(validWeather)

        val result = syncManager.refreshCurrentLocationWeather(allowInitialLocation = true)

        assertTrue(result is SyncResult.Success)
        coVerify(exactly = 0) { locationManager.requestBestLocation(any(), any()) }
        coVerify(exactly = 1) { repository.getWeather(121.4737, 31.2304, true) }
    }

    @Test
    fun `refreshCurrentLocationWeather reuses Room city coordinates when prefs cache is empty`() = runTest {
        val savedCity = City(
            id = WeatherSyncManager.CURRENT_LOCATION_ID,
            name = "杭州市西湖区",
            longitude = 120.1551,
            latitude = 30.2741,
            isCurrentLocation = true
        )
        every { locationManager.getCachedLocation() } returns null
        coEvery { cityRepository.getCurrentLocationCity() } returns savedCity
        coEvery { repository.getWeather(120.1551, 30.2741, true) } returns Result.success(validWeather)

        val result = syncManager.refreshCurrentLocationWeather(allowInitialLocation = true)

        assertTrue(result is SyncResult.Success)
        coVerify(exactly = 0) { locationManager.requestBestLocation(any(), any()) }
        coVerify(exactly = 1) { repository.getWeather(120.1551, 30.2741, true) }
    }

    @Test
    fun `refreshCurrentLocationWeather never locates when allowInitialLocation is false`() = runTest {
        every { locationManager.getCachedLocation() } returns null
        coEvery { cityRepository.getCurrentLocationCity() } returns null

        val result = syncManager.refreshCurrentLocationWeather(allowInitialLocation = false)

        assertEquals(SyncResult.LocationFailed, result)
        coVerify(exactly = 0) { locationManager.requestBestLocation(any(), any()) }
    }

    @Test
    fun `refreshCurrentLocationWeather locates once on first cold start when no location remembered`() = runTest {
        val freshFix = LocationManager.CachedLocation(
            latitude = 22.5431,
            longitude = 114.0579,
            name = "深圳市福田区"
        )
        every { locationManager.getCachedLocation() } returnsMany listOf(null, null, freshFix)
        every { locationManager.hasLocationPermission() } returns true
        coEvery { cityRepository.getCurrentLocationCity() } returns null
        coEvery { cityRepository.getCities() } returns emptyList()
        coEvery { locationManager.requestBestLocation(any(), any()) } returns freshFix
        coEvery { repository.getWeather(114.0579, 22.5431, true) } returns Result.success(validWeather)

        val result = syncManager.refreshCurrentLocationWeather(allowInitialLocation = true)

        assertTrue(result is SyncResult.Success)
        coVerify(exactly = 1) { locationManager.requestBestLocation(highAccuracy = false, totalTimeoutMillis = any()) }
        coVerify(exactly = 1) { repository.getWeather(114.0579, 22.5431, true) }
    }

    @Test
    fun `refreshCurrentLocationManual triggers active location and updates coordinates`() = runTest {
        val newFix = LocationManager.CachedLocation(
            latitude = 30.5728,
            longitude = 104.0668,
            name = "成都市武侯区"
        )
        every { locationManager.hasLocationPermission() } returns true
        every { locationManager.getCachedLocation() } returns newFix
        coEvery { locationManager.requestBestLocation(highAccuracy = true, totalTimeoutMillis = any()) } returns newFix
        coEvery { cityRepository.getCurrentLocationCity() } returns City(
            id = WeatherSyncManager.CURRENT_LOCATION_ID,
            name = "旧城市",
            longitude = 121.4737,
            latitude = 31.2304,
            isCurrentLocation = true
        )
        coEvery { repository.getWeather(104.0668, 30.5728, true) } returns Result.success(validWeather)

        val result = syncManager.refreshCurrentLocationManual(locationTimeoutMs = 3_000L)

        assertTrue(result is ManualRefreshResult.Success)
        assertEquals("成都市武侯区", (result as ManualRefreshResult.Success).locationName)
        coVerify(exactly = 1) { locationManager.requestBestLocation(highAccuracy = true, totalTimeoutMillis = 3_000L) }
        coVerify(exactly = 1) { repository.getWeather(104.0668, 30.5728, true) }
    }

    @Test
    fun `refreshCurrentLocationManual falls back to remembered location on poor signal`() = runTest {
        val remembered = LocationManager.CachedLocation(
            latitude = 31.2304,
            longitude = 121.4737,
            name = "上海市黄浦区"
        )
        every { locationManager.hasLocationPermission() } returns true
        every { locationManager.getCachedLocation() } returns remembered
        coEvery { locationManager.requestBestLocation(any(), any()) } returns null
        coEvery { cityRepository.getCurrentLocationCity() } returns City(
            id = WeatherSyncManager.CURRENT_LOCATION_ID,
            name = "上海市黄浦区",
            longitude = 121.4737,
            latitude = 31.2304,
            isCurrentLocation = true
        )
        coEvery { repository.getWeather(121.4737, 31.2304, true) } returns Result.success(validWeather)

        val result = syncManager.refreshCurrentLocationManual()

        assertTrue(result is ManualRefreshResult.PoorSignal)
        assertEquals(validWeather, (result as ManualRefreshResult.PoorSignal).weather)
        coVerify(exactly = 1) { locationManager.requestBestLocation(any(), any()) }
        coVerify(exactly = 1) { repository.getWeather(121.4737, 31.2304, true) }
    }

    @Test
    fun `refreshWeather short-circuits permanent 401 error without retrying`() = runTest {
        val errorBody = "unauthorized".toResponseBody("text/plain".toMediaType())
        val http401 = HttpException(Response.error<Any>(401, errorBody))
        coEvery { repository.getWeather(120.0, 30.0, true) } returns Result.failure(http401)

        val result = syncManager.refreshWeather("city_1", 120.0, 30.0)

        assertTrue(result is SyncResult.Error)
        coVerify(exactly = 1) { repository.getWeather(120.0, 30.0, true) }
    }

    @Test
    fun `refreshCurrentLocationManual enforces outer total timeout`() = runTest {
        every { locationManager.hasLocationPermission() } returns true
        coEvery { locationManager.requestBestLocation(any(), any()) } coAnswers {
            delay(1_000L)
            null
        }

        val result = syncManager.refreshCurrentLocationManual(
            locationTimeoutMs = 5_000L,
            totalTimeoutMs = 100L
        )

        assertTrue(result is ManualRefreshResult.Error)
        assertTrue((result as ManualRefreshResult.Error).message.contains("超时"))
    }
}
