package com.ridgecast.weather.util

import com.ridgecast.weather.model.AirQuality
import com.ridgecast.weather.model.HourlyAirQuality
import kotlin.math.roundToInt

/**
 * 美国 EPA (Environmental Protection Agency) 空气质量指数 (AQI) 计算器。
 *
 * 算法依据: EPA Technical Assistance Document for Reporting of Daily Air Quality (40 CFR Part 58)。
 * 使用分段线性插值公式:
 *   Ip = ((I_high - I_low) / (BP_high - BP_low)) * (Cp - BP_low) + I_low
 *
 * 最终 AQI 为各监测污染物分指数中的最大值，对应污染物即为首要污染物。
 */
object AqiCalculator {

    data class AqiResult(
        val aqi: Int,
        val category: String,
        val primaryPollutant: String?,
        val individualAqi: Map<String, Int> = emptyMap()
    )

    private data class Breakpoint(
        val cLow: Double,
        val cHigh: Double,
        val iLow: Int,
        val iHigh: Int
    )

    // PM2.5 浓度分界点 (μg/m³，24小时平均，EPA 40 CFR Part 58 Appendix G 2024-05-06 最新标准)
    // 注：EPA-454/B-24-002 起取消 Hazardous 301-400/401-500 拆分，合并为单段 301-500 (225.5-325.4)
    private val PM25_BREAKPOINTS = listOf(
        Breakpoint(0.0, 9.0, 0, 50),
        Breakpoint(9.1, 35.4, 51, 100),
        Breakpoint(35.5, 55.4, 101, 150),
        Breakpoint(55.5, 125.4, 151, 200),
        Breakpoint(125.5, 225.4, 201, 300),
        Breakpoint(225.5, 325.4, 301, 500)
    )

    // PM10 浓度分界点 (μg/m³，24小时平均，40 CFR Part 58 Appendix G Table 2)
    private val PM10_BREAKPOINTS = listOf(
        Breakpoint(0.0, 54.0, 0, 50),
        Breakpoint(55.0, 154.0, 51, 100),
        Breakpoint(155.0, 254.0, 101, 150),
        Breakpoint(255.0, 354.0, 151, 200),
        Breakpoint(355.0, 424.0, 201, 300),
        Breakpoint(425.0, 604.0, 301, 500)
    )

    // O3 浓度分界点 (ppb，0-300 为 8 小时表，301-500 衔接 1 小时上限 604 ppb 避免 201-404 断层)
    private val O3_BREAKPOINTS = listOf(
        Breakpoint(0.0, 54.0, 0, 50),
        Breakpoint(55.0, 70.0, 51, 100),
        Breakpoint(71.0, 85.0, 101, 150),
        Breakpoint(86.0, 105.0, 151, 200),
        Breakpoint(106.0, 200.0, 201, 300),
        Breakpoint(201.0, 604.0, 301, 500)
    )

    // CO 浓度分界点 (ppm，8小时平均，40 CFR Part 58 Appendix G Table 2)
    private val CO_BREAKPOINTS = listOf(
        Breakpoint(0.0, 4.4, 0, 50),
        Breakpoint(4.5, 9.4, 51, 100),
        Breakpoint(9.5, 12.4, 101, 150),
        Breakpoint(12.5, 15.4, 151, 200),
        Breakpoint(15.5, 30.4, 201, 300),
        Breakpoint(30.5, 50.4, 301, 500)
    )

    // SO2 浓度分界点 (ppb，40 CFR Part 58 Appendix G Table 2)
    private val SO2_BREAKPOINTS = listOf(
        Breakpoint(0.0, 35.0, 0, 50),
        Breakpoint(36.0, 75.0, 51, 100),
        Breakpoint(76.0, 185.0, 101, 150),
        Breakpoint(186.0, 304.0, 151, 200),
        Breakpoint(305.0, 604.0, 201, 300),
        Breakpoint(605.0, 1004.0, 301, 500)
    )

    // NO2 浓度分界点 (ppb，1小时平均，40 CFR Part 58 Appendix G Table 2)
    private val NO2_BREAKPOINTS = listOf(
        Breakpoint(0.0, 53.0, 0, 50),
        Breakpoint(54.0, 100.0, 51, 100),
        Breakpoint(101.0, 360.0, 101, 150),
        Breakpoint(361.0, 649.0, 151, 200),
        Breakpoint(650.0, 1249.0, 201, 300),
        Breakpoint(1250.0, 2049.0, 301, 500)
    )

