package com.ridgecast.weather.sync

import android.util.Log
import com.ridgecast.weather.data.location.LocationManager
import com.ridgecast.weather.model.City
import com.ridgecast.weather.model.WeatherResponse
import com.ridgecast.weather.repository.CityRepository
import com.ridgecast.weather.repository.WeatherRepository
import com.ridgecast.weather.util.FileLogger
import com.ridgecast.weather.widget.WidgetRefreshCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import retrofit2.HttpException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * WeatherSyncManager — 唯一的数据生产者。
 *
 * 只有它可以：联网、刷新、同步、限流、合并请求、写数据库。
 * 其他模块（ViewModel / Widget / Notification）都不直接请求 API。
 *
 * 定位策略（简化版）：
 * - 一旦成功定位过一次，经纬度与地名即持久记住（LocationManager + Room current_location）；
 * - 除用户手动下拉刷新首屏（[refreshCurrentLocationManual]）外，冷启动、切回前台、切城市、
 *   小组件与后台通知一律直接使用已记住的坐标拉取天气，绝不触发定位；
 * - 仅当从未有过任何已记住坐标且调用方显式允许（[allowInitialLocation] = true，即首次冷启动）时，
 *   才执行一次初始定位以建立首屏位置。
 *
 * Flow: WeatherSyncManager → WeatherRepository → Room → Flow → UI
 */
