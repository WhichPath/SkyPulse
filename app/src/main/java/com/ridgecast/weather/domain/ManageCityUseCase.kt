package com.ridgecast.weather.domain

import android.content.Context
import com.ridgecast.weather.data.location.LocationManager
import com.ridgecast.weather.model.City
import com.ridgecast.weather.repository.CityRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 城市管理的业务逻辑封装。
 *
 * 所有写操作从 Room 读取最新数据，避免用过时内存列表覆盖已更新的定位城市名称。
 */
@Singleton
class ManageCityUseCase @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val cityRepository: CityRepository,
    private val locationManager: LocationManager
) {

    suspend fun getCities(): List<City> {
        return cityRepository.getCities()
    }

    fun observeCities(): Flow<List<City>> {
        return cityRepository.observeCities()
    }

    suspend fun addCity(name: String, longitude: Double, latitude: Double, isBookmarked: Boolean = false): Pair<City, List<City>> {
        val city = City(
            id = java.util.UUID.randomUUID().toString(),
            name = name,
            longitude = longitude,
            latitude = latitude,
            isCurrentLocation = false,
            isBookmarked = isBookmarked
        )
        cityRepository.addCity(city)
        val updatedCities = cityRepository.getCities()
        return city to updatedCities
    }

    suspend fun removeCity(cityId: String): List<City> {
        cityRepository.removeCity(cityId)
        return cityRepository.getCities()
    }

    /**
     * 确保存在定位城市。始终从 Room 读取最新数据。
     */
    suspend fun ensureCurrentLocationCity(): List<City> {
        val cities = cityRepository.getCities()
        val currentCity = cities.find { it.isCurrentLocation }
        if (currentCity != null) return cities

        val cachedLocation = locationManager.getCachedLocation()

        val currentLocationCity = City(
            id = "current_location",
            name = cachedLocation?.name ?: "北京市",
            longitude = cachedLocation?.longitude ?: LocationManager.DEFAULT_LONGITUDE,
            latitude = cachedLocation?.latitude ?: LocationManager.DEFAULT_LATITUDE,
            isCurrentLocation = true
        )
        val updatedCities = cities.toMutableList().apply {
            add(0, currentLocationCity)
        }
        cityRepository.saveCities(updatedCities)
        return updatedCities
    }

    suspend fun saveCities(cities: List<City>) {
        cityRepository.saveCities(cities)
    }

    suspend fun migrateLegacyCitiesIfNeeded() {
        if (cityRepository.getCities().isNotEmpty()) return
        try {
            val prefs = appContext.getSharedPreferences("sky_pulse_cities", Context.MODE_PRIVATE)
            val json = prefs.getString("cities_json", null)
            if (!json.isNullOrEmpty()) {
                cityRepository.migrateFromSharedPreferences(json)
            }
        } catch (_: Exception) {}
    }
}
