package com.ridgecast.weather.data.location

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.ridgecast.weather.data.location.provider.impl.OfflineGeocodingProvider
import com.ridgecast.weather.data.location.provider.impl.SystemGeocoderProvider
import com.ridgecast.weather.data.location.provider.impl.SystemLocationProvider
import com.ridgecast.weather.data.location.provider.model.SimpleLocation
import com.ridgecast.weather.util.FileLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

@Singleton
class LocationManager @Inject constructor(
    @ApplicationContext val context: Context,
    private val systemLocationProvider: SystemLocationProvider,
    private val systemGeocoderProvider: SystemGeocoderProvider,
    private val offlineGeocodingProvider: OfflineGeocodingProvider
) {
    data class CachedLocation(
        val latitude: Double,
        val longitude: Double,
        val name: String,
        val time: Long = 0L,
        val accuracy: Float = 0f,
        val isReliableName: Boolean = true
    )

    companion object {
        private const val TAG = "LocationManager"
        const val UNKNOWN_LOCATION = "未知位置"
        const val LOCATING_NAME = "定位中..."
        const val CURRENT_LOCATION_PLACEHOLDER_NAME = "当前定位"
        const val DEFAULT_LONGITUDE = 116.4074
        const val DEFAULT_LATITUDE = 39.9042
        private const val PREFS_NAME = "location_cache"
        private const val KEY_CACHED_LAT = "cached_lat"
        private const val KEY_CACHED_LON = "cached_lon"
        private const val KEY_CACHED_LAT_BITS = "cached_lat_bits"
        private const val KEY_CACHED_LON_BITS = "cached_lon_bits"
        private const val KEY_CACHED_NAME = "cached_name"
        private const val KEY_CACHED_TIME = "cached_time"
        private const val KEY_CACHED_ACCURACY = "cached_accuracy"
        private const val KEY_LAST_GOOD_NAME = "last_good_name"

        const val DEFAULT_LOCATION_TIMEOUT_MS = 5_000L

        fun isDefaultCoordinate(longitude: Double, latitude: Double): Boolean {
            return abs(longitude - DEFAULT_LONGITUDE) < 0.0001 &&
                abs(latitude - DEFAULT_LATITUDE) < 0.0001
        }

        fun isValidLocationName(name: String?): Boolean {
            return !name.isNullOrBlank() &&
                name != UNKNOWN_LOCATION &&
                name != LOCATING_NAME &&
                name != CURRENT_LOCATION_PLACEHOLDER_NAME &&
                name != "当前位置"
        }
    }

    private val cachePrefs by lazy {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun hasLocationPermission(): Boolean {
        return hasPermission(Manifest.permission.ACCESS_FINE_LOCATION) ||
            hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    fun hasRememberedLocation(): Boolean = getCachedLocation() != null

    fun getCachedLocation(): CachedLocation? {
        val lat = readDoubleOrLegacyFloat(KEY_CACHED_LAT_BITS, KEY_CACHED_LAT)
        val lon = readDoubleOrLegacyFloat(KEY_CACHED_LON_BITS, KEY_CACHED_LON)
        val name = cachePrefs.getString(KEY_CACHED_NAME, null)?.takeIf { it.isNotBlank() }
        val time = cachePrefs.getLong(KEY_CACHED_TIME, 0L)
        val accuracy = cachePrefs.getFloat(KEY_CACHED_ACCURACY, 0f)
        if (lat == null || lon == null || name == null) return null
        if (lat.isNaN() || lon.isNaN() || (lat == 0.0 && lon == 0.0)) return null
        return CachedLocation(
            latitude = lat,
            longitude = lon,
            name = name,
            time = time,
            accuracy = accuracy
        )
    }

    fun saveCachedLocation(
        name: String,
        longitude: Double,
        latitude: Double,
        time: Long = System.currentTimeMillis(),
        accuracy: Float = 0f,
        isReliableName: Boolean = true
    ) {
        val normalizedName = name.takeIf { it.isNotBlank() } ?: return
        if (latitude.isNaN() || longitude.isNaN() || (latitude == 0.0 && longitude == 0.0)) return

        val displayName: String = if (isValidLocationName(normalizedName)) {
            saveLastGoodName(normalizedName)
            locI("save_cached_location: valid_name, display=${normalizedName.safeLogValue()}")
            normalizedName
        } else {
            val resolved = getLastGoodName() ?: normalizedName
            locI("save_cached_location: generic_name, reused_last_good=${resolved.safeLogValue()}")
            resolved
        }

        cachePrefs.edit()
            .putLong(KEY_CACHED_LAT_BITS, latitude.toRawBits())
            .putLong(KEY_CACHED_LON_BITS, longitude.toRawBits())
            // 同步写 Float 以便旧版本降级时兼容，读路径优先精确 Double 位。
            .putFloat(KEY_CACHED_LAT, latitude.toFloat())
            .putFloat(KEY_CACHED_LON, longitude.toFloat())
            .putString(KEY_CACHED_NAME, displayName)
            .putLong(KEY_CACHED_TIME, time)
            .putFloat(KEY_CACHED_ACCURACY, accuracy)
            .apply()
    }

    private fun readDoubleOrLegacyFloat(bitsKey: String, floatKey: String): Double? {
        if (cachePrefs.contains(bitsKey)) {
            return Double.fromBits(cachePrefs.getLong(bitsKey, 0L))
        }
        if (cachePrefs.contains(floatKey)) {
            return cachePrefs.getFloat(floatKey, 0f).toDouble()
        }
        return null
    }

    private fun saveLastGoodName(name: String) {
        cachePrefs.edit().putString(KEY_LAST_GOOD_NAME, name).apply()
    }

    private fun getLastGoodName(): String? {
        return cachePrefs.getString(KEY_LAST_GOOD_NAME, null)?.takeIf { it.isNotBlank() }
    }

    private fun hasPermission(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    fun distanceBetween(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Float {
        val results = FloatArray(1)
        Location.distanceBetween(lat1, lon1, lat2, lon2, results)
        return results[0]
    }

    /**
     * 发起一次实时定位并完成离线逆地理编码。
     *
     * 仅在用户手动下拉刷新首屏，或应用首次安装尚无任何已记住坐标时调用。
     */
    suspend fun requestBestLocation(
        highAccuracy: Boolean = true,
        totalTimeoutMillis: Long = DEFAULT_LOCATION_TIMEOUT_MS
    ): CachedLocation? {
        val startMs = SystemClock.elapsedRealtime()
        locI("location_flow_start: highAccuracy=$highAccuracy, totalTimeout=${totalTimeoutMillis}ms")
        if (!hasLocationPermission()) {
            locW("location_flow_no_permission")
            return null
        }

        val result = withTimeoutOrNull(totalTimeoutMillis) {
            val providerTimeout = (totalTimeoutMillis - 200L).coerceAtLeast(1_500L)
            val sysLoc = systemLocationProvider.requestLocation(highAccuracy, providerTimeout)
                ?: return@withTimeoutOrNull null

            val name = reverseGeocode(
                lat = sysLoc.latitude,
                lon = sysLoc.longitude,
                forceRefresh = true
            )
            val isReliable = name != UNKNOWN_LOCATION && name.isNotBlank()
            locI("system_location_used: elapsed=${elapsedSince(startMs)}ms, name=${name.safeLogValue()}, ${sysLoc.locSummary()}")
            CachedLocation(
                latitude = sysLoc.latitude,
                longitude = sysLoc.longitude,
                name = name,
                time = sysLoc.time,
                accuracy = sysLoc.accuracy,
                isReliableName = isReliable
            )
        }

        if (result == null) {
            Log.w(TAG, "定位未返回或超时: ${totalTimeoutMillis}ms, highAccuracy=$highAccuracy")
            locW("location_flow_empty_or_timeout: elapsed=${elapsedSince(startMs)}ms, highAccuracy=$highAccuracy")
        } else {
            locI("location_flow_complete: elapsed=${elapsedSince(startMs)}ms, name=${result.name.safeLogValue()}")
        }
        return result
    }

    suspend fun reverseGeocode(
        lat: Double,
        lon: Double,
        forceRefresh: Boolean = false
    ): String = withContext(Dispatchers.IO) {
        val startMs = SystemClock.elapsedRealtime()
        val cached = getCachedLocation()
        if (!forceRefresh && cached != null && isValidLocationName(cached.name)) {
            val dist = distanceBetween(lat, lon, cached.latitude, cached.longitude)
            if (dist < 1_000f) {
                locI("reverse_geocode_cache_hit_1km: elapsed=${elapsedSince(startMs)}ms, dist=${dist}m, result=${cached.name.safeLogValue()}")
                return@withContext cached.name
            }
        }

        // 1. 本地全离线两阶段逆地理引擎（微秒级响应，0 网络请求，对齐民政部法定乡镇街道）
        val offlineResult = offlineGeocodingProvider.reverseGeocode(lat, lon)
        if (!offlineResult.isNullOrBlank() && offlineResult != UNKNOWN_LOCATION) {
            locI("reverse_geocode_selected: source=offline_engine, total=${elapsedSince(startMs)}ms, result=${offlineResult.safeLogValue()}")
            return@withContext offlineResult
        }

        // 2. 境外坐标兜底：使用系统原生 Geocoder
        val systemResult = systemGeocoderProvider.reverseGeocode(lat, lon)
        if (!systemResult.isNullOrBlank() && systemResult != UNKNOWN_LOCATION) {
            locI("reverse_geocode_selected: source=system_geocoder, total=${elapsedSince(startMs)}ms, result=${systemResult.safeLogValue()}")
            return@withContext systemResult
        }

        UNKNOWN_LOCATION
    }

    private fun locI(message: String) = FileLogger.locI(TAG, message)
    private fun locW(message: String) = FileLogger.locW(TAG, message)
    private fun elapsedSince(startMs: Long): Long = SystemClock.elapsedRealtime() - startMs
    private fun Double.fullCoord(): String = String.format(Locale.US, "%.6f", this)

    private fun SimpleLocation.locSummary(): String {
        return "lat=${latitude.fullCoord()}, lon=${longitude.fullCoord()}, accuracy=${accuracy}m, provider=$provider"
    }

    private fun String?.safeLogValue(maxLength: Int = 80): String {
        val value = this?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotBlank() } ?: "null"
        return if (value.length <= maxLength) value else value.take(maxLength) + "..."
    }
}