@Singleton
class WeatherSyncManager @Inject constructor(
    private val repository: WeatherRepository,
    private val cityRepository: CityRepository,
    private val locationManager: LocationManager,
    private val widgetRefreshCoordinator: WidgetRefreshCoordinator
) {

    companion object {
        private const val TAG = "WeatherSyncMgr"
        const val CURRENT_LOCATION_ID = "current_location"
        private const val LOCATING_NAME = "定位中..."
        private const val UNKNOWN_LOCATION = "未知位置"
        private const val MAX_RETRIES = 2
        /** 永久性 HTTP 错误：重试无意义，直接短路以避免浪费请求额度。 */
        private val PERMANENT_ERROR_CODES = setOf(401, 403, 429)
        private const val WEATHER_FETCH_ATTEMPT_TIMEOUT_MS = 12_000L
        private const val WEATHER_FETCH_TOTAL_TIMEOUT_MS = 40_000L
        private const val MANUAL_WEATHER_FETCH_TOTAL_TIMEOUT_MS = 15_000L
        const val MANUAL_LOCATION_TIMEOUT_MS = 5_000L
        const val MANUAL_REFRESH_TOTAL_TIMEOUT_MS = 22_000L
        private const val INITIAL_LOCATION_TIMEOUT_MS = 5_000L
        private const val WIDGET_WEATHER_FETCH_MAX_RETRIES = 0
        private const val WIDGET_WEATHER_FETCH_ATTEMPT_TIMEOUT_MS = 6_000L
        private const val WIDGET_WEATHER_FETCH_TOTAL_TIMEOUT_MS = 7_000L
    }

    private data class FetchOptions(
        val maxRetries: Int,
        val attemptTimeoutMillis: Long,
        val totalTimeoutMillis: Long,
        val retryDelayMillis: Long = 1_000L
    )

    private data class FetchRecord(
        val timeMillis: Long,
        val longitude: Double,
        val latitude: Double
    )

    private data class ResolvedLocation(
        val cityId: String,
        val name: String,
        val longitude: Double,
        val latitude: Double
    )

    private val defaultFetchOptions = FetchOptions(
        maxRetries = MAX_RETRIES,
        attemptTimeoutMillis = WEATHER_FETCH_ATTEMPT_TIMEOUT_MS,
        totalTimeoutMillis = WEATHER_FETCH_TOTAL_TIMEOUT_MS
    )

    private val manualFetchOptions = FetchOptions(
        maxRetries = 1,
        attemptTimeoutMillis = 10_000L,
        totalTimeoutMillis = MANUAL_WEATHER_FETCH_TOTAL_TIMEOUT_MS
    )

    private val widgetFetchOptions = FetchOptions(
        maxRetries = WIDGET_WEATHER_FETCH_MAX_RETRIES,
        attemptTimeoutMillis = WIDGET_WEATHER_FETCH_ATTEMPT_TIMEOUT_MS,
        totalTimeoutMillis = WIDGET_WEATHER_FETCH_TOTAL_TIMEOUT_MS
    )

    private val lastFetchRecordsByCityId = ConcurrentHashMap<String, FetchRecord>()

    /** 最近一次「尝试」取数的时间（无论成功失败），用于覆盖慢请求/失败请求的去重窗口。 */
    private val lastAttemptByCityId = ConcurrentHashMap<String, FetchRecord>()
    private val locationMutex = Mutex()
    private val cityMutexes = ConcurrentHashMap<String, Mutex>()
    private fun getMutexForCity(cityId: String) = cityMutexes.computeIfAbsent(cityId) { Mutex() }

    private fun locI(message: String) = FileLogger.locI(TAG, message)
    private fun locW(message: String) = FileLogger.locW(TAG, message)
    private fun locE(message: String) = FileLogger.locE(TAG, message)
    private fun weatherI(message: String) = FileLogger.weatherI(TAG, message)
    private fun weatherW(message: String) = FileLogger.weatherW(TAG, message)
    private fun weatherE(message: String) = FileLogger.weatherE(TAG, message)
    private fun monotonicMillis(): Long = System.nanoTime() / 1_000_000L
    private fun elapsedSince(startMs: Long): Long = monotonicMillis() - startMs

    // ============ Public API ============

    /**
     * 为指定城市刷新天气（已知坐标，绝不触发定位）。
     * 包含：限流检查 → 网络请求（含重试）→ 写入 Room。
     */
    suspend fun refreshWeather(
        cityId: String,
        longitude: Double,
        latitude: Double
    ): SyncResult = withContext(Dispatchers.IO) {
        if (cityId == CURRENT_LOCATION_ID && LocationManager.isDefaultCoordinate(longitude, latitude)) {
            return@withContext refreshCurrentLocationWeather(allowInitialLocation = false)
        }
        if (isRecentlyFetched(cityId)) {
            Log.i(TAG, "refreshWeather: $cityId 限流，跳过")
            return@withContext SyncResult.RateLimited
        }
        doRefreshWeather(cityId, longitude, latitude)
    }

    /**
     * 刷新首屏（当前定位城市）天气。
     *
     * 核心规则：
     * 1. 若已记住经纬度（SharedPreferences 缓存或 Room 非默认坐标），直接用该坐标拉取天气，**绝不触发定位**；
     * 2. 仅当从未定位成功过且 [allowInitialLocation] 为 true（首次冷启动）时，执行一次初始定位并记住坐标；
     * 3. 其他情况下（onResume、城市切换、小组件、通知）无已记住坐标时直接返回 [SyncResult.LocationFailed]，不偷偷定位。
     */
    suspend fun refreshCurrentLocationWeather(
        allowInitialLocation: Boolean = false,
        force: Boolean = false,
        forWidget: Boolean = false,
        onLocating: (() -> Unit)? = null,
        onFetchingWeather: (() -> Unit)? = null
    ): SyncResult = withContext(Dispatchers.IO) {
        val options = if (forWidget) widgetFetchOptions else defaultFetchOptions

        if (forWidget && !force && isFreshEnough(CURRENT_LOCATION_ID)) {
            val cached = repository.getWeatherFromCache(CURRENT_LOCATION_ID)
            locI("widget_refresh_fresh_skip: hasCache=${cached != null}")
            return@withContext if (cached != null) SyncResult.Success(cached) else SyncResult.RateLimited
        }

        // 1. 优先复用已记住的经纬度（零定位开销）
        val remembered = resolveRememberedLocation(syncToRoom = !forWidget)
        if (remembered != null) {
            locI("use_remembered_location: forWidget=$forWidget, name=${remembered.name}, lon=${remembered.longitude}, lat=${remembered.latitude}")
            onFetchingWeather?.invoke()
            return@withContext doRefreshWeather(
                cityId = remembered.cityId,
                longitude = remembered.longitude,
                latitude = remembered.latitude,
                fetchOptions = options
            )
        }

        // 2. 从未成功定位过：仅在首次引导冷启动（allowInitialLocation = true）时执行一次初始定位
        if (!allowInitialLocation) {
            locW("no_remembered_location_and_locate_disallowed: forWidget=$forWidget")
            return@withContext SyncResult.LocationFailed
        }

        locationMutex.withLock {
            // 获锁后复查，避免并发冷启动重复触发初始定位
            val rememberedAfterLock = resolveRememberedLocation(syncToRoom = !forWidget)
            if (rememberedAfterLock != null) {
                onFetchingWeather?.invoke()
                return@withLock doRefreshWeather(
                    cityId = rememberedAfterLock.cityId,
                    longitude = rememberedAfterLock.longitude,
                    latitude = rememberedAfterLock.latitude,
                    fetchOptions = options
                )
            }

            if (!locationManager.hasLocationPermission()) {
                locW("initial_locate_no_permission")
                return@withLock SyncResult.LocationFailed
            }

            onLocating?.invoke()
            val startMs = monotonicMillis()
            val location = locationManager.requestBestLocation(
                highAccuracy = false,
                totalTimeoutMillis = INITIAL_LOCATION_TIMEOUT_MS
            )
            if (location == null) {
                locW("initial_locate_failed: elapsed=${elapsedSince(startMs)}ms")
                return@withLock SyncResult.LocationFailed
            }

            val savedCity = persistLocatedCity(location)
            locI("initial_locate_success: elapsed=${elapsedSince(startMs)}ms, name=${savedCity.name}, lon=${savedCity.longitude}, lat=${savedCity.latitude}")
            onFetchingWeather?.invoke()
            doRefreshWeather(
                cityId = savedCity.id,
                longitude = savedCity.longitude,
                latitude = savedCity.latitude,
                fetchOptions = options
            )
        }
    }

    /**
     * 下拉手动刷新专用的定位 + 天气刷新入口（**唯一的主动重定位入口**）。
     *
     * 1. 受外层 [totalTimeoutMs] 总超时保护，杜绝无限等待；
     * 2. 触发一次实时定位（[locationTimeoutMs]）→ 成功则更新记住的经纬度与城市名并用新坐标刷新天气；
     * 3. 定位信号不佳（超时/失败/无权限）→ 标记 [ManualRefreshResult.PoorSignal]，降级使用已记住坐标刷新天气。
     */
    suspend fun refreshCurrentLocationManual(
        locationTimeoutMs: Long = MANUAL_LOCATION_TIMEOUT_MS,
        totalTimeoutMs: Long = MANUAL_REFRESH_TOTAL_TIMEOUT_MS,
        onFetchingWeather: (() -> Unit)? = null
    ): ManualRefreshResult = withContext(Dispatchers.IO) {
        val outerStartMs = monotonicMillis()
        val result = withTimeoutOrNull(totalTimeoutMs) {
            val waitStartMs = monotonicMillis()
            locI("manual_refresh_location_wait_start")
            locationMutex.withLock {
                val startMs = monotonicMillis()
                locI("manual_refresh_location_acquired: wait=${elapsedSince(waitStartMs)}ms")

                val hasLocationPermission = locationManager.hasLocationPermission()
                val location = if (!hasLocationPermission) {
                    locW("manual_refresh_no_permission")
                    null
                } else {
                    locationManager.requestBestLocation(
                        highAccuracy = true,
                        totalTimeoutMillis = locationTimeoutMs
                    )
                }

                if (location != null) {
                    val currentCity = persistLocatedCity(location)
                    locI("manual_refresh_location_success: elapsed=${elapsedSince(startMs)}ms, lon=${currentCity.longitude}, lat=${currentCity.latitude}, accuracy=${location.accuracy}m, name=${currentCity.name}")

                    onFetchingWeather?.invoke()
                    val weatherResult = doRefreshWeather(
                        cityId = currentCity.id,
                        longitude = currentCity.longitude,
                        latitude = currentCity.latitude,
                        fetchOptions = manualFetchOptions
                    )
                    return@withLock when (weatherResult) {
                        is SyncResult.Success -> ManualRefreshResult.Success(weatherResult.weather, currentCity.name)
                        is SyncResult.Error -> ManualRefreshResult.Error(weatherResult.message)
                        is SyncResult.RateLimited -> {
                            val cached = repository.getWeatherFromCache(currentCity.id)
                            if (cached != null) ManualRefreshResult.Success(cached, currentCity.name)
                            else ManualRefreshResult.Error("操作过于频繁，请稍后再试")
                        }
                        is SyncResult.LocationFailed -> ManualRefreshResult.PoorSignal(repository.getWeatherFromCache(currentCity.id))
                    }
                }

                // 定位信号不佳 / 失败 / 超时：降级使用已记住坐标更新天气
                locW("manual_refresh_location_poor_signal: elapsed=${elapsedSince(startMs)}ms")
                val remembered = resolveRememberedLocation(syncToRoom = true)
                val weather = if (remembered != null) {
                    onFetchingWeather?.invoke()
                    val fetchResult = doRefreshWeather(
                        cityId = remembered.cityId,
                        longitude = remembered.longitude,
                        latitude = remembered.latitude,
                        fetchOptions = manualFetchOptions
                    )
                    fetchResult.getOrNull() ?: repository.getWeatherFromCache(remembered.cityId)
                } else {
                    null
                }

                ManualRefreshResult.PoorSignal(weather)
            }
        }

        if (result == null) {
            locW("manual_refresh_total_timeout: elapsed=${elapsedSince(outerStartMs)}ms, limit=${totalTimeoutMs}ms")
            ManualRefreshResult.Error("更新超时，请稍后重试")
        } else {
            result
        }
    }

    /**
     * 检查指定城市是否最近已刷新过（用于 UI 层判断）。
     */
    fun isRecentlyFetched(cityId: String?): Boolean {
        if (cityId == null) return false
        val lastFetch = lastFetchRecordsByCityId[cityId] ?: return false
        return RefreshPolicy.isCityRateLimited(System.currentTimeMillis(), lastFetch.timeMillis)
    }

    suspend fun isFreshEnough(cityId: String?): Boolean = withContext(Dispatchers.IO) {
        if (cityId == null) return@withContext false
        if (isRecentlyFetched(cityId)) return@withContext true
        !repository.isCacheStale(cityId, RefreshPolicy.CITY_RATE_LIMIT_MS)
    }

    // ============ Internal Helpers ============

    /**
     * 直接执行天气请求。调用方负责判断是否需要限流。
     */
    private suspend fun doRefreshWeather(
        cityId: String,
        longitude: Double,
        latitude: Double,
        fetchOptions: FetchOptions = defaultFetchOptions
    ): SyncResult {
        val mutex = getMutexForCity(cityId)
        val waitStartMs = monotonicMillis()
        locI("city_mutex_wait_start: cityId=$cityId, lon=$longitude, lat=$latitude")
        return mutex.withLock {
            locI("city_mutex_acquired: cityId=$cityId, wait=${elapsedSince(waitStartMs)}ms")
            val startMs = monotonicMillis()
            // 获锁后进行二次检查：防止排队等待期间前一个请求已完成或仍在预算内。
            val lastFetch = lastFetchRecordsByCityId[cityId]
            val lastAttempt = lastAttemptByCityId[cityId]
            val dedupeNow = System.currentTimeMillis()
            val recentSuccess = lastFetch != null &&
                isSameCoordinate(lastFetch, longitude, latitude) &&
                RefreshPolicy.isSameCoordinateDedupeWindow(dedupeNow, lastFetch.timeMillis)
            val recentAttempt = lastAttempt != null &&
                isSameCoordinate(lastAttempt, longitude, latitude) &&
                (dedupeNow - lastAttempt.timeMillis) < fetchOptions.totalTimeoutMillis
            if (recentSuccess || recentAttempt) {
                val cached = repository.getWeatherFromCache(cityId)
                locI("city_refresh_deduped_after_wait: cityId=$cityId, elapsed=${elapsedSince(startMs)}ms, hasCache=${cached != null}")
                if (cached != null) return@withLock SyncResult.Success(cached)
            }
            lastAttemptByCityId[cityId] = FetchRecord(
                timeMillis = System.currentTimeMillis(),
                longitude = longitude,
                latitude = latitude
            )
            FileLogger.i(TAG, "doRefreshWeather: cityId=$cityId, lon=$longitude, lat=$latitude")
            locI("weather_fetch_start: cityId=$cityId, lon=$longitude, lat=$latitude")
            weatherI("weather_fetch_start: cityId=$cityId, lon=$longitude, lat=$latitude")
            val fetchStartMs = monotonicMillis()
            val result = fetchWithRetry(longitude, latitude, fetchOptions)
            locI("weather_fetch_done: cityId=$cityId, elapsed=${elapsedSince(fetchStartMs)}ms, success=${result.isSuccess}")
            weatherI("weather_fetch_done: cityId=$cityId, elapsed=${elapsedSince(fetchStartMs)}ms, success=${result.isSuccess}")
            result.fold(
                onSuccess = { response ->
                    markFetched(cityId, longitude, latitude)
                    val saveStartMs = monotonicMillis()
                    repository.saveWeatherToCache(cityId, response)
                    widgetRefreshCoordinator.refreshPrimaryWidgets(cityId, response)
                    locI("weather_cache_saved: cityId=$cityId, elapsed=${elapsedSince(saveStartMs)}ms, total=${elapsedSince(startMs)}ms")
                    weatherI("weather_cache_saved: cityId=$cityId, elapsed=${elapsedSince(saveStartMs)}ms, total=${elapsedSince(startMs)}ms")
                    SyncResult.Success(response)
                },
                onFailure = { e ->
                    val mapped = mapError(e)
                    FileLogger.e(TAG, "doRefreshWeather: 网络请求失败 - $mapped")
                    locE("weather_fetch_failed: cityId=$cityId, total=${elapsedSince(startMs)}ms, error=$mapped")
                    weatherE("weather_fetch_failed: cityId=$cityId, total=${elapsedSince(startMs)}ms, error=$mapped")
                    SyncResult.Error(mapped)
                }
            )
        }
    }

    /**
     * 解析已记住的当前位置（不触发任何定位）。
     * 优先读 SharedPreferences 持久化缓存；若缺失但 Room 中已有非默认坐标，同步回缓存并复用。
     */
    private suspend fun resolveRememberedLocation(syncToRoom: Boolean): ResolvedLocation? {
        val cachedLoc = locationManager.getCachedLocation()
        if (cachedLoc != null) {
            val cityId = if (syncToRoom) {
                upsertCurrentLocationCity(cachedLoc.name, cachedLoc.longitude, cachedLoc.latitude).id
            } else {
                cityRepository.getCurrentLocationCity()?.id ?: CURRENT_LOCATION_ID
            }
            return ResolvedLocation(
                cityId = cityId,
                name = cachedLoc.name,
                longitude = cachedLoc.longitude,
                latitude = cachedLoc.latitude
            )
        }

        val savedCity = cityRepository.getCurrentLocationCity()
        if (savedCity != null && !savedCity.isUnresolvedCurrentLocation()) {
            locationManager.saveCachedLocation(
                name = savedCity.name,
                longitude = savedCity.longitude,
                latitude = savedCity.latitude
            )
            return ResolvedLocation(
                cityId = savedCity.id,
                name = savedCity.name,
                longitude = savedCity.longitude,
                latitude = savedCity.latitude
            )
        }

        return null
    }

    private suspend fun persistLocatedCity(location: LocationManager.CachedLocation): City {
        val lon = location.longitude
        val lat = location.latitude
        val locationName = location.name
        val resolvedName = if (locationName == UNKNOWN_LOCATION || locationName.isBlank()) {
            var oldName = locationManager.getCachedLocation()?.name
                ?: cityRepository.getCurrentLocationCity()?.name
                ?: "当前位置"
            if (oldName == LOCATING_NAME || oldName.isBlank()) {
                oldName = "当前位置"
            }
            locationManager.saveCachedLocation(oldName, lon, lat, location.time, location.accuracy, isReliableName = true)
            oldName
        } else {
            locationManager.saveCachedLocation(locationName, lon, lat, location.time, location.accuracy, location.isReliableName)
            locationManager.getCachedLocation()?.name ?: locationName
        }
        return upsertCurrentLocationCity(resolvedName, lon, lat)
    }

    private fun markFetched(cityId: String, longitude: Double, latitude: Double) {
        lastFetchRecordsByCityId[cityId] = FetchRecord(
            timeMillis = System.currentTimeMillis(),
            longitude = longitude,
            latitude = latitude
        )
    }

    private suspend fun upsertCurrentLocationCity(name: String, lon: Double, lat: Double): City {
        val currentCity = cityRepository.getCurrentLocationCity()
        if (currentCity != null) {
            if (currentCity.name == name && currentCity.longitude == lon && currentCity.latitude == lat) {
                return currentCity
            }
            val updated = currentCity.copy(name = name, longitude = lon, latitude = lat)
            cityRepository.updateCity(updated)
            return updated
        }

        val city = City(
            id = CURRENT_LOCATION_ID,
            name = name,
            longitude = lon,
            latitude = lat,
            isCurrentLocation = true
        )
        val cities = cityRepository.getCities()
            .filterNot { it.id == CURRENT_LOCATION_ID || it.isCurrentLocation }
        cityRepository.saveCities(listOf(city) + cities)
        return city
    }

    private suspend fun fetchWithRetry(
        lon: Double,
        lat: Double,
        options: FetchOptions
    ): Result<WeatherResponse> {
        val fetchStartMs = monotonicMillis()
        var lastException: Exception? = null
        val timedResult = withTimeoutOrNull(options.totalTimeoutMillis) {
            repeat(options.maxRetries + 1) { attempt ->
                val remainingBeforeDelay = options.totalTimeoutMillis - elapsedSince(fetchStartMs)
                if (remainingBeforeDelay <= 0L) {
                    return@withTimeoutOrNull Result.failure(lastException ?: Exception("weather_fetch_timeout"))
                }

                if (attempt > 0) {
                    val delayMillis = options.retryDelayMillis * attempt
                    if (remainingBeforeDelay <= delayMillis + 300L) {
                        return@withTimeoutOrNull Result.failure(lastException ?: Exception("weather_fetch_timeout"))
                    }
                    delay(delayMillis)
                }

                val remainingForAttempt = options.totalTimeoutMillis - elapsedSince(fetchStartMs)
                if (remainingForAttempt <= 0L) {
                    return@withTimeoutOrNull Result.failure(lastException ?: Exception("weather_fetch_timeout"))
                }

                val attemptStartMs = monotonicMillis()
                weatherI("weather_fetch_attempt_start: attempt=${attempt + 1}/${options.maxRetries + 1}, lon=$lon, lat=$lat")
                val attemptTimeoutMillis = minOf(options.attemptTimeoutMillis, remainingForAttempt)
                val result = withTimeoutOrNull(attemptTimeoutMillis) {
                    repository.getWeather(lon, lat, includeYesterday = true)
                } ?: Result.failure(Exception("weather_fetch_timeout"))
                result.fold(
                    onSuccess = { response ->
                        val hourly = response.result?.hourly
                        if (hourly == null || hourly.temperature.isNullOrEmpty()) {
                            lastException = Exception("empty_hourly")
                            weatherW("weather_fetch_attempt_empty_hourly: attempt=${attempt + 1}, elapsed=${elapsedSince(attemptStartMs)}ms")
                        } else {
                            weatherI("weather_fetch_attempt_success: attempt=${attempt + 1}, elapsed=${elapsedSince(attemptStartMs)}ms")
                            return@withTimeoutOrNull Result.success(response)
                        }
                    },
                    onFailure = { e ->
                        lastException = e as? Exception ?: Exception(e)
                        weatherW("weather_fetch_attempt_failed: attempt=${attempt + 1}, elapsed=${elapsedSince(attemptStartMs)}ms, error=${mapError(e)}")
                        if (e is HttpException && e.code() in PERMANENT_ERROR_CODES) {
                            weatherW("weather_fetch_permanent_error_no_retry: code=${e.code()}, attempt=${attempt + 1}")
                            return@withTimeoutOrNull Result.failure(e)
                        }
                    }
                )
            }
            Result.failure(lastException ?: Exception("未知错误"))
        }
        return timedResult ?: Result.failure(Exception("weather_fetch_timeout"))
    }

    private fun mapError(e: Throwable): String = when {
        e is HttpException && e.code() == 429 -> "天气服务繁忙，请稍后再试"
        e is HttpException -> "网络请求失败，请检查网络连接"
        e.message?.contains("timeout", true) == true -> "网络连接超时，请检查网络"
        e.message?.contains("resolve", true) == true -> "无法连接到服务器，请检查网络"
        else -> "获取天气数据失败，请稍后重试"
    }

    private fun City.isUnresolvedCurrentLocation(): Boolean {
        return isCurrentLocation && LocationManager.isDefaultCoordinate(longitude, latitude)
    }

    private fun isSameCoordinate(record: FetchRecord, longitude: Double, latitude: Double): Boolean {
        return locationManager.distanceBetween(
            record.latitude,
            record.longitude,
            latitude,
            longitude
        ) < 200f
    }
}

