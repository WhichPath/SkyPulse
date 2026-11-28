package com.ridgecast.weather.model

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class DataIssue(
    val code: String,
    val source: String,
    val severity: String = "warning",
    val message: String,
    val localResolution: Boolean = false
)

@JsonClass(generateAdapter = true)
data class WeatherResponse(
    val status: String,
    val api_version: String? = null,
    val api_status: String? = null,
    val lang: String? = null,
    val unit: String? = null,
    val tzshift: Int? = null,
    val timezone: String? = null,
    val server_time: Long? = null,
    val location: List<Double>? = null,
    val result: WeatherResult? = null,
    /** 本次获取中产生的非预期行为/失败通告（空/null = 全部正常）。 */
    val dataIssues: List<DataIssue>? = null
)

@JsonClass(generateAdapter = true)
data class WeatherResult(
    val realtime: RealtimeWeather? = null,
    val minutely: MinutelyForecast? = null,
    val hourly: HourlyForecast? = null,
    val daily: DailyForecast? = null,
    @Json(name = "forecast_keypoint") val forecastKeypoint: String? = null,
    val alert: Alert? = null,
    /** 天文快照（太阳高度角/方位角、月相照度），驱动玻璃高光的物理光照。 */
    val astronomy: AstronomySnapshot? = null
)

/**
 * 天文快照。
 *
 * 数据来源优先级（v1.0.7）：
 * 1. **接口优先**：和风 `/v7/astronomy/solar-elevation-angle`（太阳高度角/方位角）
 *    与 `/v7/astronomy/moon`（月相被照亮比例）；
 * 2. **本地兜底**：接口不可用/返回异常值时，用本地 NOAA 太阳位置算法
 *    与 Meeus 月历算法重算（零网络，精度足够驱动 UI）。
 *
 * 字段为 null 即表示"该来源不可用"，由 [com.ridgecast.weather.ui.components.glass.rememberGlassLight]
 * 回落到本地计算。
 */
@JsonClass(generateAdapter = true)
data class AstronomySnapshot(
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    /** 太阳高度角（度）：地平线为 0，天顶为正。 */
    val solarElevationDegrees: Double? = null,
    /** 太阳方位角（度）：0 = 正北，90 = 正东。 */
    val solarAzimuthDegrees: Double? = null,
    /** 月亮被照亮比例 0..1。 */
    val moonIllumination: Double? = null,
    /** 月相名称（原始透传，用于诊断）。 */
    val moonPhaseName: String? = null,
    /** 采样时刻（UTC 毫秒）。 */
    val observedAtMillis: Long = 0L
)

@JsonClass(generateAdapter = true)
data class Alert(
    val status: String? = null,
    val content: List<AlertContent>? = null,
    /**
     * 数据归因/声明（来自和风 v1 响应 metadata.attributions）。
     * 官方要求：使用天气预警的产品必须完整展示其内容且不得修改，
     * 故此处原样透传，由 UI 逐条原样渲染。
     */
    val attributions: List<String>? = null
)

@JsonClass(generateAdapter = true)
data class AlertContent(
    val province: String? = null,
    val city: String? = null,
    val county: String? = null,
    val title: String? = null,
    val description: String? = null,
    val level: String? = null,
    val type: String? = null,
    val status: String? = null,
    val id: String? = null,
    val regionCode: String? = null,
    val areaCode: String? = null,
    val publishTime: Long? = null
)

fun List<AlertContent>.sortedByPublishTimeDescending(): List<AlertContent> {
    return sortedWith(
        compareByDescending<AlertContent> { it.publishTime ?: Long.MIN_VALUE }
            .thenBy { it.title.orEmpty() }
            .thenBy { it.id.orEmpty() }
    )
}

// ============ Realtime ============

@JsonClass(generateAdapter = true)
data class RealtimeWeather(
    val status: String? = null,
    val temperature: Double? = null,
    val humidity: Double? = null,
    val cloudrate: Double? = null,
    val skycon: String? = null,
    val visibility: Double? = null,
    val dswrf: Double? = null,
    val wind: Wind? = null,
    val pressure: Double? = null,
    val apparent_temperature: Double? = null,
    val precipitation: Precipitation? = null,
    val air_quality: AirQuality? = null,
    val life_index: LifeIndex? = null
)

@JsonClass(generateAdapter = true)
data class Wind(
    val speed: Double? = null,
    val direction: Double? = null,
    val gust: Double? = null,
    /**
     * 官方蒲福风级（和风 v1 `wind.scale`，0-12）。
     * 为 null 时 UI 回退到本地按风速换算。
     */
    val scale: Int? = null
)

@JsonClass(generateAdapter = true)
data class Precipitation(
    val local: PrecipitationLocal? = null,
    val nearest: PrecipitationNearest? = null
)

