package com.ridgecast.weather.widget

import android.content.Context
import androidx.work.ListenableWorker
import com.ridgecast.weather.data.location.LocationManager
import com.ridgecast.weather.model.City
import com.ridgecast.weather.model.WeatherResponse
import com.ridgecast.weather.repository.CityRepository
import com.ridgecast.weather.repository.WeatherRepository
import com.ridgecast.weather.sync.RefreshManager
import com.ridgecast.weather.sync.SyncReason
import com.ridgecast.weather.sync.WeatherSyncManager
import com.ridgecast.weather.util.FileLogger
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 小组件后台刷新公共执行器。
 *
 * 收口 Small / Medium / 4x2 三个 Worker 原本近乎逐字复制的同步与渲染编排逻辑：
 * 1. 先从 Room 读取缓存立即渲染；
 * 2. 通过 RefreshManager 仅按已记住坐标刷新天气（绝不触发定位）；
 * 3. 同步完成后重新读取 Room 缓存并渲染。
 */
@Singleton
class WidgetSyncRunner @Inject constructor(
    private val repository: WeatherRepository,
    private val cityRepository: CityRepository,
    private val refreshManager: RefreshManager,
    private val locationManager: LocationManager
) {

    suspend fun run(
        context: Context,
        tag: String,
        trigger: String,
        runAttemptCount: Int,
        workerId: String,
        updateAll: (Context, WeatherResponse?, String?) -> Unit,
        updateLoading: (Context, String?) -> Unit
    ): ListenableWorker.Result {
        FileLogger.i(tag, "doWork: ★ 开始执行, trigger=$trigger, runAttemptCount=$runAttemptCount, id=$workerId")
        val startTime = System.currentTimeMillis()
        return try {
            val cities = cityRepository.getCities()
            val firstCity = cities.firstOrNull { it.isCurrentLocation } ?: cities.firstOrNull()
            FileLogger.i(tag, "doWork: 城市列表 count=${cities.size}, firstCity=${firstCity?.name}, cityId=${firstCity?.id}")

            if (firstCity != null) {
                val displayName = resolveDisplayName(firstCity)
                val cached = repository.getWeatherFromCache(firstCity.id)
                val hasResolvedLocation = canRenderWeatherFrame(firstCity)
                if (hasResolvedLocation) {
                    updateAll(context, cached, displayName)
                } else {
                    FileLogger.i(tag, "doWork: 尚未记住真实定位坐标，先渲染占位态")
                    updateLoading(context, displayName)
                }

                val reason = when (trigger) {
                    "boot" -> SyncReason.BOOT_COMPLETED
                    "onetime" -> SyncReason.WIDGET_CREATED
                    else -> SyncReason.PERIODIC
                }
                refreshManager.requestSync(reason, force = false, forWidget = true)

                val freshCity = cityRepository.getCurrentLocationCity() ?: firstCity
                val freshWeather = repository.getWeatherFromCache(freshCity.id)
                val freshName = resolveDisplayName(freshCity)
                if (canRenderWeatherFrame(freshCity)) {
                    updateAll(context, freshWeather, freshName)
                } else {
                    updateLoading(context, freshName)
                }
            } else {
                FileLogger.w(tag, "doWork: 无城市数据，渲染空状态")
                updateAll(context, null, null)
            }

            val elapsed = System.currentTimeMillis() - startTime
            FileLogger.i(tag, "doWork: ★ 执行完成, 耗时=${elapsed}ms, trigger=$trigger")
            ListenableWorker.Result.success()
        } catch (e: CancellationException) {
            FileLogger.i(tag, "doWork: 协程被取消, trigger=$trigger")
            throw e
        } catch (e: Exception) {
            val elapsed = System.currentTimeMillis() - startTime
            FileLogger.e(tag, "doWork: ★ 执行异常, 耗时=${elapsed}ms, trigger=$trigger", e)
            try {
                updateAll(context, null, null)
            } catch (e2: Exception) {
                FileLogger.e(tag, "doWork: 异常后渲染空状态也失败", e2)
            }
            ListenableWorker.Result.success()
        }
    }

    private fun resolveDisplayName(city: City): String {
        if (!city.isCurrentLocation) return city.name
        locationManager.getCachedLocation()?.name
            ?.takeIf { LocationManager.isValidLocationName(it) }
            ?.let { return it }
        if (LocationManager.isValidLocationName(city.name)) {
            return city.name
        }
        return "当前位置"
    }

    private fun canRenderWeatherFrame(city: City): Boolean {
        if (!city.isCurrentLocation) return true
        if (city.id != WeatherSyncManager.CURRENT_LOCATION_ID) return true
        if (!LocationManager.isDefaultCoordinate(city.longitude, city.latitude)) return true
        val cachedLocation = locationManager.getCachedLocation() ?: return false
        return !LocationManager.isDefaultCoordinate(cachedLocation.longitude, cachedLocation.latitude)
    }
}
