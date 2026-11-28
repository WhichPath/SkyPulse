package com.ridgecast.weather.widget

import android.content.Context
import com.ridgecast.weather.model.WeatherResponse
import com.ridgecast.weather.repository.CityRepository
import com.ridgecast.weather.repository.WeatherRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 桌面小组件刷新协调者。
 *
 * 将「天气入库后同步更新小组件」从 WeatherViewModel 中剥离，
 * 避免 ViewModel 直接依赖 ApplicationContext 和三个小组件 Provider。
 */
@Singleton
class WidgetRefreshCoordinator @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val cityRepository: CityRepository,
    private val weatherRepository: WeatherRepository
) {
    /**
     * 当天气缓存写入或城市列表变化时，按需同步主城市的小组件展示。
     * 若传入的 [updatedCityId] 不是首城市（定位城市或首座城市），直接跳过避免无效重绘。
     */
    suspend fun refreshPrimaryWidgets(
        updatedCityId: String? = null,
        updatedWeather: WeatherResponse? = null
    ) {
        try {
            val firstCity = cityRepository.getCurrentLocationCity()
                ?: cityRepository.getCities().firstOrNull()
                ?: return
            if (updatedCityId != null && updatedCityId != firstCity.id) return

            val weather = if (updatedCityId == firstCity.id && updatedWeather != null) {
                updatedWeather
            } else {
                weatherRepository.getWeatherFromCache(firstCity.id)
            }
            WeatherWidgetProvider.refresh(appContext, weather, firstCity.name)
            WeatherWidgetMediumProvider.refresh(appContext, weather, firstCity.name)
            WeatherWidget4x2Provider.refresh(appContext, weather, firstCity.name)
        } catch (_: Exception) {
            // 小组件渲染失败不影响主流程
        }
    }
}
