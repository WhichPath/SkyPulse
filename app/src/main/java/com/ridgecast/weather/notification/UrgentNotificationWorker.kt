package com.ridgecast.weather.notification

import android.app.NotificationManager
import android.content.Context
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.ridgecast.weather.repository.CityRepository
import com.ridgecast.weather.repository.WeatherRepository
import com.ridgecast.weather.sync.RefreshManager
import com.ridgecast.weather.sync.RefreshPolicy
import com.ridgecast.weather.sync.SyncReason
import com.ridgecast.weather.util.FileLogger
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * 高频紧急通知 Worker（10 分钟周期）。
 *
 * 从 Room 读取天气和预警数据，不直接请求 API；数据过期时委托 RefreshManager 刷新（不触发定位）。
 */
@HiltWorker
class UrgentNotificationWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val repository: WeatherRepository,
    private val cityRepository: CityRepository,
    private val refreshManager: RefreshManager,
) : CoroutineWorker(appContext, params) {

    companion object {
        const val WORK_NAME = "weather_urgent_periodic"
        private const val TAG = "UrgentNotifWorker"
    }

    override suspend fun doWork(): Result {
        return try {
            val context = applicationContext
            FileLogger.i(TAG, "doWork: 开始执行")
            if (!WeatherNotificationScheduler.hasAnyAlertEnabled(context)) {
                FileLogger.i(TAG, "doWork: 所有通知已关闭，跳过")
                return Result.success()
            }
            if (!WeatherNotificationScheduler.canPostNotifications(context)) {
                FileLogger.w(TAG, "doWork: 通知权限未授予，跳过")
                return Result.success()
            }
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            NotificationHelper.createChannel(nm)
            if (!NotificationHelper.isAlertChannelEnabled(nm)) {
                FileLogger.w(TAG, "doWork: 通知渠道已禁用，跳过")
                return Result.success()
            }

            val prefs = context.getSharedPreferences(WeatherNotificationScheduler.PREFS_NAME, Context.MODE_PRIVATE)
            val cities = cityRepository.getCities()
            val city = cities.firstOrNull { it.isCurrentLocation } ?: cities.firstOrNull()
                ?: return Result.success()

            val isCacheStale = repository.isCacheStale(city.id, RefreshPolicy.URGENT_NOTIFICATION_CACHE_TTL_MS)
            FileLogger.i(TAG, "doWork: 缓存过期=$isCacheStale, city=${city.name}")

            if (isCacheStale) {
                try {
                    refreshManager.requestSync(SyncReason.PERIODIC)
                } catch (e: Exception) {
                    FileLogger.w(TAG, "doWork: 同步失败 - ${e.message}")
                }
            }

            val weather = repository.getWeatherFromCache(city.id)
            if (weather == null) {
                FileLogger.w(TAG, "doWork: Room 无天气数据，跳过")
                return Result.success()
            }

            val dedup = NotificationDeduplicator(context).apply { cleanup() }
            val alerts = weather.result?.alert?.content
            FileLogger.i(TAG, "doWork: alerts.size=${alerts?.size ?: 0}, titles=${alerts?.map { it.title }}")

            if (prefs.getBoolean("rain_alert", true)) {
                val rainAlert = NotificationHelper.evaluateMinutelyRain(weather, fallbackIntensityDesc = "降水")
                if (rainAlert != null && dedup.shouldNotifyRain()) {
                    NotificationHelper.sendNotification(
                        context, nm, 1, rainAlert.title, rainAlert.body, NotificationCompat.PRIORITY_HIGH
                    )
                }
            }

            if (prefs.getBoolean("warning_alert", true)) {
                alerts?.forEach { alert ->
                    if (alert.status != "active") return@forEach
                    val cleanTitle = NotificationHelper.cleanWarningTitle(alert.title)
                    if (cleanTitle.isNotBlank()) {
                        val warningKey = WarningNotificationKey.from(alert, cleanTitle)
                        val shouldNotify = dedup.shouldNotifyWarningEvent(warningKey)
                        FileLogger.i(TAG, "doWork: 预警 cleanTitle=$cleanTitle, shouldNotify=$shouldNotify, key=$warningKey")
                        if (shouldNotify) {
                            val description = alert.description.orEmpty()
                            val body = if (description.isNotBlank()) truncateToTwoLines(description) else cleanTitle
                            NotificationHelper.sendNotification(
                                context, nm, 2, cleanTitle, body, NotificationCompat.PRIORITY_HIGH
                            )
                        }
                    }
                }
            }

            FileLogger.i(TAG, "doWork: 执行完成")
            Result.success()
        } catch (e: Exception) {
            FileLogger.e(TAG, "doWork: 异常 - ${e.message}", e)
            Log.w(TAG, "Urgent notification check failed", e)
            Result.retry()
        }
    }

    private fun truncateToTwoLines(text: String, maxCharsPerLine: Int = 50): String {
        val maxTotal = maxCharsPerLine * 2
        val cleanText = text.replace("\r\n", "\n").replace("\r", "\n").trim()
        val lines = cleanText.split("\n")

        val result = StringBuilder()
        var lineCount = 0
        var charCount = 0

        for (line in lines) {
            if (lineCount >= 2) break
            if (line.isEmpty()) {
                result.append("\n")
                lineCount++
                continue
            }
            if (line.length > maxCharsPerLine) {
                val firstPart = line.take(maxCharsPerLine)
                val secondPart = line.drop(maxCharsPerLine)
                if (lineCount == 0) {
                    result.append(firstPart).append("\n")
                    lineCount++
                    if (secondPart.length > maxCharsPerLine) {
                        result.append(secondPart.take(maxCharsPerLine - 1)).append("…")
                        lineCount++
                        break
                    } else {
                        result.append(secondPart)
                        lineCount++
                    }
                } else {
                    result.append(firstPart.take(maxCharsPerLine - 1)).append("…")
                    lineCount++
                    break
                }
            } else {
                if (lineCount > 0) result.append("\n")
                result.append(line)
                lineCount++
            }
            charCount += line.length
            if (charCount >= maxTotal) break
        }

        val resultText = result.toString().trimEnd()
        return if (resultText.length > maxTotal) resultText.take(maxTotal - 1) + "…" else resultText
    }
}