/**
 * 天气同步结果。
 */
sealed class SyncResult {
    data class Success(val weather: WeatherResponse) : SyncResult()
    data class Error(val message: String) : SyncResult()
    data object RateLimited : SyncResult()
    data object LocationFailed : SyncResult()

    inline fun <T> fold(
        onSuccess: (WeatherResponse) -> T,
        onFailure: (Throwable) -> T
    ): T = when (this) {
        is Success -> onSuccess(weather)
        is Error -> onFailure(Exception(message))
        is RateLimited -> onFailure(Exception("操作过于频繁，请稍后再试"))
        is LocationFailed -> onFailure(Exception("无法获取定位，请下拉刷新重试"))
    }

    inline fun onSuccess(action: (WeatherResponse) -> Unit): SyncResult {
        if (this is Success) action(weather)
        return this
    }

    inline fun onFailure(action: (Throwable) -> Unit): SyncResult {
        if (this is Error) action(Exception(message))
        else if (this is RateLimited) action(Exception("操作过于频繁，请稍后再试"))
        else if (this is LocationFailed) action(Exception("无法获取定位，请下拉刷新重试"))
        return this
    }

    fun getOrNull(): WeatherResponse? = (this as? Success)?.weather
}

/**
 * 下拉手动刷新结果。
 */
sealed class ManualRefreshResult {
    data class Success(val weather: WeatherResponse, val locationName: String) : ManualRefreshResult()
    data class PoorSignal(val weather: WeatherResponse?) : ManualRefreshResult()
    data class Error(val message: String) : ManualRefreshResult()
}
