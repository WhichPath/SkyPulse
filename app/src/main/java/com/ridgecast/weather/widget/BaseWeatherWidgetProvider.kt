package com.ridgecast.weather.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import com.ridgecast.weather.model.WeatherResponse
import com.ridgecast.weather.util.FileLogger
import java.util.concurrent.TimeUnit

/**
 * 小组件规格定义，收口三种尺寸 Provider 的公共配置。
 */
data class WidgetProviderSpec(
    val tag: String,
    val periodicWorkName: String,
    val oneTimeWorkName: String,
    val providerClass: Class<out AppWidgetProvider>,
    val workerClass: Class<out CoroutineWorker>,
    val renderAll: (Context, WeatherResponse?, String?) -> Unit
)

/**
 * 所有尺寸桌面小组件 Provider 的公共基类。
 *
 * 统一处理 BOOT_COMPLETED、onUpdate、onEnabled、onDisabled 与 WorkManager 入队，
 * 子类只需声明自身的 [WidgetProviderSpec]。
 */
abstract class BaseWeatherWidgetProvider : AppWidgetProvider() {

    protected abstract val spec: WidgetProviderSpec

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            FileLogger.i(spec.tag, "onReceive: 收到 BOOT_COMPLETED 广播")
            try {
                if (hasActiveWidgets(context, spec)) {
                    enqueueWorker(context, spec)
                    enqueueOneTimeWorker(context, spec, trigger = "boot")
                    FileLogger.i(spec.tag, "onReceive: BOOT — periodic + onetime worker 已入队")
                } else {
                    FileLogger.d(spec.tag, "onReceive: BOOT — 无活跃小组件，跳过入队")
                }
            } catch (e: Exception) {
                FileLogger.e(spec.tag, "onReceive: BOOT 入队失败", e)
            }
        } else {
            FileLogger.d(spec.tag, "onReceive: 忽略非 BOOT 广播 action=${intent.action}")
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        FileLogger.i(spec.tag, "onUpdate: 系统触发, widgetIds=${appWidgetIds.toList()}, count=${appWidgetIds.size}")
        enqueueWorker(context, spec)
        enqueueOneTimeWorker(context, spec, trigger = "onetime")
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        FileLogger.i(spec.tag, "onEnabled: 首个小组件实例被放置")
        try {
            enqueueWorker(context, spec)
            FileLogger.i(spec.tag, "onEnabled: periodic worker 已入队")
        } catch (e: Exception) {
            FileLogger.e(spec.tag, "onEnabled: periodic worker 入队失败", e)
        }
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        FileLogger.i(spec.tag, "onDisabled: 最后一个小组件实例被移除，清理 worker")
        try {
            WorkManager.getInstance(context).apply {
                cancelUniqueWork(spec.periodicWorkName)
                cancelUniqueWork(spec.oneTimeWorkName)
            }
            FileLogger.i(spec.tag, "onDisabled: periodic + onetime worker 已取消")
        } catch (e: Exception) {
            FileLogger.e(spec.tag, "onDisabled: 取消 worker 失败", e)
        }
    }

    companion object {
        fun hasActiveWidgets(context: Context, spec: WidgetProviderSpec): Boolean {
            return try {
                val manager = AppWidgetManager.getInstance(context)
                manager.getAppWidgetIds(ComponentName(context, spec.providerClass)).isNotEmpty()
            } catch (_: Exception) {
                false
            }
        }

        fun refresh(
            context: Context,
            spec: WidgetProviderSpec,
            weather: WeatherResponse? = null,
            cityName: String? = null
        ) {
            FileLogger.i(spec.tag, "refresh: 被调用, 来源weather=${weather != null}, 来源cityName=$cityName")
            try {
                val manager = AppWidgetManager.getInstance(context)
                val ids = manager.getAppWidgetIds(ComponentName(context, spec.providerClass))
                if (ids.isNotEmpty()) {
                    if (weather != null && cityName != null) {
                        spec.renderAll(context, weather, cityName)
                    } else {
                        enqueueOneTimeWorker(context, spec, trigger = "refresh")
                    }
                } else {
                    FileLogger.d(spec.tag, "refresh: 无活跃 widget，跳过渲染")
                }
            } catch (e: Exception) {
                FileLogger.e(spec.tag, "refresh: 异常", e)
            }
        }

        fun enqueueWorkerIfActive(context: Context, spec: WidgetProviderSpec) {
            if (hasActiveWidgets(context, spec)) {
                enqueueWorker(context, spec)
            } else {
                // 桌面无该尺寸小组件时取消残留周期任务，避免空跑耗电
                WorkManager.getInstance(context).cancelUniqueWork(spec.periodicWorkName)
            }
        }

        fun enqueueWorker(context: Context, spec: WidgetProviderSpec) {
            FileLogger.i(spec.tag, "enqueueWorker: 注册 periodic worker, 间隔=${WidgetRefreshPolicy.PERIODIC_REFRESH_MINUTES}分钟")
            val request = PeriodicWorkRequest.Builder(
                spec.workerClass,
                WidgetRefreshPolicy.PERIODIC_REFRESH_MINUTES,
                TimeUnit.MINUTES
            )
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                spec.periodicWorkName,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }

        fun enqueueOneTimeWorker(context: Context, spec: WidgetProviderSpec, trigger: String = "onetime") {
            FileLogger.i(spec.tag, "enqueueOneTimeWorker: 入队 onetime worker, trigger=$trigger")
            val inputData = Data.Builder()
                .putString("trigger", trigger)
                .build()
            val request = OneTimeWorkRequest.Builder(spec.workerClass)
                .setInputData(inputData)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                spec.oneTimeWorkName,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
