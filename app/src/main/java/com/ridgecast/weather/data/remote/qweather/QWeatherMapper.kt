package com.ridgecast.weather.data.remote.qweather

import com.ridgecast.weather.model.Alert
import com.ridgecast.weather.model.AlertContent
import com.ridgecast.weather.model.AirQuality
import com.ridgecast.weather.model.AirQualityDescription
import com.ridgecast.weather.model.AirQualityIndex
import com.ridgecast.weather.model.AstronomySnapshot
import com.ridgecast.weather.model.AstroTime
import com.ridgecast.weather.model.DailyAstro
import com.ridgecast.weather.model.DailyForecast
import com.ridgecast.weather.model.DailyLifeIndex
import com.ridgecast.weather.model.DailyPrecipitation
import com.ridgecast.weather.model.DailySkycon
import com.ridgecast.weather.model.DailyTemperature
import com.ridgecast.weather.model.DailyValue
import com.ridgecast.weather.model.DailyWind
import com.ridgecast.weather.model.HourlyAirQuality
import com.ridgecast.weather.model.HourlyAqiValue
import com.ridgecast.weather.model.HourlyForecast
import com.ridgecast.weather.model.HourlyLifeIndex
import com.ridgecast.weather.model.HourlySkycon
import com.ridgecast.weather.model.HourlyUvItem
import com.ridgecast.weather.model.HourlyValue
import com.ridgecast.weather.model.HourlyWind
import com.ridgecast.weather.model.LifeIndex
import com.ridgecast.weather.model.LifeIndexDay
import com.ridgecast.weather.model.LifeIndexItem
import com.ridgecast.weather.model.MinutelyForecast
import com.ridgecast.weather.model.Precipitation
import com.ridgecast.weather.model.PrecipitationLocal
import com.ridgecast.weather.model.RealtimeWeather
import com.ridgecast.weather.model.WeatherResponse
import com.ridgecast.weather.model.WeatherResult
import com.ridgecast.weather.model.Wind
import com.ridgecast.weather.model.sortedByPublishTimeDescending
import com.ridgecast.weather.util.AqiCalculator
import com.ridgecast.weather.util.ChinaAqiConverter
import com.ridgecast.weather.util.WeatherUtils
import java.util.Calendar
import java.util.TimeZone

/**
 * 和风天气响应 -> 现有 WeatherResponse (彩云格式) 映射器。
 *
 * 保留彩云的 skycon 字符串体系作为 UI 层的内部抽象，
 * 和风的 icon 天气码在此处统一转换为 skycon，UI 层无需任何改动。
 *
 * 单位转换规则（和风 v1 -> 彩云）：
 * - 湿度：小数(0-1) -> 小数(0-1)，无需转换
 * - 云量：小数(0-1) -> 小数(0-1)，无需转换
 * - 气压：hPa -> Pa，乘以 100
 * - 能见度：m -> m，无需转换
 * - 风速：m/s -> km/h，乘以 3.6
 * - 温度：°C -> °C，无需转换
 * - 降水概率：小数(0-1) -> 百分比(0-100)，乘以 100
 *
 * 注意：分钟降水(minutely)仍使用 v7 API（和风无 v1 版本），其字段为字符串类型。
 */
object QWeatherMapper {

    // ============ 主映射入口 ============

