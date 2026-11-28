package com.ridgecast.weather.viewmodel

import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ridgecast.weather.data.location.LocationManager
import com.ridgecast.weather.data.local.prefs.PermissionDataStore
import com.ridgecast.weather.data.mock.MockWeatherData
import com.ridgecast.weather.domain.CitySelectionPolicy
import com.ridgecast.weather.domain.ManageCityUseCase
import com.ridgecast.weather.domain.RefreshWeatherUseCase
import com.ridgecast.weather.model.City
import com.ridgecast.weather.model.WeatherResponse
import com.ridgecast.weather.repository.WeatherRepository
import com.ridgecast.weather.sync.ManualRefreshResult
import com.ridgecast.weather.sync.SyncResult
import com.ridgecast.weather.sync.WeatherSyncManager
import com.ridgecast.weather.util.FileLogger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

// ============ UI State ============

/**
 * 定位城市名未知时的兜底地名。
 *
 * 与 [LocationManager.DEFAULT_LATITUDE] / [LocationManager.DEFAULT_LONGITUDE] 同址（北京），
 * 只用于「确实有北京的默认坐标但还没拿到地名」的场景，
 * **不得**用来给示例数据（几内亚湾）当标题。
 */
private const val DEFAULT_LOCATION_NAME = "北京市"

/**
 * 退回示例数据（世界地图中心点 · 几内亚湾）。
 */
private fun sampleDataState(): WeatherUiState.Success = WeatherUiState.Success(
    weather = MockWeatherData.createSampleWeather(),
    locationName = MockWeatherData.DEFAULT_CITY_NAME,
    isSampleData = true
)

sealed class WeatherUiState {
    data object Loading : WeatherUiState()
    data class Success(
        val weather: WeatherResponse,
        val locationName: String = "定位中...",
        /**
         * 当前展示的是否是**示例数据**（世界地图中心点 · 几内亚湾）。
         */
        val isSampleData: Boolean = false
    ) : WeatherUiState()
    data class Error(val message: String) : WeatherUiState()
}

enum class RefreshPhase {
    Idle, Locating, Fetching, PoorSignal, Success, Failed
}

data class CityWeatherData(
    val weather: WeatherResponse? = null,
    val error: String? = null
)

// ============ ViewModel ============

