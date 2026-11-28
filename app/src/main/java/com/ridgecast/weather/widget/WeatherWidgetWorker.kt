package com.ridgecast.weather.widget

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

@HiltWorker
class WeatherWidgetWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val syncRunner: WidgetSyncRunner
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val trigger = inputData.getString("trigger") ?: "periodic"
        return syncRunner.run(
            context = applicationContext,
            tag = "WidgetWorker",
            trigger = trigger,
            runAttemptCount = runAttemptCount,
            workerId = id.toString(),
            updateAll = WeatherWidgetUpdater::updateAll,
            updateLoading = WeatherWidgetUpdater::updateLoading
        )
    }
}