    /**
     * 根据基础污染物浓度计算美国 AQI。
     *
     * @param pm25 PM2.5 浓度 (μg/m³)
     * @param pm10 PM10 浓度 (μg/m³)
     * @param o3 O3 浓度 (若单位为 ppb 则直接使用；若为 μg/m³ 则内部按 1 ppb ≈ 1.963 μg/m³ 折算为 ppb)
     * @param no2 NO2 浓度 (若单位为 ppb 则直接使用；若为 μg/m³ 则内部按 1 ppb ≈ 1.88 μg/m³ 折算为 ppb)
     * @param so2 SO2 浓度 (若单位为 ppb 则直接使用；若为 μg/m³ 则内部按 1 ppb ≈ 2.62 μg/m³ 折算为 ppb)
     * @param co CO 浓度 (若单位为 ppm 则直接使用；若为 mg/m³ 则内部按 1 ppm ≈ 1.145 mg/m³ 折算为 ppm)
     */
    fun calculate(
        pm25: Double? = null,
        pm10: Double? = null,
        o3: Double? = null,
        no2: Double? = null,
        so2: Double? = null,
        co: Double? = null,
        o3Unit: String? = null,
        no2Unit: String? = null,
        so2Unit: String? = null,
        coUnit: String? = null
    ): AqiResult? {
        val subIndices = mutableListOf<Pair<String, Int>>()

        pm25?.let {
            calculatePm25Aqi(it)?.let { aqi ->
                subIndices.add("PM2.5" to aqi)
            }
        }

        pm10?.let {
            calculatePm10Aqi(it)?.let { aqi ->
                subIndices.add("PM10" to aqi)
            }
        }

        o3?.let {
            calculateO3Aqi(it, o3Unit)?.let { aqi ->
                subIndices.add("O₃" to aqi)
            }
        }

        co?.let {
            calculateCoAqi(it, coUnit)?.let { aqi ->
                subIndices.add("CO" to aqi)
            }
        }

        so2?.let {
            calculateSo2Aqi(it, so2Unit)?.let { aqi ->
                subIndices.add("SO₂" to aqi)
            }
        }

        no2?.let {
            calculateNo2Aqi(it, no2Unit)?.let { aqi ->
                subIndices.add("NO₂" to aqi)
            }
        }

        if (subIndices.isEmpty()) return null

        val maxEntry = subIndices.maxByOrNull { it.second } ?: return null
        val maxAqi = maxEntry.second
        val primary = if (maxAqi > 50) maxEntry.first else null

        return AqiResult(
            aqi = maxAqi,
            category = getCategory(maxAqi),
            primaryPollutant = primary,
            individualAqi = subIndices.toMap()
        )
    }

    fun calculatePm25Aqi(pm25: Double?): Int? {
        if (pm25 == null) return null
        val truncated = kotlin.math.floor(pm25 * 10) / 10.0
        return computeSubIndex(truncated, PM25_BREAKPOINTS)
    }

    fun calculatePm10Aqi(pm10: Double?): Int? {
        if (pm10 == null) return null
        val truncated = kotlin.math.floor(pm10)
        return computeSubIndex(truncated, PM10_BREAKPOINTS)
    }

    fun calculateO3Aqi(o3: Double?, unit: String? = null): Int? {
        if (o3 == null) return null
        val ppb = if (unit?.trim()?.equals("ppb", ignoreCase = true) == true) {
            kotlin.math.floor(o3)
        } else {
            when {
                o3 > 1.0 -> kotlin.math.floor(o3 / 1.963)
                o3 > 0.0 -> kotlin.math.floor(o3 * 1000)
                else -> 0.0
            }
        }
        return computeSubIndex(ppb, O3_BREAKPOINTS)
    }

    fun calculateCoAqi(co: Double?, unit: String? = null): Int? {
        if (co == null) return null
        val u = unit?.trim()?.lowercase()
        val ppm = when {
            u == "ppm" -> kotlin.math.floor(co * 10) / 10.0
            u == "ug/m3" || u == "ug/m³" ||
                u == "μg/m3" || u == "μg/m³" ||
                u == "µg/m3" || u == "µg/m³" -> kotlin.math.floor((co / 1000.0 * 0.873) * 10) / 10.0
            else -> kotlin.math.floor((co * 0.873) * 10) / 10.0
        }
        return computeSubIndex(ppm, CO_BREAKPOINTS)
    }

    fun calculateSo2Aqi(so2: Double?, unit: String? = null): Int? {
        if (so2 == null) return null
        val ppb = if (unit?.trim()?.equals("ppb", ignoreCase = true) == true) {
            kotlin.math.floor(so2)
        } else {
            kotlin.math.floor(so2 * 0.3817)
        }
        return computeSubIndex(ppb, SO2_BREAKPOINTS)
    }

