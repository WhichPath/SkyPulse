package com.ridgecast.weather.widget

import android.content.Context
import com.ridgecast.weather.model.WeatherResponse

class WeatherWidgetProvider : BaseWeatherWidgetProvider() {

    override val spec: WidgetProviderSpec get() = SPEC

    companion object {
        private val SPEC = WidgetProviderSpec(
            tag = "WidgetProvider",
            periodicWorkName = "weather_widget_periodic",
            oneTimeWorkName = "weather_widget_onetime",
            providerClass = WeatherWidgetProvider::class.java,
            workerClass = WeatherWidgetWorker::class.java,
            renderAll = WeatherWidgetUpdater::updateAll
        )

        fun refresh(context: Context, weather: WeatherResponse? = null, cityName: String? = null) {
            BaseWeatherWidgetProvider.refresh(context, SPEC, weather, cityName)
        }

        fun enqueueWorker(context: Context) {
            BaseWeatherWidgetProvider.enqueueWorker(context, SPEC)
        }

        fun enqueueWorkerIfActive(context: Context) {
            BaseWeatherWidgetProvider.enqueueWorkerIfActive(context, SPEC)
        }
    }
}