@HiltViewModel
class WeatherViewModel @Inject constructor(
    private val repository: WeatherRepository,
    private val refreshWeatherUseCase: RefreshWeatherUseCase,
    private val manageCityUseCase: ManageCityUseCase,
    private val locationManager: LocationManager,
    private val permissionDataStore: PermissionDataStore,
) : ViewModel() {

    companion object {
        private const val TAG = "WeatherVM"
        private const val REFRESH_MIN_VISIBLE_MS = 750L
        private const val REFRESH_SUCCESS_VISIBLE_MS = 750L
        private const val REFRESH_FAILURE_VISIBLE_MS = 1500L
        private const val REFRESH_MAX_ACTIVE_MS = 30_000L
    }

    private fun refreshLog(message: String) = FileLogger.refreshI(TAG, message)
    private fun refreshWarn(message: String) = FileLogger.refreshW(TAG, message)
    private fun elapsedSince(startMs: Long): Long = SystemClock.elapsedRealtime() - startMs

    /** 让已经结束的刷新阶段至少再显示一会儿，避免一闪而过。 */
    private suspend fun keepPhaseVisible(startMs: Long, minVisibleMs: Long) {
        val elapsed = elapsedSince(startMs)
        if (elapsed < minVisibleMs) delay(minVisibleMs - elapsed)
    }

    private fun City?.refreshSummary(): String {
        return this?.let {
            "cityId=${it.id}, name=${it.name}, isCurrent=${it.isCurrentLocation}, lon=${it.longitude}, lat=${it.latitude}"
        } ?: "city=null"
    }

    /** 刷新阶段按城市独立保存，避免并发刷新互相覆盖。 */
    private fun setRefreshPhase(phase: RefreshPhase, source: String, city: City? = null, detail: String = "") {
        val key = refreshKey(city)
        _refreshPhases.update { phases ->
            if (phase == RefreshPhase.Idle) phases - key else phases + (key to phase)
        }
        refreshLog("refresh_phase_set: phase=$phase, key=$key, source=$source, ${city.refreshSummary()}${detail.takeIf { it.isNotBlank() }?.let { ", $it" } ?: ""}")
    }

    // --- Screen navigation ---
    private val navigation = WeatherNavigationState()
    val currentScreen: StateFlow<AppScreen> = navigation.currentScreen

    // --- Permission onboarding ---
    private val _showOnboarding = MutableStateFlow(false)
    val showOnboarding: StateFlow<Boolean> = _showOnboarding.asStateFlow()

    private val _onboardingReady = MutableStateFlow(false)
    val onboardingReady: StateFlow<Boolean> = _onboardingReady.asStateFlow()

    // --- Saved cities ---
    private val _savedCities = MutableStateFlow<List<City>>(emptyList())
    val savedCities: StateFlow<List<City>> = _savedCities.asStateFlow()

    // --- Weather data for each city (SSOT derived from Room) ---
    val cityWeatherMap: StateFlow<Map<String, CityWeatherData>> = repository.observeAllWeather()
        .map { entities ->
            entities.associate { entity ->
                val weather = repository.parseWeatherEntity(entity)
                entity.cityId to CityWeatherData(weather = weather)
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyMap()
        )

    // --- Selected city & alert ---
    val selectedCityId: StateFlow<String?> = navigation.selectedCityId
    val selectedAlertIndex: StateFlow<Int> = navigation.selectedAlertIndex
    val swipeDirection: StateFlow<Int> = navigation.swipeDirection

    // --- Transient Error for detailed view offline handling ---
    private val transientError = MutableStateFlow<String?>(null)

    // --- Reactive UI state driven from Room & selected city ---
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<WeatherUiState> = combine(
        selectedCityId,
        _savedCities,
        transientError
    ) { selectedId, cities, errorMsg ->
        val cityId = selectedId ?: CitySelectionPolicy.defaultCity(cities)?.id
        cityId to errorMsg
    }.flatMapLatest { (cityId, errorMsg) ->
        if (cityId == null) {
            flowOf(sampleDataState())
        } else {
            repository.observeWeather(cityId).map { entity ->
                if (entity != null) {
                    val weather = repository.parseWeatherEntity(entity)
                    if (weather != null) {
                        val city = _savedCities.value.find { it.id == cityId }
                        val locationName = if (city?.isCurrentLocation == true) {
                            locationManager.getCachedLocation()?.name
                                ?: city.name.takeIf { it != "当前定位" && it != "定位中..." }
                                ?: DEFAULT_LOCATION_NAME
                        } else {
                            city?.name ?: DEFAULT_LOCATION_NAME
                        }
                        WeatherUiState.Success(weather, locationName)
                    } else {
                        sampleDataState()
                    }
                } else if (errorMsg != null) {
                    WeatherUiState.Error(errorMsg)
                } else {
                    sampleDataState()
                }
            }
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = WeatherUiState.Loading
    )

    private val _refreshPhases = MutableStateFlow<Map<String, RefreshPhase>>(emptyMap())
    val refreshPhases: StateFlow<Map<String, RefreshPhase>> = _refreshPhases.asStateFlow()

    private val refreshingCityIds = mutableSetOf<String>()
    private val refreshingCityIdsMutex = Mutex()
    private val apiSemaphore = Semaphore(3)
    private var citiesLoadJob: Job? = null

    private fun refreshKey(city: City?): String = city?.id ?: WeatherSyncManager.CURRENT_LOCATION_ID

    private suspend fun tryBeginUiRefresh(source: String, city: City?): Boolean {
        val key = refreshKey(city)
        return refreshingCityIdsMutex.withLock {
            if (refreshingCityIds.contains(key)) {
                refreshLog("ui_refresh_skip_inflight: source=$source, key=$key, ${city.refreshSummary()}")
                false
            } else {
                refreshingCityIds.add(key)
                refreshLog("ui_refresh_begin: source=$source, key=$key, ${city.refreshSummary()}")
                true
            }
        }
    }

    private suspend fun endUiRefresh(source: String, city: City?) {
        val key = refreshKey(city)
        refreshingCityIdsMutex.withLock {
            refreshingCityIds.remove(key)
        }
        refreshLog("ui_refresh_end: source=$source, key=$key, ${city.refreshSummary()}")
    }

    init {
        viewModelScope.launch {
            val completed = permissionDataStore.isOnboardingCompleted()
            _showOnboarding.value = !completed
            _onboardingReady.value = true
        }

        viewModelScope.launch {
            manageCityUseCase.observeCities().collect { cities ->
                _savedCities.value = cities
            }
        }

        citiesLoadJob = viewModelScope.launch {
            if (permissionDataStore.isOnboardingCompleted()) {
                manageCityUseCase.migrateLegacyCitiesIfNeeded()
            }

            val cities = manageCityUseCase.getCities()
            val initialCity = cities.find { it.isCurrentLocation } ?: cities.firstOrNull()
            if (initialCity != null) {
                navigation.selectCity(initialCity.id)
            }
        }
    }

    // ============ Navigation ============

    fun navigateToCityList() {
        navigation.showCityList()
        val existingData = cityWeatherMap.value
        val citiesToLoad = _savedCities.value.filter { city ->
            val data = existingData[city.id]
            data == null || data.weather == null
        }
        if (citiesToLoad.isNotEmpty()) {
            viewModelScope.launch {
                citiesToLoad.map { city ->
                    async {
                        apiSemaphore.withPermit {
                            loadWeatherForCity(city)
                        }
                    }
                }.awaitAll()
            }
        }
    }

    fun navigateToCityDetail(cityId: String) {
        val before = selectedCityId.value
        navigation.showCityDetail(cityId)
        transientError.value = null
        val city = _savedCities.value.find { it.id == cityId }
        refreshLog("navigate_to_city_detail: before=$before, after=$cityId, ${city.refreshSummary()}")
        if (city != null) {
            refreshCityAfterSwitch(city)
        }
    }

    fun completeOnboarding() {
        _showOnboarding.value = false
        viewModelScope.launch {
            permissionDataStore.setOnboardingCompleted()
        }
    }

    fun navigateToSettings() {
        navigation.showSettings()
    }

    fun navigateToAlertDetail(alertIndex: Int = 0) {
        navigation.showAlertDetail(alertIndex)
    }

    fun navigateToRadarMap() {
        navigation.showRadarMap()
    }

    fun navigateBack() {
        when (currentScreen.value) {
            AppScreen.Settings, AppScreen.AlertDetail, AppScreen.RadarMap -> {
                navigation.showCityDetail()
            }
            AppScreen.CityList -> {
                navigation.showCityDetail()
                val cityId = selectedCityId.value ?: _savedCities.value.firstOrNull()?.id
                if (cityId != null) {
                    navigation.selectCity(cityId)
                    val city = _savedCities.value.find { it.id == cityId }
                    if (city != null) {
                        fetchWeatherForCity(city)
                    }
                } else {
                    viewModelScope.launch {
                        citiesLoadJob?.join()
                        val updatedCities = manageCityUseCase.ensureCurrentLocationCity()
                        _savedCities.value = updatedCities
                        val defaultCity = CitySelectionPolicy.defaultCity(updatedCities)
                        if (defaultCity != null) {
                            navigation.selectCity(defaultCity.id)
                            val result = if (defaultCity.isCurrentLocation) {
                                refreshWeatherUseCase.refreshCurrentLocationWeather(allowInitialLocation = false)
                            } else {
                                refreshWeatherUseCase.refreshCity(defaultCity.id, defaultCity.longitude, defaultCity.latitude)
                            }
                            handleSyncResult(result, defaultCity)
                        }
                    }
                }
            }
            else -> {}
        }
    }

    // ============ City Management ============

    val isCurrentLocationBookmarked: Boolean
        get() {
            val cities = _savedCities.value
            val currentLoc = cities.firstOrNull { it.isCurrentLocation } ?: return false
            val currentName = locationManager.getCachedLocation()?.name
                ?: currentLoc.name.takeIf { it != "当前定位" }
                ?: return false
            return cities.any { it.isBookmarked && it.name == currentName }
        }

    fun isBookmarkedCity(city: City): Boolean = city.isBookmarked

    fun bookmarkCurrentLocation() {
        if (isCurrentLocationBookmarked) return
        val currentLoc = _savedCities.value.firstOrNull { it.isCurrentLocation } ?: return
        val cachedLoc = locationManager.getCachedLocation()
        val name = cachedLoc?.name ?: currentLoc.name.takeIf { it != "当前定位" } ?: "收藏位置"
        val lon = cachedLoc?.longitude ?: currentLoc.longitude
        val lat = cachedLoc?.latitude ?: currentLoc.latitude
        addCity(name, lon, lat, isBookmarked = true)
    }

    fun addCity(name: String, longitude: Double, latitude: Double, isBookmarked: Boolean = false) {
        viewModelScope.launch {
            val (city, updatedCities) = manageCityUseCase.addCity(name, longitude, latitude, isBookmarked)
            _savedCities.value = updatedCities
            loadWeatherForCity(city)
            if (selectedCityId.value == null) {
                navigation.selectCity(city.id)
            }
        }
    }

    fun removeCity(cityId: String) {
        viewModelScope.launch {
            val updatedCities = manageCityUseCase.removeCity(cityId)
            _savedCities.value = updatedCities
            repository.deleteWeatherCache(cityId)
            if (selectedCityId.value == cityId) {
                val nextCity = updatedCities.firstOrNull()
                navigation.selectCity(nextCity?.id)
                transientError.value = null
                if (nextCity != null) {
                    fetchWeatherForCity(nextCity)
                }
            }
        }
    }

    suspend fun ensureCurrentLocationCitySync() {
        citiesLoadJob?.join()
        val updatedCities = manageCityUseCase.ensureCurrentLocationCity()
        _savedCities.value = updatedCities
        val currentCity = updatedCities.find { it.isCurrentLocation }
        if (currentCity != null) {
            if (selectedCityId.value == null) {
                navigation.selectCity(currentCity.id)
            }
            if (currentCity.isUnresolvedLocationPlaceholder()) {
                repository.deleteWeatherCache(currentCity.id)
            }
        }
    }

    fun ensureCurrentLocationCity() {
        viewModelScope.launch {
            ensureCurrentLocationCitySync()
        }
    }

    // ============ Weather Refresh (Remembered Location First) ============

    /** 城市列表静默补拉（不触发定位，受 UI 级去重保护）。 */
    private suspend fun loadWeatherForCity(city: City) {
        if (shouldSkipRefresh(city)) return
        if (!tryBeginUiRefresh("loadWeatherForCity", city)) return
        try {
            if (city.isCurrentLocation) {
                refreshWeatherUseCase.refreshCurrentLocationWeather(allowInitialLocation = false)
            } else {
                refreshWeatherUseCase.refreshCity(city.id, city.longitude, city.latitude)
            }
        } finally {
            endUiRefresh("loadWeatherForCity", city)
        }
    }

    /** 切换城市后刷新天气（仅拉取天气，绝不触发定位）。 */
    private fun refreshCityAfterSwitch(city: City) {
        viewModelScope.launch {
            refreshLog("refresh_city_after_switch_start: ${city.refreshSummary()}, selected=${selectedCityId.value}")
            if (shouldSkipRefresh(city)) {
                refreshLog("refresh_city_after_switch_skip_fresh: ${city.refreshSummary()}")
                return@launch
            }
            if (!tryBeginUiRefresh("refreshCityAfterSwitch", city)) return@launch
            try {
                setRefreshPhase(RefreshPhase.Fetching, "refreshCityAfterSwitch", city)
                val startTime = SystemClock.elapsedRealtime()
                val refreshed = runRefreshWithTimeout(city, silent = true, allowInitialLocation = false)
                val elapsed = elapsedSince(startTime)
                refreshLog("refresh_city_after_switch_done: refreshed=$refreshed, elapsed=${elapsed}ms, ${city.refreshSummary()}")
                if (refreshed) {
                    setRefreshPhase(RefreshPhase.Success, "refreshCityAfterSwitch", city, "elapsed=${elapsed}ms")
                    keepPhaseVisible(startTime, REFRESH_MIN_VISIBLE_MS)
                    delay(REFRESH_SUCCESS_VISIBLE_MS)
                } else {
                    keepPhaseVisible(startTime, REFRESH_MIN_VISIBLE_MS)
                }
            } finally {
                setRefreshPhase(RefreshPhase.Idle, "refreshCityAfterSwitch", city)
                endUiRefresh("refreshCityAfterSwitch", city)
            }
        }
    }

    /** 从列表返回或删除城市后补拉（绝不触发定位，受 UI 级去重保护）。 */
    private fun fetchWeatherForCity(city: City) {
        viewModelScope.launch {
            if (shouldSkipRefresh(city)) return@launch
            if (!tryBeginUiRefresh("fetchWeatherForCity", city)) return@launch
            try {
                if (repository.getWeatherFromCache(city.id) == null) {
                    transientError.value = null
                }
                val result = if (city.isCurrentLocation) {
                    refreshWeatherUseCase.refreshCurrentLocationWeather(allowInitialLocation = false)
                } else {
                    refreshWeatherUseCase.refreshCity(city.id, city.longitude, city.latitude)
                }
                result.onFailure { e ->
                    if (repository.getWeatherFromCache(city.id) == null) {
                        transientError.value = e.message ?: "获取天气数据失败"
                    }
                }
            } finally {
                endUiRefresh("fetchWeatherForCity", city)
            }
        }
    }

    /**
     * 首屏启动 / 错误页重试入口。
     *
     * 已有记住坐标时直接拉取天气（零定位耗时）；
     * 仅首次安装从未定位成功过时执行一次初始定位并记住坐标。
     */
    fun fetchWeather() {
        viewModelScope.launch {
            citiesLoadJob?.join()
            val refreshCity = selectedCityForRefresh()
            refreshLog("fetch_weather_start: selected=${selectedCityId.value}, ${refreshCity.refreshSummary()}")
            if (refreshCity != null && shouldSkipRefresh(refreshCity)) {
                refreshLog("fetch_weather_skip_fresh: ${refreshCity.refreshSummary()}")
                return@launch
            }
            performRefreshWithAnimation(
                city = refreshCity,
                source = "fetchWeather",
                allowInitialLocation = true,
                showFailure = true
            )
        }
    }

    /**
     * 用户手动下拉刷新。
     *
     * 首屏（当前定位城市）下拉是**唯一会主动触发重新定位**的入口；
     * 非定位城市直接拉取该城市天气。
     */
    fun refresh() {
        viewModelScope.launch {
            val refreshCity = selectedCityForRefresh()
            if (!tryBeginUiRefresh("manualRefresh", refreshCity)) return@launch
            val startTime = SystemClock.elapsedRealtime()
            try {
                if (refreshCity == null || refreshCity.isCurrentLocation) {
                    setRefreshPhase(RefreshPhase.Locating, "manualRefresh", refreshCity)
                    refreshLog("manual_refresh_current_location_start: ${refreshCity.refreshSummary()}")
                    val result = refreshWeatherUseCase.refreshCurrentLocationManual(
                        locationTimeoutMs = WeatherSyncManager.MANUAL_LOCATION_TIMEOUT_MS,
                        onFetchingWeather = {
                            setRefreshPhase(RefreshPhase.Fetching, "manualRefresh", refreshCity)
                        }
                    )

                    syncSavedCitiesAfterCurrentLocationUpdate()

                    when (result) {
                        is ManualRefreshResult.Success -> {
                            refreshLog("manual_refresh_location_success: ${result.locationName}")
                            setRefreshPhase(RefreshPhase.Success, "manualRefresh", refreshCity, "location=${result.locationName}")
                            keepPhaseVisible(startTime, REFRESH_MIN_VISIBLE_MS)
                            delay(REFRESH_SUCCESS_VISIBLE_MS)
                        }
                        is ManualRefreshResult.PoorSignal -> {
                            refreshLog("manual_refresh_poor_signal: hasWeather=${result.weather != null}")
                            setRefreshPhase(RefreshPhase.PoorSignal, "manualRefresh", refreshCity)
                            if (result.weather == null) {
                                showRefreshFailureIfNoCache(
                                    refreshCity,
                                    silent = false,
                                    message = "定位失败，请稍后重试"
                                )
                            }
                            delay(1500L)
                            if (result.weather != null) {
                                setRefreshPhase(RefreshPhase.Success, "manualRefresh", refreshCity)
                                delay(REFRESH_SUCCESS_VISIBLE_MS)
                            }
                        }
                        is ManualRefreshResult.Error -> {
                            refreshWarn("manual_refresh_error: message=${result.message}")
                            showRefreshFailureIfNoCache(refreshCity, silent = false, message = result.message)
                            setRefreshPhase(RefreshPhase.Failed, "manualRefresh", refreshCity, "message=${result.message}")
                            delay(REFRESH_FAILURE_VISIBLE_MS)
                        }
                    }
                } else {
                    setRefreshPhase(RefreshPhase.Fetching, "manualRefresh", refreshCity)
                    refreshLog("manual_refresh_run: ${refreshCity.refreshSummary()}")
                    val refreshed = runRefreshWithTimeout(refreshCity, silent = false, allowInitialLocation = false)

                    if (refreshed) {
                        setRefreshPhase(RefreshPhase.Success, "manualRefresh", refreshCity)
                        keepPhaseVisible(startTime, REFRESH_MIN_VISIBLE_MS)
                        delay(REFRESH_SUCCESS_VISIBLE_MS)
                    } else {
                        setRefreshPhase(RefreshPhase.Failed, "manualRefresh", refreshCity)
                        delay(REFRESH_FAILURE_VISIBLE_MS)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                refreshWarn("manual_refresh_failed: ${refreshCity.refreshSummary()}, message=${e.message}")
                Log.w(TAG, "refresh(): failed", e)
                showRefreshFailureIfNoCache(refreshCity, silent = false, message = "更新失败，请稍后重试")
                setRefreshPhase(RefreshPhase.Failed, "manualRefresh", refreshCity, "message=${e.message}")
                delay(REFRESH_FAILURE_VISIBLE_MS)
            } finally {
                setRefreshPhase(RefreshPhase.Idle, "manualRefresh", refreshCity)
                endUiRefresh("manualRefresh", refreshCity)
            }
        }
    }

    /**
     * App 从后台切回前台。
     *
     * 绝不触发定位，也绝不启动后台定位校准；仅当天气缓存过期时用已记住的坐标静默刷新天气。
     */
    fun onResume() {
        if (!_onboardingReady.value || _showOnboarding.value) {
            refreshLog("on_resume_skip: onboardingReady=${_onboardingReady.value}, showOnboarding=${_showOnboarding.value}")
            return
        }
        viewModelScope.launch {
            val startMs = SystemClock.elapsedRealtime()
            val selectedBefore = selectedCityId.value
            refreshLog("on_resume_start: selectedBefore=$selectedBefore")
            var cities = manageCityUseCase.getCities()
            val cachedLoc = locationManager.getCachedLocation()
            if (cachedLoc != null) {
                val currentIdx = cities.indexOfFirst { it.isCurrentLocation }
                if (currentIdx >= 0) {
                    val current = cities[currentIdx]
                    if (current.name != cachedLoc.name || current.longitude != cachedLoc.longitude || current.latitude != cachedLoc.latitude) {
                        cities = cities.toMutableList().apply {
                            this[currentIdx] = current.copy(name = cachedLoc.name, longitude = cachedLoc.longitude, latitude = cachedLoc.latitude)
                        }
                        manageCityUseCase.saveCities(cities)
                    }
                }
            }
            _savedCities.value = cities
            if (selectedBefore == null) {
                val defaultCity = CitySelectionPolicy.defaultCity(cities)
                if (defaultCity != null) {
                    navigation.selectCity(defaultCity.id)
                }
            }
            val refreshCity = selectedCityForRefresh()
            if (refreshCity != null && shouldSkipRefresh(refreshCity)) {
                refreshLog("on_resume_skip_fresh: elapsed=${elapsedSince(startMs)}ms, ${refreshCity.refreshSummary()}")
                return@launch
            }
            performRefreshWithAnimation(
                city = refreshCity,
                source = "onResume",
                allowInitialLocation = false
            )
        }
    }

    private suspend fun performRefreshWithAnimation(
        city: City?,
        source: String,
        minElapsedMs: Long = 500L,
        successDelayMs: Long = 300L,
        allowInitialLocation: Boolean = false,
        showFailure: Boolean = false
    ) {
        if (!tryBeginUiRefresh(source, city)) return
        val needsInitialLocation = allowInitialLocation &&
            (city == null || city.isCurrentLocation) &&
            !hasRememberedCurrentLocation(city)
        setRefreshPhase(
            if (needsInitialLocation) RefreshPhase.Locating else RefreshPhase.Fetching,
            source,
            city
        )
        try {
            val startTime = SystemClock.elapsedRealtime()
            refreshLog("perform_refresh_start: source=$source, allowInitialLocation=$allowInitialLocation, ${city.refreshSummary()}")
            val refreshed = runRefreshWithTimeout(city, silent = true, allowInitialLocation = allowInitialLocation)
            val elapsed = elapsedSince(startTime)
            refreshLog("perform_refresh_done: source=$source, refreshed=$refreshed, elapsed=${elapsed}ms, ${city.refreshSummary()}")
            if (refreshed) {
                setRefreshPhase(RefreshPhase.Success, source, city, "elapsed=${elapsed}ms")
                keepPhaseVisible(startTime, minElapsedMs)
                delay(successDelayMs)
            } else {
                keepPhaseVisible(startTime, minElapsedMs)
                if (showFailure) {
                    setRefreshPhase(RefreshPhase.Failed, source, city)
                    delay(REFRESH_FAILURE_VISIBLE_MS)
                }
            }
        } finally {
            setRefreshPhase(RefreshPhase.Idle, source, city)
            endUiRefresh(source, city)
        }
    }

    private suspend fun runRefreshWithTimeout(
        city: City?,
        silent: Boolean,
        allowInitialLocation: Boolean
    ): Boolean {
        val startMs = SystemClock.elapsedRealtime()
        val result = try {
            withTimeoutOrNull(REFRESH_MAX_ACTIVE_MS) {
                refreshSelectedWeather(city, silent, allowInitialLocation)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            refreshWarn("run_refresh_with_timeout_exception: elapsed=${elapsedSince(startMs)}ms, message=${e.message}")
            showRefreshFailureIfNoCache(city, silent, message = "更新失败，请稍后重试")
            false
        }
        if (result == null) {
            refreshWarn("run_refresh_with_timeout_timeout: elapsed=${elapsedSince(startMs)}ms")
            showRefreshFailureIfNoCache(city, silent, message = "更新超时，请稍后重试")
        }
        return result == true
    }

    private suspend fun refreshSelectedWeather(
        city: City?,
        silent: Boolean = false,
        allowInitialLocation: Boolean = false
    ): Boolean {
        return if (city != null && !city.isCurrentLocation) {
            val result = refreshWeatherUseCase.refreshCity(city.id, city.longitude, city.latitude)
            handleSyncResult(result, city, silent)
            result is SyncResult.Success
        } else {
            refreshCurrentLocationWeather(city, silent, allowInitialLocation)
        }
    }

    private suspend fun refreshCurrentLocationWeather(
        city: City?,
        silent: Boolean,
        allowInitialLocation: Boolean
    ): Boolean {
        transientError.value = null
        val result = refreshWeatherUseCase.refreshCurrentLocationWeather(
            allowInitialLocation = allowInitialLocation,
            onLocating = {
                setRefreshPhase(RefreshPhase.Locating, "refreshCurrentLocationWeather", city)
            },
            onFetchingWeather = {
                setRefreshPhase(RefreshPhase.Fetching, "refreshCurrentLocationWeather", city)
            }
        )
        val success = result is SyncResult.Success

        syncSavedCitiesAfterCurrentLocationUpdate()

        if (!success && !silent) {
            val errorMsg = (result as? SyncResult.Error)?.message ?: "获取天气数据失败，请稍后重试"
            val currentCity = _savedCities.value.find { it.isCurrentLocation }
            if (currentCity != null && repository.getWeatherFromCache(currentCity.id) == null) {
                transientError.value = errorMsg
            }
        }
        return success
    }

    private suspend fun syncSavedCitiesAfterCurrentLocationUpdate() {
        val freshCities = manageCityUseCase.getCities()
        _savedCities.value = freshCities
        val currentLocCity = freshCities.find { it.isCurrentLocation }
        if (currentLocCity != null && (selectedCityId.value == null || selectedCityId.value == WeatherSyncManager.CURRENT_LOCATION_ID)) {
            navigation.selectCity(currentLocCity.id)
        }
    }

    // ============ Result Handlers & Helpers ============

    private suspend fun handleSyncResult(
        result: SyncResult,
        city: City,
        silent: Boolean = false
    ) {
        if (result.getOrNull() == null) {
            val errorMsg = (result as? SyncResult.Error)?.message ?: "获取天气数据失败"
            if (!silent && repository.getWeatherFromCache(city.id) == null) {
                transientError.value = errorMsg
            }
        }
    }

    private suspend fun showRefreshFailureIfNoCache(city: City?, silent: Boolean, message: String) {
        if (silent) return
        val cityId = city?.id ?: _savedCities.value.find { it.isCurrentLocation }?.id ?: WeatherSyncManager.CURRENT_LOCATION_ID
        if (repository.getWeatherFromCache(cityId) == null) {
            transientError.value = message
        }
    }

    private fun selectedCityForRefresh(): City? {
        return CitySelectionPolicy.selectedCity(_savedCities.value, selectedCityId.value)
    }

    private fun hasRememberedCurrentLocation(city: City?): Boolean {
        if (locationManager.hasRememberedLocation()) return true
        val target = city ?: _savedCities.value.find { it.isCurrentLocation }
        return target != null && !target.isUnresolvedLocationPlaceholder()
    }

    private fun City.isUnresolvedLocationPlaceholder(): Boolean {
        if (!isCurrentLocation) return false
        if (locationManager.hasRememberedLocation()) return false
        return LocationManager.isDefaultCoordinate(longitude, latitude)
    }

    private suspend fun shouldSkipRefresh(city: City): Boolean {
        if (city.isUnresolvedLocationPlaceholder()) return false
        if (repository.getWeatherFromCache(city.id) == null) return false
        return refreshWeatherUseCase.isFreshEnough(city.id)
    }
}