    fun mapToWeatherResponse(
        now: QWeatherV1NowResponse?,
        daily: QWeatherV1DailyResponse?,
        hourly: QWeatherV1HourlyResponse?,
        minutely: QWeatherMinutelyResponse?,
        warning: QWeatherWarningResponse?,
        air: QWeatherAirResponse?,
        airHourly: QWeatherAirHourlyResponse? = null,
        astronomySolar: QWeatherSolarElevationResponse? = null,
        astronomyMoon: QWeatherAstronomyMoonResponse? = null,
        longitude: Double,
        latitude: Double,
        dataIssues: List<com.ridgecast.weather.model.DataIssue> = emptyList()
    ): WeatherResponse {
        val tzOffsetSeconds = TimeZone.getDefault().rawOffset / 1000

        val realtime = mapRealtimeV1(now, air)
        val minutelyForecast = mapMinutely(minutely)
        val dailyForecast = mapDailyV1(daily)
        val hourlyForecast = mapHourlyV1(hourly, dailyForecast?.astro, mapAirHourly(airHourly))
        val alert = mapWarning(warning)
        val astronomy = mapAstronomy(
            solar = astronomySolar,
            moon = astronomyMoon,
            longitude = longitude,
            latitude = latitude
        )

        return WeatherResponse(
            status = "ok",
            api_version = "qweather",
            lang = "zh_CN",
            unit = "metric",
            tzshift = tzOffsetSeconds,
            timezone = TimeZone.getDefault().id,
            server_time = System.currentTimeMillis() / 1000,
            location = listOf(longitude, latitude),
            result = WeatherResult(
                realtime = realtime,
                minutely = minutelyForecast,
                hourly = hourlyForecast,
                daily = dailyForecast,
                forecastKeypoint = minutelyForecast?.description,
                alert = alert,
                astronomy = astronomy
            ),
            dataIssues = dataIssues.takeIf { it.isNotEmpty() }
        )
    }

    // ============ 天文（玻璃高光光源） ============

    /**
     * 归一化天文快照。
     *
     * 和风天文端点把数值以**字符串**返回，错误时也可能返回非数值内容，
     * 因此这里一律用 [String.toDoubleOrNull] 严格解析；任何一项解析失败
     * 都只置空该字段（不抛错），由 UI 回落到本地 NOAA / Meeus 算法。
     */
    private fun mapAstronomy(
        solar: QWeatherSolarElevationResponse?,
        moon: QWeatherAstronomyMoonResponse?,
        longitude: Double,
        latitude: Double
    ): AstronomySnapshot? {
        val solarOk = solar?.code == "200"
        val moonOk = moon?.code == "200"
        if (!solarOk && !moonOk) return null

        val solarElevation = if (solarOk) solar?.solarElevationAngle?.toDoubleOrNull() else null
        val solarAzimuth = if (solarOk) solar?.solarAzimuthAngle?.toDoubleOrNull() else null

        // 月相：取当前小时对应的那一条
        val currentHour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val phaseEntry = moon?.moonPhase?.minByOrNull { entry ->
            val hour = entry.fxTime
                ?.substringAfter("T")
                ?.substringBefore(":")
                ?.toIntOrNull()
                ?: Int.MAX_VALUE
            kotlin.math.abs(hour - currentHour)
        }
        val illuminationPercent = if (moonOk) phaseEntry?.illumination?.toDoubleOrNull() else null
        val moonIllumination = illuminationPercent?.let { (it / 100.0).coerceIn(0.0, 1.0) }

        if (solarElevation == null && solarAzimuth == null && moonIllumination == null) {
            return null
        }

        return AstronomySnapshot(
            latitude = latitude,
            longitude = longitude,
            solarElevationDegrees = solarElevation,
            solarAzimuthDegrees = solarAzimuth,
            moonIllumination = moonIllumination,
            moonPhaseName = phaseEntry?.name,
            observedAtMillis = System.currentTimeMillis()
        )
    }

    // ============ Realtime (实况, v1 API) ============

    private fun mapRealtimeV1(
        now: QWeatherV1NowResponse?,
        air: QWeatherAirResponse?
    ): RealtimeWeather? {
        if (now?.condition == null) return null
        // v1 实况自带 uvIndex，无需从逐日预报提取
        val uvStr = now.uvIndex?.toInt()?.toString()
        return RealtimeWeather(
            status = "ok",
            temperature = now.temperature?.value,
            humidity = now.humidity, // 已是 [0,1]
            cloudrate = now.cloudCover, // 已是 [0,1]
            skycon = iconToSkycon(now.condition?.code),
            visibility = now.visibility?.value, // 已是 m
            dswrf = null,
            wind = Wind(
                speed = now.wind?.speed?.value?.times(3.6), // m/s -> km/h
                direction = now.wind?.direction?.degree,
                gust = now.windGust?.value?.times(3.6), // m/s -> km/h
                scale = now.wind?.scale?.toInt() // 官方蒲福风级
            ),
            pressure = now.pressure?.value?.times(100.0), // hPa -> Pa
            apparent_temperature = now.feelsLike?.value,
            precipitation = Precipitation(
                local = PrecipitationLocal(
                    status = "ok",
                    datasource = "qweather",
                    intensity = now.precipitation?.intensity?.value // mm/h
                )
            ),
            air_quality = mapAirQuality(air),
            life_index = if (uvStr != null) {
                LifeIndex(
                    ultraviolet = LifeIndexItem(index = uvStr, desc = uvDescription(uvStr)),
                    comfort = null
                )
            } else null
        )
    }

