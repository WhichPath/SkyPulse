package com.ridgecast.weather.widget

import android.content.Context
import com.ridgecast.weather.model.WeatherResponse

class WeatherWidget4x2Provider : BaseWeatherWidgetProvider() {

    override val spec: WidgetProviderSpec get() = SPEC

    companion object {
        private val SPEC = WidgetProviderSpec(
            tag = "Widget4x2Provider",
            periodicWorkName = "weather_widget_4x2_periodic",
            oneTimeWorkName = "weather_widget_4x2_onetime",
            providerClass = WeatherWidget4x2Provider::class.java,
            workerClass = WeatherWidget4x2Worker::class.java,
            renderAll = WeatherWidgetUpdater::update4x2All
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
