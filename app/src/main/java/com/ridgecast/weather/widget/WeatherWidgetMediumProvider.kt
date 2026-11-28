package com.ridgecast.weather.widget

import android.content.Context
import com.ridgecast.weather.model.WeatherResponse

class WeatherWidgetMediumProvider : BaseWeatherWidgetProvider() {

    override val spec: WidgetProviderSpec get() = SPEC

    companion object {
        private val SPEC = WidgetProviderSpec(
            tag = "WidgetMediumProvider",
            periodicWorkName = "weather_widget_medium_periodic",
            oneTimeWorkName = "weather_widget_medium_onetime",
            providerClass = WeatherWidgetMediumProvider::class.java,
            workerClass = WeatherWidgetMediumWorker::class.java,
            renderAll = WeatherWidgetUpdater::updateMediumAll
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

        fun enqueueOneTimeWorker(context: Context, trigger: String = "onetime") {
            BaseWeatherWidgetProvider.enqueueOneTimeWorker(context, SPEC, trigger)
        }
    }
}