    // ============ Air Quality (空气质量) ============

    internal fun mapAirQuality(air: QWeatherAirResponse?): AirQuality? {
        if (air == null) return null
        val indexes = air.indexes
        val pollutants = air.pollutants ?: emptyList()
        if (indexes.isNullOrEmpty() && pollutants.isEmpty()) return null

        fun pollutantValue(code: String): Double? =
            pollutants.firstOrNull { it.code == code }?.concentration?.value

        fun pollutantUnit(code: String, defaultUnit: String): String {
            val raw = pollutants.firstOrNull { it.code == code }?.concentration?.unit?.trim()
            return when {
                raw.isNullOrBlank() -> defaultUnit
                raw.equals("ug/m3", ignoreCase = true) ||
                    raw.equals("ug/m³", ignoreCase = true) ||
                    raw.equals("μg/m3", ignoreCase = true) ||
                    raw.equals("µg/m3", ignoreCase = true) ||
                    raw.equals("µg/m³", ignoreCase = true) -> "μg/m³"
                raw.equals("mg/m3", ignoreCase = true) || raw.equals("mg/m³", ignoreCase = true) -> "mg/m³"
                raw.equals("ppb", ignoreCase = true) -> "ppb"
                raw.equals("ppm", ignoreCase = true) -> "ppm"
                else -> raw
            }
        }

        val pm25 = pollutantValue("pm2p5")
        val pm10 = pollutantValue("pm10")
        val o3 = pollutantValue("o3")
        val so2 = pollutantValue("so2")
        val no2 = pollutantValue("no2")
        val co = pollutantValue("co")

        val pm25Unit = pollutantUnit("pm2p5", "μg/m³")
        val pm10Unit = pollutantUnit("pm10", "μg/m³")
        val o3Unit = pollutantUnit("o3", "μg/m³")
        val so2Unit = pollutantUnit("so2", "μg/m³")
        val no2Unit = pollutantUnit("no2", "μg/m³")
        val coUnit = pollutantUnit("co", "mg/m³")

        // 统一使用本地美国 EPA 标准算法基于基础污染物客观浓度与实际单位计算 AQI
        val localAqi = AqiCalculator.calculate(
            pm25 = pm25,
            pm10 = pm10,
            o3 = o3,
            no2 = no2,
            so2 = so2,
            co = co,
            o3Unit = o3Unit,
            no2Unit = no2Unit,
            so2Unit = so2Unit,
            coUnit = coUnit
        )

        val usEpa = indexes?.firstOrNull { it.code == "us-epa" }
        val chnIndex = indexes?.firstOrNull { it.code == "qaqi" }
            ?: indexes?.firstOrNull { it.code != "us-epa" }

        val aqiValue = localAqi?.aqi?.toDouble() ?: usEpa?.aqi ?: chnIndex?.aqi
        val category = localAqi?.category ?: usEpa?.category ?: chnIndex?.category
        val primary = localAqi?.primaryPollutant ?: (chnIndex ?: usEpa)?.primaryPollutant?.name

        // 分项仅采集客观浓度数据，分项 IAQI 统一基于美国 EPA 标准计算确定颜色
        val pm25Iaqi = localAqi?.individualAqi?.get("PM2.5") ?: AqiCalculator.calculatePm25Aqi(pm25)
        val pm10Iaqi = localAqi?.individualAqi?.get("PM10") ?: AqiCalculator.calculatePm10Aqi(pm10)
        val o3Iaqi = localAqi?.individualAqi?.get("O₃") ?: AqiCalculator.calculateO3Aqi(o3, o3Unit)
        val so2Iaqi = localAqi?.individualAqi?.get("SO₂") ?: AqiCalculator.calculateSo2Aqi(so2, so2Unit)
        val no2Iaqi = localAqi?.individualAqi?.get("NO₂") ?: AqiCalculator.calculateNo2Aqi(no2, no2Unit)
        val coIaqi = localAqi?.individualAqi?.get("CO") ?: AqiCalculator.calculateCoAqi(co, coUnit)

        return AirQuality(
            pm25 = pm25,
            pm10 = pm10,
            o3 = o3,
            so2 = so2,
            no2 = no2,
            co = co,
            aqi = if (aqiValue != null) AirQualityIndex(
                chn = aqiValue,
                usa = aqiValue
            ) else null,
            description = if (category != null) AirQualityDescription(
                chn = category,
                usa = category
            ) else null,
            primaryPollutant = primary,
            healthEffect = null,
            healthAdviceGeneral = null,
            healthAdviceSensitive = null,
            pm25Unit = pm25Unit,
            pm10Unit = pm10Unit,
            o3Unit = o3Unit,
            so2Unit = so2Unit,
            no2Unit = no2Unit,
            coUnit = coUnit,
            pm25Iaqi = pm25Iaqi,
            pm10Iaqi = pm10Iaqi,
            o3Iaqi = o3Iaqi,
            so2Iaqi = so2Iaqi,
            no2Iaqi = no2Iaqi,
            coIaqi = coIaqi,
            attributions = air.metadata?.attributions?.filter { it.isNotBlank() }
        )
    }