@JsonClass(generateAdapter = true)
data class PrecipitationLocal(
    val status: String? = null,
    val datasource: String? = null,
    val intensity: Double? = null
)

@JsonClass(generateAdapter = true)
data class PrecipitationNearest(
    val status: String? = null,
    val distance: Double? = null,
    val intensity: Double? = null
)

@JsonClass(generateAdapter = true)
data class AirQuality(
    val pm25: Double? = null,
    val pm10: Double? = null,
    val o3: Double? = null,
    val so2: Double? = null,
    val no2: Double? = null,
    val co: Double? = null,
    val aqi: AirQualityIndex? = null,
    val description: AirQualityDescription? = null,
    val primaryPollutant: String? = null,
    val healthEffect: String? = null,
    val healthAdviceGeneral: String? = null,
    val healthAdviceSensitive: String? = null,
    val pm25Unit: String? = null,
    val pm10Unit: String? = null,
    val o3Unit: String? = null,
    val so2Unit: String? = null,
    val no2Unit: String? = null,
    val coUnit: String? = null,
    val pm25Iaqi: Int? = null,
    val pm10Iaqi: Int? = null,
    val o3Iaqi: Int? = null,
    val so2Iaqi: Int? = null,
    val no2Iaqi: Int? = null,
    val coIaqi: Int? = null,
    /** 数据归因/声明（来自和风 v1 响应 metadata.attributions），需与空气质量数据共同展示。 */
    val attributions: List<String>? = null
)

@JsonClass(generateAdapter = true)
data class AirQualityIndex(
    val chn: Double? = null,
    val usa: Double? = null
)

@JsonClass(generateAdapter = true)
data class AirQualityDescription(
    val chn: String? = null,
    val usa: String? = null
)

@JsonClass(generateAdapter = true)
data class LifeIndex(
    val ultraviolet: LifeIndexItem? = null,
    val comfort: LifeIndexItem? = null
)

@JsonClass(generateAdapter = true)
data class LifeIndexItem(
    val index: String? = null,
    val desc: String? = null
)

// ============ Minutely ============

@JsonClass(generateAdapter = true)
data class MinutelyForecast(
    val status: String? = null,
    val datasource: String? = null,
    val precipitation_2h: List<Double>? = null,
    val precipitation: List<Double>? = null,
    val probability: List<Double>? = null,
    val description: String? = null,
    /**
     * 每个 5 分钟数据点对应的预报起始时间（ISO-8601，含时区）。
     * 来源：和风 /v7/minutely/5m 的 minutely[].fxTime。
     * 用于 UI 时间刻度，避免用本地 now 导致最多 5 分钟偏差。
     */
    val times: List<String>? = null
)

// ============ Hourly ============

@JsonClass(generateAdapter = true)
data class HourlyForecast(
    val status: String? = null,
    val description: String? = null,
    val precipitation: List<HourlyValue>? = null,
    val temperature: List<HourlyValue>? = null,
    val apparent_temperature: List<HourlyValue>? = null,
    val wind: List<HourlyWind>? = null,
    val gust: List<HourlyValue>? = null,
    val humidity: List<HourlyValue>? = null,
    val cloudrate: List<HourlyValue>? = null,
    val skycon: List<HourlySkycon>? = null,
    val pressure: List<HourlyValue>? = null,
    val visibility: List<HourlyValue>? = null,
    val dswrf: List<HourlyValue>? = null,
    // 逐时空气质量：来源 /airquality/v1/hourly（未来 24 小时）。
    // 与实况 AirQuality 同构 —— **只存原始观测量（分项浓度 + 单位）**，
    // 逐时 AQI 由 App 用 AqiCalculator 自算（官方逐时端点只给 qaqi/gb-defra，没有 us-epa）。
    val air_quality: HourlyAirQuality? = null,
    val life_index: HourlyLifeIndex? = null
)

@JsonClass(generateAdapter = true)
data class HourlyAirQuality(
    val pm25: List<HourlyValue>? = null,
    val pm10: List<HourlyValue>? = null,
    val o3: List<HourlyValue>? = null,
    val so2: List<HourlyValue>? = null,
    val no2: List<HourlyValue>? = null,
    val co: List<HourlyValue>? = null,
    /** 逐时 AQI（可选）：数据源直接给的就用；没有则由分项浓度自算。 */
    val aqi: List<HourlyAqiValue>? = null,
    val pm25Unit: String? = null,
    val pm10Unit: String? = null,
    val o3Unit: String? = null,
    val so2Unit: String? = null,
    val no2Unit: String? = null,
    val coUnit: String? = null
)

