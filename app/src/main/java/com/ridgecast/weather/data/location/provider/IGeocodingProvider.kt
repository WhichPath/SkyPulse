package com.ridgecast.weather.data.location.provider

interface IGeocodingProvider {
    suspend fun reverseGeocode(latitude: Double, longitude: Double): String?
}