    /**
     * 逐时 AQI 回退时可接受的官方指数代码，按优先级排列。
     *
     * 和风「中国空气质量说明」明确：**空气质量预报不提供污染物详细数据**，
     * 国内逐时响应只有 `indexes`（通常是 `cn-mee-1h` / `cn-mee`），
     * `pollutants` 为空。此时必须直接使用 `indexes[].aqi`，否则整行无数据。
     *
     * 仅收录 **0-500 量表** 的指数；QAQI(0-10)、DAQI(1-10)、EAQI(1-6)、
     * AQHI(1-10+) 等与逐时行的 0-500 色阶不兼容，不能直接塞进来。
     */
    private val HOURLY_AQI_INDEX_PRIORITY = listOf(
        "cn-mee-1h", // 中国 AQI-1H（逐时首选）
        "cn-mee",    // 中国 AQI
        "us-epa",    // 美国 AQI
        "us-epa-nc", // 美国 NowCast
        "mo-smg",    // 中国澳门 AQI
        "tw-me",     // 中国台湾省 AQI
        "kr-moe",    // 韩国 CAI
        "th-pcd",    // 泰国 AQI
        "sg-nea"     // 新加坡 PSI
    )

    /**
     * 逐小时空气质量（/airquality/v1/hourly，未来 24 小时）。
     *
     * 两种上游形态：
     * 1. **全球多数地区**：返回 `pollutants`（分项浓度 + 单位），
     *    逐时 AQI 由 App 用本地 US EPA 算法自算（官方逐时 indexes 通常没有 us-epa）；
     * 2. **中国**：官方明确「空气质量预报中不支持污染物的详细数据」，
     *    只返回 `indexes`（cn-mee / cn-mee-1h），没有 `pollutants`。
     *    此时直接映射官方逐时 AQI，否则会出现「开关打开只有一条空行」。
     */
    internal fun mapAirHourly(air: QWeatherAirHourlyResponse?): HourlyAirQuality? {
        val hours = air?.hours ?: return null
        if (hours.isEmpty()) return null

        fun series(code: String): List<HourlyValue>? {
            val values = hours.map { hour ->
                hour.pollutants?.firstOrNull { it.code == code }?.concentration?.value
            }
            return if (values.all { it == null }) null
            else values.mapIndexed { i, v -> HourlyValue(datetime = hours[i].forecastTime, value = v) }
        }

        // 单位按第一个有值的污染物取（同一端点内各小时单位一致）
        fun unitOf(code: String, defaultUnit: String): String {
            val raw = hours.asSequence()
                .mapNotNull { it.pollutants?.firstOrNull { p -> p.code == code }?.concentration?.unit?.trim() }
                .firstOrNull { it.isNotBlank() }
                ?: return defaultUnit
            return when {
                raw.equals("ug/m3", ignoreCase = true) ||
                    raw.equals("ug/m³", ignoreCase = true) ||
                    raw.equals("μg/m3", ignoreCase = true) ||
                    raw.equals("µg/m3", ignoreCase = true) ||
                    raw.equals("µg/m³", ignoreCase = true) -> "μg/m³"
                raw.equals("mg/m3", ignoreCase = true) || raw.equals("mg/m³", ignoreCase = true) -> "mg/m³"
                raw.equals("ppb", ignoreCase = true) -> "ppb"
                raw.equals("ppm", ignoreCase = true) -> "ppm"
                else -> raw
            }
        }

        val pm25 = series("pm2p5")
        val pm10 = series("pm10")
        val o3 = series("o3")
        val so2 = series("so2")
        val no2 = series("no2")
        val co = series("co")
        val hasPollutants = listOfNotNull(pm25, pm10, o3, so2, no2, co).isNotEmpty()

        // 中国区预报没有 pollutants，只能回退到官方 indexes。
        // 非中国区仍优先用分项浓度自算，保持与实况卡同一套 US EPA 口径。
        val officialAqi = if (hasPollutants) {
            null
        } else {
            hours.map { hour ->
                val index = HOURLY_AQI_INDEX_PRIORITY.firstNotNullOfOrNull { code ->
                    hour.indexes?.firstOrNull { it.code == code && it.aqi != null }
                }
                if (index?.aqi == null) {
                    HourlyAqiValue(datetime = hour.forecastTime, value = null)
                } else {
                    val isChina = index.code?.startsWith("cn-") == true
                    // 中国区只有 AQI + 首要污染物，没有分项浓度：
                    // 用中国标准反推首要污染物浓度，再走 US EPA 公式得到美国 AQI。
                    val convertedUs = if (isChina) {
                        ChinaAqiConverter.toUsAqi(
                            chinaAqi = index.aqi,
                            primaryPollutantCode = index.primaryPollutant?.code,
                            hourly = index.code == "cn-mee-1h"
                        )
                    } else null
                    HourlyAqiValue(
                        datetime = hour.forecastTime,
                        value = when {
                            isChina -> AirQualityIndex(
                                chn = index.aqi,
                                usa = convertedUs?.toDouble()
                            )
                            index.code?.startsWith("us-") == true ->
                                AirQualityIndex(usa = index.aqi)
                            else -> AirQualityIndex(chn = index.aqi)
                        },
                        // 换算成美国 AQI 后，等级文案交给 UI 的美标阈值；
                        // 换算失败时保留官方中文等级。
                        category = if (isChina && convertedUs != null) null else index.category
                    )
                }
            }.takeIf { values -> values.any { it.value != null } }
        }

        if (!hasPollutants && officialAqi == null) return null

        return HourlyAirQuality(
            pm25 = pm25,
            pm10 = pm10,
            o3 = o3,
            so2 = so2,
            no2 = no2,
            co = co,
            aqi = officialAqi,
            pm25Unit = unitOf("pm2p5", "μg/m³"),
            pm10Unit = unitOf("pm10", "μg/m³"),
            o3Unit = unitOf("o3", "μg/m³"),
            so2Unit = unitOf("so2", "μg/m³"),
            no2Unit = unitOf("no2", "μg/m³"),
            coUnit = unitOf("co", "mg/m³")
        )
    }

