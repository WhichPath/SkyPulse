package com.ridgecast.weather.sync

import android.util.Log
import com.ridgecast.weather.repository.CityRepository
import com.ridgecast.weather.repository.WeatherRepository
import com.ridgecast.weather.util.FileLogger
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 统一后台刷新入口（Widget、Notification、开机广播等）。
 *
 * 只使用已记住的坐标或首座已保存城市拉取天气，绝不触发定位。
 * RefreshManager 不直接联网，委托 WeatherSyncManager 执行。
 */
@Singleton
class RefreshManager @Inject constructor(
    private val syncManager: WeatherSyncManager,
    private val cityRepository: CityRepository,
    private val weatherRepository: WeatherRepository,
) {

    companion object {
        private const val TAG = "RefreshManager"
    }

    /** 同步执行锁：确保同一时间只有一个同步任务 */
    private val syncMutex = Mutex()

    /** 上次成功同步的时间戳 */
    @Volatile
    private var lastSyncTime: Long = 0L

    /** 当前是否正在同步 */
    @Volatile
    var isSyncing: Boolean = false
        private set

    /**
     * 统一刷新请求（仅刷新天气，不触发定位）。
     *
     * @param reason 触发来源
     * @param force 是否跳过限流与缓存新鲜度检查
     * @param forWidget 是否使用小组件短超时网络预算
     */
    suspend fun requestSync(reason: SyncReason, force: Boolean = false, forWidget: Boolean = false): SyncResult {
        FileLogger.i(TAG, "requestSync($reason): ★ 请求开始, force=$force, forWidget=$forWidget, isSyncing=$isSyncing")
        val startTime = System.currentTimeMillis()

        if (isSyncing && !force) {
            FileLogger.i(TAG, "requestSync($reason): [检查1] 已有同步任务在执行，跳过")
            return SyncResult.RateLimited
        }

        return syncMutex.withLock {
            if (isSyncing && !force) {
                FileLogger.i(TAG, "requestSync($reason): [检查1b] 锁内复查：已有同步任务在执行，跳过")
                return@withLock SyncResult.RateLimited
            }

            if (!force) {
                val now = System.currentTimeMillis()
                val elapsed = now - lastSyncTime
                if (RefreshPolicy.isGlobalRateLimited(now, lastSyncTime, force)) {
                    FileLogger.i(TAG, "requestSync($reason): [检查2] 距上次同步仅 ${elapsed}ms，跳过")
                    return@withLock SyncResult.RateLimited
                }
            }

            val primaryCity = cityRepository.getCurrentLocationCity()
                ?: cityRepository.getCities().firstOrNull()

            if (!force && primaryCity != null) {
                val isStale = weatherRepository.isCacheStale(primaryCity.id, RefreshPolicy.WEATHER_TTL_MS)
                if (RefreshPolicy.shouldSkipFreshCache(isStale, force)) {
                    FileLogger.i(TAG, "requestSync($reason): [检查3] 缓存未过期，跳过同步")
                    return@withLock SyncResult.RateLimited
                }
            }

            isSyncing = true
            try {
                FileLogger.i(TAG, "requestSync($reason): [步骤4] 开始执行同步, forWidget=$forWidget")
                val result = if (primaryCity != null && !primaryCity.isCurrentLocation) {
                    syncManager.refreshWeather(primaryCity.id, primaryCity.longitude, primaryCity.latitude)
                } else {
                    syncManager.refreshCurrentLocationWeather(
                        allowInitialLocation = false,
                        force = force,
                        forWidget = forWidget
                    )
                }
                val elapsed = System.currentTimeMillis() - startTime
                if (result is SyncResult.Success) {
                    lastSyncTime = System.currentTimeMillis()
                    FileLogger.i(TAG, "requestSync($reason): [步骤4] 同步成功, 耗时=${elapsed}ms")
                } else {
                    FileLogger.w(TAG, "requestSync($reason): [步骤4] 同步失败 - $result, 耗时=${elapsed}ms")
                }
                result
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val elapsed = System.currentTimeMillis() - startTime
                FileLogger.e(TAG, "requestSync($reason): [步骤4] 同步异常, 耗时=${elapsed}ms", e)
                Log.e(TAG, "requestSync($reason): 同步异常", e)
                SyncResult.Error(e.message ?: "同步异常")
            } finally {
                isSyncing = false
            }
        }
    }
}

/**
 * 刷新触发来源。
 */
enum class SyncReason {
    BOOT_COMPLETED,      // 开机广播
    PERIODIC,            // 定时刷新（Widget / Notification）
    MANUAL,              // 用户手动点击刷新
    LOCATION_CHANGED,    // 定位变化
    CITY_CHANGED,        // 城市切换
    APP_RESUME,          // App 从后台恢复
    WIDGET_CREATED,      // 首次添加 Widget
}
