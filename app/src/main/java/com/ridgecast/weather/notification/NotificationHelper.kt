package com.ridgecast.weather.notification

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.ridgecast.weather.MainActivity
import com.ridgecast.weather.R
import com.ridgecast.weather.model.WeatherResponse

/**
 * 通知公共工具：统一渠道管理、通知发送、短临降水评估与预警标题清洗，
 * 消除 WeatherNotificationWorker 与 UrgentNotificationWorker 之间的重复代码。
 */
internal object NotificationHelper {

    private val alertTitleBracketRegex = Regex("\\[.*?\\]")
    private val alertTitleVerbRegex = Regex("^.*(?:发布|变更|继续|更新)")
    private val alertTitleSuffixRegex = Regex("预警.*$")

    data class MinutelyRainAlert(
        val intensityDesc: String,
        val title: String,
        val body: String
    )

    fun createChannel(nm: NotificationManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                WeatherNotificationWorker.CHANNEL_ID,
                "天气提醒",
                NotificationManager.IMPORTANCE_DEFAULT
            )
            nm.createNotificationChannel(channel)
        }
    }

    fun isAlertChannelEnabled(nm: NotificationManager): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            nm.getNotificationChannel(WeatherNotificationWorker.CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun buildNotificationTitle(prefix: String, detail: String): String {
        val cleanDetail = detail.trim()
        return if (cleanDetail.isBlank()) prefix else "$prefix · $cleanDetail"
    }

    fun cleanWarningTitle(rawTitle: String?): String {
        if (rawTitle.isNullOrBlank()) return ""
        return rawTitle
            .replace(alertTitleBracketRegex, "")
            .replace(alertTitleVerbRegex, "")
            .replace(alertTitleSuffixRegex, "预警")
            .trim()
    }

    /**
     * 评估分钟级降水是否达到短临提醒阈值（至少连续 3 个 5 分钟点有降水 >= 0.01）。
     */
    fun evaluateMinutelyRain(
        weather: WeatherResponse,
        fallbackIntensityDesc: String
    ): MinutelyRainAlert? {
        val minutely = weather.result?.minutely
        val precip2h = minutely?.precipitation_2h
        val minutelyOk = minutely?.status == "ok"
        if (!minutelyOk || precip2h.isNullOrEmpty()) return null

        var maxConsecutive = 0
        var current = 0
        for (v in precip2h) {
            if (v >= 0.01) {
                current++
                if (current > maxConsecutive) maxConsecutive = current
            } else {
                current = 0
            }
        }
        if (maxConsecutive < 3) return null

        val maxMinutelyPrecip = precip2h.maxOrNull() ?: 0.0
        val realtimePrecip = weather.result.realtime?.precipitation?.local?.intensity ?: 0.0
        val effectivePrecip = maxOf(maxMinutelyPrecip, realtimePrecip)
        val intensityDesc = when {
            effectivePrecip >= 0.15 -> "强雨"
            effectivePrecip >= 0.08 -> "中雨"
            effectivePrecip >= 0.03 -> "小雨"
            effectivePrecip > 0 -> "毛毛雨"
            else -> fallbackIntensityDesc
        }
        val minutelyDesc = minutely.description.orEmpty()
        val title = buildNotificationTitle("短临降水提醒", intensityDesc)
        val body = if (minutelyDesc.isNotBlank()) {
            minutelyDesc
        } else {
            "当前降水强度: $intensityDesc，请注意出行带伞"
        }
        return MinutelyRainAlert(intensityDesc = intensityDesc, title = title, body = body)
    }

    @Suppress("MissingPermission")
    fun sendNotification(
        context: Context,
        nm: NotificationManager,
        id: Int,
        title: String,
        body: String,
        priority: Int = NotificationCompat.PRIORITY_DEFAULT
    ) {
        if (!WeatherNotificationScheduler.canPostNotifications(context)) return

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, WeatherNotificationWorker.CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pendingIntent)
            .setPriority(priority)
            .setAutoCancel(true)
            .build()
        nm.notify(id, notification)
    }
}