    // ============ Minutely (分钟级降水) ============
    private fun mapMinutely(minutely: QWeatherMinutelyResponse?): MinutelyForecast? {
        val items = minutely?.minutely ?: return null
        val precipList = items.mapNotNull { it.precip?.toDoubleOrNull() }
        if (precipList.isEmpty()) return null

        // 保留每个 5 分钟数据点的 fxTime，供 UI 做准确的时间刻度
        val timeList = items.mapNotNull { it.fxTime }

        return MinutelyForecast(
            status = "ok",
            datasource = "qweather",
            precipitation_2h = precipList,
            precipitation = precipList,
            probability = null,
            description = minutely.summary,
            times = timeList.takeIf { it.size == precipList.size }
        )
    }

    // ============ Hourly (逐小时) ============

    // ============ Hourly (逐小时, v1 API) ============

    private fun mapHourlyV1(
        hourly: QWeatherV1HourlyResponse?,
        astro: List<DailyAstro>? = null,
        airQuality: HourlyAirQuality? = null
    ): HourlyForecast? {
        val items = hourly?.hours ?: return null
        if (items.isEmpty()) return null

        // v1 hourly 自带真实逐小时 UV 指数
        val hourlyUv = items.map { hour ->
            val uvStr = hour.uvIndex?.toInt()?.toString()
            HourlyUvItem(
                datetime = hour.forecastTime,
                index = uvStr,
                desc = uvDescription(uvStr)
            )
        }

        return HourlyForecast(
            status = "ok",
            description = null,
            precipitation = items.map {
                HourlyValue(
                    datetime = it.forecastTime,
                    value = it.precipitation?.amount?.value,
                    probability = it.precipitation?.probability?.times(100.0)
                )
            },
            temperature = items.map {
                HourlyValue(datetime = it.forecastTime, value = it.temperature?.value)
            },
            apparent_temperature = items.map {
                HourlyValue(datetime = it.forecastTime, value = it.feelsLike?.value)
            },
            wind = items.map {
                HourlyWind(
                    datetime = it.forecastTime,
                    speed = it.wind?.speed?.value?.times(3.6), // m/s -> km/h
                    direction = it.wind?.direction?.degree,
                    scale = it.wind?.scale?.toInt()
                )
            },
            gust = items.map {
                HourlyValue(datetime = it.forecastTime, value = it.windGust?.value?.times(3.6))
            },
            humidity = items.map {
                HourlyValue(datetime = it.forecastTime, value = it.humidity)
            },
            cloudrate = items.map {
                HourlyValue(datetime = it.forecastTime, value = it.cloudCover)
            },
            skycon = items.map {
                val isDay = WeatherUtils.isHourlyDay(it.forecastTime, astro)
                HourlySkycon(
                    datetime = it.forecastTime,
                    value = iconToSkycon(it.condition?.code, isDay)
                )
            },
            pressure = items.map {
                HourlyValue(datetime = it.forecastTime, value = it.pressure?.value?.times(100.0))
            },
            visibility = items.map {
                HourlyValue(datetime = it.forecastTime, value = it.visibility?.value)
            },
            dswrf = null,
            air_quality = airQuality,
            life_index = HourlyLifeIndex(ultraviolet = hourlyUv)
        )
    }

