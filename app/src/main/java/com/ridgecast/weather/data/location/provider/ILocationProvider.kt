package com.ridgecast.weather.data.location.provider

import com.ridgecast.weather.data.location.provider.model.SimpleLocation

interface ILocationProvider {
    suspend fun requestLocation(highAccuracy: Boolean, timeoutMillis: Long): SimpleLocation?
}