@JsonClass(generateAdapter = true)
data class HourlyAqiValue(
    val datetime: String? = null,
    val value: AirQualityIndex? = null,
    /** 官方逐时 AQI 的等级文案（如「良」）；本地自算时为 null。 */
    val category: String? = null
)

@JsonClass(generateAdapter = true)
data class HourlyLifeIndex(
    val ultraviolet: List<HourlyUvItem>? = null
)

@JsonClass(generateAdapter = true)
data class HourlyUvItem(
    val datetime: String? = null,
    val index: String? = null,
    val desc: String? = null
)

@JsonClass(generateAdapter = true)
data class HourlyValue(
    val datetime: String? = null,
    val value: Double? = null,
    val probability: Double? = null
)

@JsonClass(generateAdapter = true)
data class HourlyWind(
    val datetime: String? = null,
    val speed: Double? = null,
    val direction: Double? = null,
    /** 官方蒲福风级（和风 v1 `wind.scale`），为 null 时回退本地换算 */
    val scale: Int? = null
)

@JsonClass(generateAdapter = true)
data class HourlySkycon(
    val datetime: String? = null,
    val value: String? = null
)

// ============ Daily ============

@JsonClass(generateAdapter = true)
data class DailyForecast(
    val status: String? = null,
    val astro: List<DailyAstro>? = null,
    val precipitation: List<DailyPrecipitation>? = null,
    val temperature: List<DailyTemperature>? = null,
    val temperature_08h_20h: List<DailyTemperature>? = null,
    val temperature_20h_32h: List<DailyTemperature>? = null,
    val wind: List<DailyWind>? = null,
    val wind_08h_20h: List<DailyWind>? = null,
    val wind_20h_32h: List<DailyWind>? = null,
    val humidity: List<DailyValue>? = null,
    val cloudrate: List<DailyValue>? = null,
    val pressure: List<DailyValue>? = null,
    val visibility: List<DailyValue>? = null,
    val dswrf: List<DailyValue>? = null,
    val skycon: List<DailySkycon>? = null,
    val skycon_08h_20h: List<DailySkycon>? = null,
    val skycon_20h_32h: List<DailySkycon>? = null,
    // 逐日同样不含空气质量（与逐时同理：端点存在但未接入）
    val life_index: DailyLifeIndex? = null
)

@JsonClass(generateAdapter = true)
data class DailyAstro(
    val date: String? = null,
    val sunrise: AstroTime? = null,
    val sunset: AstroTime? = null,
    val moonrise: AstroTime? = null,
    val moonset: AstroTime? = null,
    val moonPhase: String? = null,
    /** 正午（太阳上中天）时刻 */
    val solarNoon: AstroTime? = null,
    /** 子夜（太阳下中天）时刻 */
    val solarMidnight: AstroTime? = null,
    /** 民用晨光始 */
    val civilDawn: AstroTime? = null,
    /** 民用暮光终 */
    val civilDusk: AstroTime? = null,
    /** 天文晨光始 */
    val astronomicalDawn: AstroTime? = null,
    /** 天文暮光终 */
    val astronomicalDusk: AstroTime? = null,
    /** 航海晨光始 */
    val nauticalDawn: AstroTime? = null,
    /** 航海暮光终 */
    val nauticalDusk: AstroTime? = null,
    /** 月亮上中天时刻 */
    val moonTransit: AstroTime? = null,
    /** 月亮下中天时刻 */
    val moonUnderfoot: AstroTime? = null
)

@JsonClass(generateAdapter = true)
data class AstroTime(
    val time: String? = null
)

@JsonClass(generateAdapter = true)
data class DailyPrecipitation(
    val date: String? = null,
    val max: Double? = null,
    val min: Double? = null,
    val avg: Double? = null,
    val probability: Double? = null
)

@JsonClass(generateAdapter = true)
data class DailyTemperature(
    val date: String? = null,
    val max: Double? = null,
    val min: Double? = null,
    val avg: Double? = null
)

@JsonClass(generateAdapter = true)
data class DailyWind(
    val date: String? = null,
    val max: Wind? = null,
    val min: Wind? = null,
    val avg: Wind? = null
)

@JsonClass(generateAdapter = true)
data class DailyValue(
    val date: String? = null,
    val max: Double? = null,
    val min: Double? = null,
    val avg: Double? = null
)

@JsonClass(generateAdapter = true)
data class DailySkycon(
    val date: String? = null,
    val value: String? = null
)

@JsonClass(generateAdapter = true)
data class DailyLifeIndex(
    val ultraviolet: List<LifeIndexDay>? = null
)

@JsonClass(generateAdapter = true)
data class LifeIndexDay(
    val date: String? = null,
    val index: String? = null,
    val desc: String? = null
)