    // ============ Daily (逐日, v1 API) ============

    private fun mapDailyV1(daily: QWeatherV1DailyResponse?): DailyForecast? {
        val items = daily?.days ?: return null
        if (items.isEmpty()) return null

        return DailyForecast(
            status = "ok",
            astro = items.map {
                val date = it.forecastStartTime?.substringBefore("T")
                val astro = it.astro
                DailyAstro(
                    date = date,
                    sunrise = AstroTime(time = extractTime(astro?.sunrise)),
                    sunset = AstroTime(time = extractTime(astro?.sunset)),
                    moonrise = AstroTime(time = extractTime(astro?.moonrise)),
                    moonset = AstroTime(time = extractTime(astro?.moonset)),
                    moonPhase = astro?.moonPhase,
                    solarNoon = AstroTime(time = extractTime(astro?.solarNoon)),
                    solarMidnight = AstroTime(time = extractTime(astro?.solarMidnight)),
                    civilDawn = AstroTime(time = extractTime(astro?.civilDawn)),
                    civilDusk = AstroTime(time = extractTime(astro?.civilDusk)),
                    astronomicalDawn = AstroTime(time = extractTime(astro?.astronomicalDawn)),
                    astronomicalDusk = AstroTime(time = extractTime(astro?.astronomicalDusk)),
                    nauticalDawn = AstroTime(time = extractTime(astro?.nauticalDawn)),
                    nauticalDusk = AstroTime(time = extractTime(astro?.nauticalDusk)),
                    moonTransit = AstroTime(time = extractTime(astro?.moonTransit)),
                    moonUnderfoot = AstroTime(time = extractTime(astro?.moonUnderfoot))
                )
            },
            precipitation = items.map {
                val date = it.forecastStartTime?.substringBefore("T")
                val dayPrecip = it.daytime?.precipitation
                DailyPrecipitation(
                    date = date,
                    max = dayPrecip?.amount?.value,
                    min = dayPrecip?.amount?.value,
                    avg = dayPrecip?.amount?.value,
                    probability = dayPrecip?.probability?.times(100.0)
                )
            },
            temperature = items.map {
                val date = it.forecastStartTime?.substringBefore("T")
                DailyTemperature(
                    date = date,
                    max = it.temperatureMax?.value,
                    min = it.temperatureMin?.value,
                    avg = it.temperatureAvg?.value
                )
            },
            temperature_08h_20h = null,
            temperature_20h_32h = null,
            wind = items.map {
                val date = it.forecastStartTime?.substringBefore("T")
                DailyWind(
                    date = date,
                    max = Wind(
                        speed = it.daytime?.wind?.speed?.value?.times(3.6),
                        direction = it.daytime?.wind?.direction?.degree
                    ),
                    min = Wind(
                        speed = it.nighttime?.wind?.speed?.value?.times(3.6),
                        direction = it.nighttime?.wind?.direction?.degree
                    ),
                    avg = null
                )
            },
            wind_08h_20h = null,
            wind_20h_32h = null,
            humidity = items.map {
                val date = it.forecastStartTime?.substringBefore("T")
                val dayH = it.daytime?.humidity
                val nightH = it.nighttime?.humidity
                DailyValue(
                    date = date,
                    max = dayH,
                    min = nightH,
                    avg = if (dayH != null && nightH != null) (dayH + nightH) / 2.0 else null
                )
            },
            cloudrate = items.map {
                val date = it.forecastStartTime?.substringBefore("T")
                val dayC = it.daytime?.cloudCover
                val nightC = it.nighttime?.cloudCover
                DailyValue(
                    date = date,
                    max = dayC,
                    min = nightC,
                    avg = if (dayC != null && nightC != null) (dayC + nightC) / 2.0 else null
                )
            },
            pressure = null,
            visibility = null,
            dswrf = null,
            skycon = items.map {
                val date = it.forecastStartTime?.substringBefore("T")
                DailySkycon(date = date, value = iconToSkycon(it.daytime?.condition?.code))
            },
            skycon_08h_20h = items.map {
                val date = it.forecastStartTime?.substringBefore("T")
                DailySkycon(date = date, value = iconToSkycon(it.daytime?.condition?.code))
            },
            skycon_20h_32h = items.map {
                val date = it.forecastStartTime?.substringBefore("T")
                DailySkycon(date = date, value = iconToSkycon(it.nighttime?.condition?.code, isDay = false))
            },
            // 逐日空气质量端点（/airquality/v1/daily）存在但本项目未接入，
            // 模型里也没有该字段
            life_index = DailyLifeIndex(
                ultraviolet = items.map {
                    val date = it.forecastStartTime?.substringBefore("T")
                    LifeIndexDay(
                        date = date,
                        index = it.uvIndexMax?.toInt()?.toString(),
                        desc = null
                    )
                }
            )
        )
    }

