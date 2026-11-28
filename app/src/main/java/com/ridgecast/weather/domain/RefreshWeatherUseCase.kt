package com.ridgecast.weather.domain

import com.ridgecast.weather.sync.ManualRefreshResult
import com.ridgecast.weather.sync.SyncResult
import com.ridgecast.weather.sync.WeatherSyncManager
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 天气刷新的业务逻辑封装。
 *
 * 封装所有天气刷新场景，ViewModel 不再直接调用 SyncManager。
 */
@Singleton
class RefreshWeatherUseCase @Inject constructor(
    private val syncManager: WeatherSyncManager
) {

    /**
     * 下拉刷新专用的定位 + 天气刷新入口（唯一主动触发重定位的场景）。
     */
    suspend fun refreshCurrentLocationManual(
        locationTimeoutMs: Long = WeatherSyncManager.MANUAL_LOCATION_TIMEOUT_MS,
        onFetchingWeather: (() -> Unit)? = null
    ): ManualRefreshResult {
        return syncManager.refreshCurrentLocationManual(
            locationTimeoutMs = locationTimeoutMs,
            onFetchingWeather = onFetchingWeather
        )
    }

    /**
     * 使用已记住的当前位置坐标刷新天气。
     *
     * @param allowInitialLocation 仅首次冷启动从未成功定位时设为 true，执行一次初始定位；
     *                             一旦已记住坐标，永不触发定位。
     */
    suspend fun refreshCurrentLocationWeather(
        allowInitialLocation: Boolean = false,
        onLocating: (() -> Unit)? = null,
        onFetchingWeather: (() -> Unit)? = null
    ): SyncResult {
        return syncManager.refreshCurrentLocationWeather(
            allowInitialLocation = allowInitialLocation,
            onLocating = onLocating,
            onFetchingWeather = onFetchingWeather
        )
    }

    /**
     * 为指定手动/收藏城市刷新天气（已知坐标，不触发定位）。
     */
    suspend fun refreshCity(cityId: String, longitude: Double, latitude: Double): SyncResult {
        return syncManager.refreshWeather(cityId, longitude, latitude)
    }

    fun isRecentlyFetched(cityId: String?): Boolean {
        return syncManager.isRecentlyFetched(cityId)
    }

    suspend fun isFreshEnough(cityId: String?): Boolean {
        return syncManager.isFreshEnough(cityId)
    }
}
