package com.ridgecast.weather.data.location.provider.impl

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.ridgecast.weather.data.location.provider.ILocationProvider
import com.ridgecast.weather.data.location.provider.model.SimpleLocation
import com.ridgecast.weather.util.FileLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * 系统定位提供者：GMS FusedLocation 与原生 LocationManager（GPS + Network）并行竞速。
 *
 * 历史痛点：以前先串行等待 GMS Fused 耗光全部超时（国内无 Google NLP 时必挂满 5s），
 * 导致原生 GPS/Network 还没来得及启动就被外层超时取消。
 * 现在两条链路同时监听：
 * - 任一通道先返回高精度结果（<= 120m）即刻收敛并取消其余监听；
 * - 若先返回粗定位（如网络基站/Wi-Fi），开启 1.2s 短时择优窗口等待更好结果，超时立即返回，
 *   避免白等满 5s。
 */
@Singleton
class SystemLocationProvider @Inject constructor(
    @ApplicationContext private val context: Context
) : ILocationProvider {

    companion object {
        private const val TAG = "SystemLocProvider"
        private const val GOOD_ACCURACY_METERS = 120f
        private const val RECENT_ACTIVE_FIX_MS = 60_000L
        /** 收到粗定位后最多再等这么久看是否有高精度 GPS 到达。 */
        private const val REFINEMENT_WINDOW_MS = 1_200L
        /** 极新鲜高精度 lastKnown 直接秒返（15 秒内且精度 <= 80m）。 */
        private const val INSTANT_LAST_KNOWN_AGE_MS = 15_000L
        private const val INSTANT_LAST_KNOWN_ACCURACY_METERS = 80f
        /** 所有实时通道超时无结果时，兜底复用 15 分钟内 lastKnown。 */
        private const val FALLBACK_LAST_KNOWN_AGE_MS = 15 * 60 * 1000L
    }

    private val fusedLocationClient by lazy {
        LocationServices.getFusedLocationProviderClient(context)
    }

    private fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    override suspend fun requestLocation(highAccuracy: Boolean, timeoutMillis: Long): SimpleLocation? = withContext(Dispatchers.IO) {
        val startMs = SystemClock.elapsedRealtime()
        FileLogger.locI(TAG, "system_location_start: timeout=${timeoutMillis}ms, highAccuracy=$highAccuracy")
        if (!hasLocationPermission()) {
            Log.w(TAG, "requestLocation: 无定位权限，跳过")
            FileLogger.locW(TAG, "system_location_no_permission: elapsed=${elapsedSince(startMs)}ms")
            return@withContext null
        }

        val nativeLocManager = context.getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager

        // 1. 极新鲜高精度缓存直接命中（避免刚刚定位过还要重新搜星）
        val instantLastKnown = findBestLastKnown(nativeLocManager, INSTANT_LAST_KNOWN_AGE_MS, INSTANT_LAST_KNOWN_ACCURACY_METERS)
        if (instantLastKnown != null) {
            FileLogger.locI(TAG, "instant_last_known_hit: elapsed=${elapsedSince(startMs)}ms, ${instantLastKnown.locSummary()}")
            return@withContext instantLastKnown.toSimpleLocation()
        }

        // 2. 并行竞速：GMS Fused + 原生 GPS / Network 同时发起
        val hasGms = try {
            GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
        } catch (_: Exception) {
            false
        }
        FileLogger.locI(TAG, "system_location_race_start: hasGms=$hasGms, timeout=${timeoutMillis}ms")

        val activeResult = raceActiveProviders(
            nativeLocManager = nativeLocManager,
            hasGms = hasGms,
            highAccuracy = highAccuracy,
            timeoutMillis = timeoutMillis
        )
        if (activeResult != null) {
            FileLogger.locI(TAG, "system_location_race_success: elapsed=${elapsedSince(startMs)}ms, ${activeResult.locSummary()}")
            return@withContext activeResult.toSimpleLocation()
        }

        // 3. 所有实时通道超时：回退到近期可用的 lastKnownLocation（15 分钟内）
        val fallbackLastKnown = findBestLastKnown(nativeLocManager, FALLBACK_LAST_KNOWN_AGE_MS, Float.MAX_VALUE)
        if (fallbackLastKnown != null) {
            FileLogger.locI(TAG, "fallback_last_known_used: elapsed=${elapsedSince(startMs)}ms, ${fallbackLastKnown.locSummary()}")
            return@withContext fallbackLastKnown.toSimpleLocation()
        }

        FileLogger.locW(TAG, "system_location_all_failed: elapsed=${elapsedSince(startMs)}ms")
        null
    }

    private suspend fun raceActiveProviders(
        nativeLocManager: android.location.LocationManager?,
        hasGms: Boolean,
        highAccuracy: Boolean,
        timeoutMillis: Long
    ): Location? = coroutineScope {
        val candidates = Channel<Location>(capacity = Channel.BUFFERED)
        val jobs = mutableListOf<kotlinx.coroutines.Job>()

        if (hasGms) {
            jobs += launch {
                collectFusedLocations(highAccuracy, timeoutMillis, candidates)
            }
        }
        if (nativeLocManager != null) {
            val enabledProviders = try {
                nativeLocManager.getProviders(true)
            } catch (_: Exception) {
                emptyList()
            }
            val raceProviders = buildList {
                if (enabledProviders.contains(android.location.LocationManager.GPS_PROVIDER)) {
                    add(android.location.LocationManager.GPS_PROVIDER)
                }
                if (enabledProviders.contains(android.location.LocationManager.NETWORK_PROVIDER)) {
                    add(android.location.LocationManager.NETWORK_PROVIDER)
                }
            }
            if (raceProviders.isNotEmpty()) {
                jobs += launch {
                    collectNativeLocations(nativeLocManager, raceProviders, candidates)
                }
            }
        }

        if (jobs.isEmpty()) {
            candidates.close()
            return@coroutineScope null
        }

        // 所有生产者都提前结束时立即关闭通道，避免外层空等满超时
        val remainingProducers = java.util.concurrent.atomic.AtomicInteger(jobs.size)
        jobs.forEach { job ->
            job.invokeOnCompletion {
                if (remainingProducers.decrementAndGet() == 0) {
                    candidates.close()
                }
            }
        }

        var bestLocation: Location? = null
        val deadlineMs = SystemClock.elapsedRealtime() + timeoutMillis
        var refinementDeadlineMs: Long? = null

        try {
            while (true) {
                val now = SystemClock.elapsedRealtime()
                val effectiveDeadline = refinementDeadlineMs?.let { minOf(deadlineMs, it) } ?: deadlineMs
                val remainingMs = effectiveDeadline - now
                if (remainingMs <= 0L) break

                val received = withTimeoutOrNull(remainingMs) {
                    candidates.receiveCatching()
                } ?: break
                val next = received.getOrNull() ?: break

                bestLocation = betterLocation(bestLocation, next)
                FileLogger.locD(TAG, "race_candidate: ${next.locSummary()}, best=${bestLocation?.locSummary()}")

                if (bestLocation.isGoodEnough()) {
                    // 拿到高精度定位立刻结束竞速
                    break
                }
                if (refinementDeadlineMs == null) {
                    // 拿到首个粗定位后，仅等待短时择优窗口，不耗尽完整超时
                    refinementDeadlineMs = SystemClock.elapsedRealtime() + REFINEMENT_WINDOW_MS
                }
            }
        } catch (e: CancellationException) {
            throw e
        } finally {
            jobs.forEach { it.cancel() }
            candidates.close()
        }

        bestLocation
    }

    private suspend fun collectFusedLocations(
        highAccuracy: Boolean,
        timeoutMillis: Long,
        sink: Channel<Location>
    ) {
        try {
            suspendCancellableCoroutine<Unit> { cont ->
                try {
                    val hasFine = ContextCompat.checkSelfPermission(
                        context, Manifest.permission.ACCESS_FINE_LOCATION
                    ) == PackageManager.PERMISSION_GRANTED
                    val priority = when {
                        hasFine && highAccuracy -> Priority.PRIORITY_HIGH_ACCURACY
                        hasFine -> Priority.PRIORITY_BALANCED_POWER_ACCURACY
                        else -> Priority.PRIORITY_LOW_POWER
                    }
                    val request = LocationRequest.Builder(priority, 1_000L)
                        .setMinUpdateIntervalMillis(500L)
                        .setDurationMillis(timeoutMillis)
                        .build()

                    val callback = object : LocationCallback() {
                        override fun onLocationResult(result: LocationResult) {
                            val locations = result.locations.ifEmpty { listOfNotNull(result.lastLocation) }
                            locations.forEach { loc -> sink.trySend(loc) }
                        }
                    }

                    cont.invokeOnCancellation {
                        try {
                            fusedLocationClient.removeLocationUpdates(callback)
                        } catch (_: Exception) {}
                    }

                    fusedLocationClient.requestLocationUpdates(
                        request,
                        callback,
                        Looper.getMainLooper()
                    ).addOnFailureListener { e ->
                        FileLogger.locW(TAG, "fused_register_failed: ${e.message}")
                        if (cont.isActive) cont.resume(Unit)
                    }
                } catch (e: Exception) {
                    FileLogger.locW(TAG, "fused_setup_exception: ${e.message}")
                    if (cont.isActive) cont.resume(Unit)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLogger.locW(TAG, "fused_outer_exception: ${e.message}")
        }
    }

    private suspend fun collectNativeLocations(
        nativeLocManager: android.location.LocationManager,
        providers: List<String>,
        sink: Channel<Location>
    ) {
        try {
            suspendCancellableCoroutine<Unit> { cont ->
                val listener = object : LocationListener {
                    override fun onLocationChanged(loc: Location) {
                        sink.trySend(loc)
                    }

                    @Deprecated("Deprecated in API")
                    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                    override fun onProviderEnabled(provider: String) {}
                    override fun onProviderDisabled(provider: String) {}
                }

                cont.invokeOnCancellation {
                    try {
                        nativeLocManager.removeUpdates(listener)
                    } catch (_: Exception) {}
                }

                try {
                    var registeredAny = false
                    providers.forEach { provider ->
                        FileLogger.locD(TAG, "native_race_register: provider=$provider")
                        nativeLocManager.requestLocationUpdates(
                            provider,
                            0L,
                            0f,
                            listener,
                            Looper.getMainLooper()
                        )
                        registeredAny = true
                    }
                    if (!registeredAny && cont.isActive) {
                        cont.resume(Unit)
                    }
                } catch (e: SecurityException) {
                    FileLogger.locW(TAG, "native_race_security_exception: ${e.message}")
                    if (cont.isActive) cont.resume(Unit)
                } catch (e: Exception) {
                    FileLogger.locW(TAG, "native_race_exception: ${e.message}")
                    if (cont.isActive) cont.resume(Unit)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLogger.locW(TAG, "native_outer_exception: ${e.message}")
        }
    }

    private fun findBestLastKnown(
        nativeLocManager: android.location.LocationManager?,
        maxAgeMs: Long,
        maxAccuracyMeters: Float
    ): Location? {
        if (nativeLocManager == null) return null
        val providers = listOf(
            android.location.LocationManager.GPS_PROVIDER,
            android.location.LocationManager.NETWORK_PROVIDER
        )
        val now = System.currentTimeMillis()
        var best: Location? = null
        for (provider in providers) {
            val candidate = try {
                nativeLocManager.getLastKnownLocation(provider)
            } catch (_: SecurityException) {
                null
            } ?: continue
            val age = now - candidate.time
            if (age !in 0L..maxAgeMs) continue
            if (candidate.accuracyOrDefault() > maxAccuracyMeters) continue
            best = betterLocation(best, candidate)
        }
        return best
    }

    private fun betterLocation(current: Location?, candidate: Location?): Location? {
        if (candidate == null) return current
        if (current == null) return candidate
        val currentAccuracy = current.accuracyOrDefault()
        val candidateAccuracy = candidate.accuracyOrDefault()
        val candidateIsFresh = candidate.time > current.time + 2_000L
        val candidateIsMuchMoreAccurate = candidateAccuracy + 20f < currentAccuracy
        val candidateIsAccurateAndFresh = candidateAccuracy <= currentAccuracy + 25f && candidateIsFresh
        val candidateUsesGps = candidate.provider == android.location.LocationManager.GPS_PROVIDER &&
            current.provider != android.location.LocationManager.GPS_PROVIDER &&
            candidateAccuracy <= GOOD_ACCURACY_METERS

        return if (candidateIsMuchMoreAccurate || candidateIsAccurateAndFresh || candidateUsesGps) {
            candidate
        } else {
            current
        }
    }

    private fun Location?.isGoodEnough(): Boolean {
        val location = this ?: return false
        val age = System.currentTimeMillis() - location.time
        return location.accuracyOrDefault() <= GOOD_ACCURACY_METERS && age in 0L..RECENT_ACTIVE_FIX_MS
    }

    private fun Location.accuracyOrDefault(): Float {
        return if (hasAccuracy()) accuracy else Float.MAX_VALUE
    }

    private fun elapsedSince(startMs: Long): Long = SystemClock.elapsedRealtime() - startMs

    private fun Location.locSummary(): String {
        val ageMs = System.currentTimeMillis() - time
        return "provider=$provider, lat=$latitude, lon=$longitude, accuracy=${accuracyOrDefault()}m, age=${ageMs}ms"
    }

    private fun Location.toSimpleLocation(): SimpleLocation {
        return SimpleLocation(
            latitude = latitude,
            longitude = longitude,
            accuracy = accuracyOrDefault(),
            time = time,
            provider = provider
        )
    }
}