    fun calculateNo2Aqi(no2: Double?, unit: String? = null): Int? {
        if (no2 == null) return null
        val ppb = if (unit?.trim()?.equals("ppb", ignoreCase = true) == true) {
            kotlin.math.floor(no2)
        } else {
            kotlin.math.floor(no2 * 0.5319)
        }
        return computeSubIndex(ppb, NO2_BREAKPOINTS)
    }

    fun getCategory(aqi: Int): String = when {
        aqi <= 50 -> "优"
        aqi <= 100 -> "中等"
        aqi <= 150 -> "轻度不健康"
        aqi <= 200 -> "不健康"
        aqi <= 300 -> "重度不健康"
        else -> "危险"
    }

    private fun computeSubIndex(concentration: Double, breakpoints: List<Breakpoint>): Int? {
        if (concentration < 0.0) return null
        val bp = breakpoints.firstOrNull { concentration in it.cLow..it.cHigh }
            ?: if (concentration > breakpoints.last().cHigh) breakpoints.last() else null
            ?: return null

        val aqiDouble = ((bp.iHigh - bp.iLow).toDouble() / (bp.cHigh - bp.cLow)) * (concentration - bp.cLow) + bp.iLow
        return aqiDouble.roundToInt().coerceIn(0, 500)
    }
}

/**
 * 逐时 AQI 的**统一取值口径**。
 *
 * 优先用数据源直接给的逐时 AQI；
 * 缺失时（官方逐时端点只给 qaqi / gb-defra，没有 us-epa），
 * 由 App 用本文件同一套 EPA 算法按逐时分项浓度自算。
 *
 * 返回与逐时序列等长的列表，缺数据的小时为 null。
 */
fun HourlyAirQuality.resolvedHourlyAqi(): List<Int?> {
    val apiAqi = aqi
    if (!apiAqi.isNullOrEmpty()) {
        return apiAqi.map { it.value?.usa?.toInt() ?: it.value?.chn?.toInt() }
    }
    val size = listOfNotNull(pm25, pm10, o3, so2, no2, co).maxOfOrNull { it.size } ?: return emptyList()
    return (0 until size).map { i ->
        AqiCalculator.calculate(
            pm25 = pm25?.getOrNull(i)?.value,
            pm10 = pm10?.getOrNull(i)?.value,
            o3 = o3?.getOrNull(i)?.value,
            no2 = no2?.getOrNull(i)?.value,
            so2 = so2?.getOrNull(i)?.value,
            co = co?.getOrNull(i)?.value,
            o3Unit = o3Unit,
            no2Unit = no2Unit,
            so2Unit = so2Unit,
            coUnit = coUnit
        )?.aqi
    }
}

/**
 * 空气质量指数（AQI）的**统一取值口径**。
 *
 * 优先用数据源直接给出的 AQI（和风 v1 `indexes`）；
 * 数据源只给分项浓度时（示例数据即如此），由 App 用本文件同一套 EPA 算法自算。
 *
 * 意义：示例数据与真实数据在 UI 上表现一致，
 * 且**所有 AQI 数值都出自同一套算法**，不会出现「浓度和 AQI 对不上」的情况。
 */
fun AirQuality.resolvedAqi(): Int? =
    aqi?.usa?.toInt()
        ?: aqi?.chn?.toInt()
        ?: AqiCalculator.calculate(
            pm25 = pm25, pm10 = pm10, o3 = o3, no2 = no2, so2 = so2, co = co,
            o3Unit = o3Unit, no2Unit = no2Unit, so2Unit = so2Unit, coUnit = coUnit
        )?.aqi

/**
 * 空气质量等级文案（统一口径）。
 *
 * 数据源给了描述就用数据源的（和风同时给中/美两套），
 * 否则按自算出的 AQI 落到同一套分级。
 */
fun AirQuality.resolvedCategory(): String? =
    description?.usa
        ?: resolvedAqi()?.let { AqiCalculator.getCategory(it) }

/**
 * 首要污染物（统一口径）：由分项 IAQI 得出。
 */
fun AirQuality.resolvedPrimaryPollutant(): String? =
    primaryPollutant
        ?: AqiCalculator.calculate(
            pm25 = pm25, pm10 = pm10, o3 = o3, no2 = no2, so2 = so2, co = co,
            o3Unit = o3Unit, no2Unit = no2Unit, so2Unit = so2Unit, coUnit = coUnit
        )?.primaryPollutant
