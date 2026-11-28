package com.ridgecast.weather.notification

import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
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
import com.ridgecast.weather.util.WeatherUtils
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 定期天气通知 Worker（30 分钟周期）。
 *
 * 从 Room 读取天气数据，不直接请求 API；数据过期时委托 RefreshManager 刷新（不触发定位）。
 */
@HiltWorker
class WeatherNotificationWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val repository: WeatherRepository,
    private val cityRepository: CityRepository,
    private val refreshManager: RefreshManager,
) : CoroutineWorker(appContext, params) {

    companion object {
        const val CHANNEL_ID = "weather_alerts"
        const val WORK_NAME = "weather_notification_periodic"
        private const val TAG = "WeatherNotifWorker"
        private const val KEY_TEMP_BASELINE_DATE = "temp_baseline_date"
        private const val KEY_TEMP_BASELINE_MAX = "temp_baseline_max"
    }

    override suspend fun doWork(): Result {
        return try {
            val context = applicationContext
            if (!WeatherNotificationScheduler.hasAnyAlertEnabled(context)) {
                WeatherNotificationScheduler.cancel(context)
                return Result.success()
            }
            if (!WeatherNotificationScheduler.canPostNotifications(context)) {
                Log.w(TAG, "Notification permission disabled, skipping weather alerts")
                return Result.success()
            }
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            NotificationHelper.createChannel(nm)
            if (!NotificationHelper.isAlertChannelEnabled(nm)) {
                Log.w(TAG, "Weather alert channel disabled, skipping weather alerts")
                return Result.success()
            }

            val prefs = context.getSharedPreferences(WeatherNotificationScheduler.PREFS_NAME, Context.MODE_PRIVATE)
            val cities = cityRepository.getCities()
            val city = cities.firstOrNull { it.isCurrentLocation } ?: cities.firstOrNull()
                ?: return Result.success()

            if (repository.isCacheStale(city.id, RefreshPolicy.NOTIFICATION_CACHE_TTL_MS)) {
                try {
                    refreshManager.requestSync(SyncReason.PERIODIC)
                } catch (e: Exception) {
                    Log.w(TAG, "Sync failed", e)
                }
            }

            val weather = repository.getWeatherFromCache(city.id) ?: return Result.success()
            val dedup = NotificationDeduplicator(context).apply { cleanup() }

            val realtime = weather.result?.realtime
            val daily = weather.result?.daily
            val skycon = realtime?.skycon ?: "UNKNOWN"
            val windSpeed = realtime?.wind?.speed ?: 0.0
            val gustSpeed = weather.result?.hourly?.gust?.firstOrNull { it.value != null }?.value
            val weatherDesc = WeatherUtils.getWeatherInfo(skycon).description
            val maxTemp = WeatherUtils.todayTemperature(daily)?.max?.toInt() ?: 0

            if (prefs.getBoolean("rain_alert", true)) {
                val rainAlert = NotificationHelper.evaluateMinutelyRain(weather, weatherDesc)
                if (rainAlert != null && dedup.shouldNotifyRain()) {
                    NotificationHelper.sendNotification(context, nm, 1, rainAlert.title, rainAlert.body)
                }
            }

            if (prefs.getBoolean("temp_change_alert", false)) {
                val todayTemp = WeatherUtils.todayTemperature(daily)
                maybeNotifyTemperatureChange(
                    context = context,
                    prefs = prefs,
                    dedup = dedup,
                    nm = nm,
                    todayMax = todayTemp?.max,
                    todayDate = todayTemp?.date
                )
            }

            if (prefs.getBoolean("wind_alert", false)) {
                val windAlert = WindAlertPolicy.evaluate(windSpeed, gustSpeed)
                if (windAlert != null && dedup.shouldNotifyWind()) {
                    val detail = if (windAlert.isGust) "${windAlert.level}阵风" else "${windAlert.level}大风"
                    val title = NotificationHelper.buildNotificationTitle("大风提醒", detail)
                    val body = if (windAlert.isGust) {
                        "当前阵风 ${windAlert.speed}km/h，请注意防风，避免高空作业"
                    } else {
                        "当前风速 ${windAlert.speed}km/h，请注意防风，避免高空作业"
                    }
                    NotificationHelper.sendNotification(context, nm, 4, title, body)
                }
            }

            if (prefs.getBoolean("typhoon_alert", true) && skycon == "STORM_RAIN" && dedup.shouldNotifyExtreme()) {
                val title = NotificationHelper.buildNotificationTitle("极端天气提醒", "暴雨")
                val body = "当前已出现暴雨天气，最高温 ${maxTemp}°C，请尽量避免外出，注意安全"
                NotificationHelper.sendNotification(context, nm, 5, title, body, NotificationCompat.PRIORITY_DEFAULT)
            }

            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    private fun maybeNotifyTemperatureChange(
        context: Context,
        prefs: SharedPreferences,
        dedup: NotificationDeduplicator,
        nm: NotificationManager,
        todayMax: Double?,
        todayDate: String?
    ) {
        if (todayMax == null) return

        val date = normalizeDate(todayDate)
        val baselineDate = prefs.getString(KEY_TEMP_BASELINE_DATE, null)
        val baselineMax = prefs.getString(KEY_TEMP_BASELINE_MAX, null)?.toDoubleOrNull()

        if (baselineDate != null && baselineMax != null && isPreviousDay(baselineDate, date)) {
            val diff = todayMax - baselineMax
            val absDiff = kotlin.math.abs(diff)
            if (absDiff >= 8 && dedup.shouldNotifyTempChange()) {
                val direction = if (diff > 0) "升温" else "降温"
                val title = NotificationHelper.buildNotificationTitle("变温提醒", "剧烈$direction")
                val body = "今日最高温 ${kotlin.math.round(todayMax).toInt()}°C，比昨日${direction}${kotlin.math.round(absDiff).toInt()}°C，请注意增减衣物"
                NotificationHelper.sendNotification(context, nm, 3, title, body)
            }
        }

        prefs.edit()
            .putString(KEY_TEMP_BASELINE_DATE, date)
            .putString(KEY_TEMP_BASELINE_MAX, todayMax.toString())
            .apply()
    }

    private fun normalizeDate(date: String?): String {
        return date?.take(10)?.takeIf { it.length == 10 }
            ?: SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date())
    }

    private fun isPreviousDay(previous: String, current: String): Boolean {
        return try {
            val format = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
            val currentDate = format.parse(current) ?: return false
            val calendar = Calendar.getInstance(Locale.CHINA)
            calendar.time = currentDate
            calendar.add(Calendar.DAY_OF_YEAR, -1)
            format.format(calendar.time) == previous
        } catch (_: Exception) {
            false
        }
    }
}