    // ============ Warning (天气预警) ============

    private fun mapWarning(warning: QWeatherWarningResponse?): Alert? {
        // 归因声明即使在无预警时也需随响应透传，供 UI 原样展示
        val attributions = warning?.metadata?.attributions?.filter { it.isNotBlank() }
        val alerts = warning?.alerts
            ?: return Alert(status = "ok", content = emptyList(), attributions = attributions)
        val contents = alerts.map { alert ->
            AlertContent(
                province = null,
                city = alert.senderName,
                county = null,
                title = alert.headline ?: alert.eventType?.name,
                description = alert.description,
                level = alert.color?.code ?: alert.severity ?: "",
                type = alert.eventType?.code ?: alert.icon,
                status = "active",
                id = alert.id,
                regionCode = null,
                areaCode = null,
                publishTime = parseIsoTimeToEpoch(alert.issuedTime)
            )
        }.sortedByPublishTimeDescending()

        return Alert(status = "ok", content = contents, attributions = attributions)
    }

    /**
     * 将 ISO 8601 时间字符串（如 "2025-10-24T11:19+08:00"）转换为 Unix 时间戳（秒）。
     */
    private fun parseIsoTimeToEpoch(isoTime: String?): Long? {
        if (isoTime.isNullOrBlank()) return null
        return try {
            val sdf = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mmXXX", java.util.Locale.getDefault())
            sdf.timeZone = java.util.TimeZone.getTimeZone("UTC")
            sdf.parse(isoTime)?.time?.div(1000)
        } catch (e: Exception) {
            null
        }
    }

    // ============ 天气码 -> Skycon 映射 ============

    /** 从 v1 ISO 时间（如 "2024-08-11T04:22Z" 或 "2024-08-11T12:22+08:00"）中提取 "HH:mm"。 */
    private fun extractTime(isoTime: String?): String? {
        if (isoTime.isNullOrBlank()) return null
        val tIndex = isoTime.indexOf('T')
        if (tIndex < 0) return null
        val timePart = isoTime.substring(tIndex + 1)
        return if (timePart.length >= 5) timePart.substring(0, 5) else null
    }

    /**
     * UV 索引数值 -> 中文描述。
     */
    private fun uvDescription(uvIndex: String?): String? {
        val v = uvIndex?.toIntOrNull() ?: return null
        return when {
            v <= 2 -> "弱"
            v <= 5 -> "中等"
            v <= 7 -> "强"
            v <= 10 -> "很强"
            else -> "极强"
        }
    }

    /**
     * 和风天气 icon 编码 -> 彩云 skycon 字符串。
     *
     * 和风的 icon 编码已内含昼夜信息（100=晴/白天, 150=晴/夜间），
     * 因此直接映射到对应的 CLEAR_DAY/CLEAR_NIGHT 等。
     */
    fun iconToSkycon(icon: String?): String? {
        if (icon.isNullOrBlank()) return null
        return when (icon) {
            // 晴 / 多云 / 阴
            "100" -> "CLEAR_DAY"
            "150" -> "CLEAR_NIGHT"
            "101", "102", "103" -> "PARTLY_CLOUDY_DAY"
            "151", "152", "153" -> "PARTLY_CLOUDY_NIGHT"
            "104" -> "CLOUDY"
            // 阵雨
            "300", "350" -> "SHOWER_RAIN"
            // 雨
            "305", "309", "313", "314" -> "LIGHT_RAIN"
            "301", "351", "306", "315" -> "MODERATE_RAIN"
            "307", "316" -> "HEAVY_RAIN"
            "308", "310", "311", "312", "317", "318" -> "STORM_RAIN"
            "399" -> "MODERATE_RAIN"
            // 雷阵雨
            "302", "303", "304" -> "THUNDER_SHOWER"
            // 阵雪
            "407", "457" -> "SHOWER_SNOW"
            // 雪
            "400", "408" -> "LIGHT_SNOW"
            "401", "409", "499" -> "MODERATE_SNOW"
            "402", "410" -> "HEAVY_SNOW"
            "403" -> "STORM_SNOW"
            // 雨夹雪
            "404", "405", "406", "456" -> "SLEET"
            // 雾
            "500", "501", "509", "510", "514", "515" -> "FOG"
            // 霾
            "502", "511" -> "MODERATE_HAZE"
            "512", "513" -> "HEAVY_HAZE"
            // 沙尘
            "503", "504" -> "DUST"
            "507", "508" -> "SAND"
            // 其他
            "900", "901" -> "CLEAR_DAY"
            else -> null
        }
    }

    fun iconToSkycon(icon: String?, isDay: Boolean): String? {
        val baseSkycon = iconToSkycon(icon) ?: return null
        return when (baseSkycon) {
            "CLEAR_DAY", "CLEAR_NIGHT" -> if (isDay) "CLEAR_DAY" else "CLEAR_NIGHT"
            "PARTLY_CLOUDY_DAY", "PARTLY_CLOUDY_NIGHT" -> if (isDay) "PARTLY_CLOUDY_DAY" else "PARTLY_CLOUDY_NIGHT"
            else -> baseSkycon
        }
    }
}
