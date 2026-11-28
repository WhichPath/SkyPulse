package com.ridgecast.weather.util

import com.ridgecast.weather.model.AirQuality
import kotlin.math.exp
import kotlin.math.max

/**
 * 香港环境保护署 (EPD) 空气质素健康指数 (AQHI) 计算器（2025 年 3 月 22 日最新版）。
 *
 * 官方算法:
 *   总健康风险增幅 %AR = %AR(NO2) + %AR(SO2) + %AR(O3) + max(%AR(PM2.5), %AR(PM10))
 *   各污染物 %AR = [exp(β * C) - 1] * 100%
 *   其中浓度 C 官方基准单位为 μg/m³
 *
 * 官方回归系数 β（2025-03-22 起生效，O3 由 0.0005116328 调整为 0.0004888034）:
 *   NO2:   0.0004462559
 *   SO2:   0.0001393235
 *   O3:    0.0004888034
 *   PM10:  0.0002821751
 *   PM2.5: 0.0002180567
 *
 * 分级标准 (1-10 及 10+，2025-03-22 官方阈值):
 *   低 (1-3):    %AR <= 5.60%
 *     1: 0% <= %AR <= 1.87%
 *     2: 1.87% < %AR <= 3.73%
 *     3: 3.73% < %AR <= 5.60%
 *   中 (4-6):    5.60% < %AR <= 11.20%
 *     4: 5.60% < %AR <= 7.46%
 *     5: 7.46% < %AR <= 9.33%
 *     6: 9.33% < %AR <= 11.20%
 *   高 (7):      11.20% < %AR <= 12.81%
 *   甚高 (8-10): 12.81% < %AR <= 19.21%
 *     8: 12.81% < %AR <= 14.94%
 *     9: 14.94% < %AR <= 17.08%
 *     10: 17.08% < %AR <= 19.21%
 *   严重 (10+):  %AR > 19.21%
 */
object AqhiCalculator {

    data class AqhiResult(
        val index: Int,            // 1..10, 11 代表 10+
        val displayValue: String,  // "1".."10", "10+"
        val category: String,      // "低", "中", "高", "甚高", "严重"
        val addedRisk: Double      // %AR 风险增幅数值
    )

    private const val BETA_NO2 = 0.0004462559
    private const val BETA_SO2 = 0.0001393235
    private const val BETA_O3 = 0.0004888034
    private const val BETA_PM10 = 0.0002821751
    private const val BETA_PM25 = 0.0002180567

    /**
     * 根据基础污染物浓度计算香港 AQHI。
     *
     * @param pm25 PM2.5 浓度 (μg/m³)
     * @param pm10 PM10 浓度 (μg/m³)
     * @param o3 O3 浓度 (默认按 μg/m³ 处理；显式传 "ppb" 时乘以 1.963 折算为 μg/m³)
     * @param no2 NO2 浓度 (默认按 μg/m³ 处理；显式传 "ppb" 时乘以 1.88 折算为 μg/m³)
     * @param so2 SO2 浓度 (默认按 μg/m³ 处理；显式传 "ppb" 时乘以 2.62 折算为 μg/m³)
     */
    fun calculate(
        pm25: Double? = null,
        pm10: Double? = null,
        o3: Double? = null,
        no2: Double? = null,
        so2: Double? = null,
        o3Unit: String? = null,
        no2Unit: String? = null,
        so2Unit: String? = null
    ): AqhiResult? {
        if (pm25 == null && pm10 == null && o3 == null && no2 == null && so2 == null) {
            return null
        }

        val cPm25 = pm25?.coerceAtLeast(0.0) ?: 0.0
        val cPm10 = pm10?.coerceAtLeast(0.0) ?: 0.0

        // 与 AqiCalculator 及官方公式基准一致：默认按 μg/m³ 处理，仅显式为 ppb 时折算
        val cO3 = o3?.let {
            if (it <= 0) 0.0
            else if (isPpb(o3Unit)) it * 1.963
            else it
        } ?: 0.0

        val cNo2 = no2?.let {
            if (it <= 0) 0.0
            else if (isPpb(no2Unit)) it * 1.88
            else it
        } ?: 0.0

        val cSo2 = so2?.let {
            if (it <= 0) 0.0
            else if (isPpb(so2Unit)) it * 2.62
            else it
        } ?: 0.0

        val arPm25 = if (pm25 != null) (exp(BETA_PM25 * cPm25) - 1.0) * 100.0 else 0.0
        val arPm10 = if (pm10 != null) (exp(BETA_PM10 * cPm10) - 1.0) * 100.0 else 0.0
        val arPm = max(arPm25, arPm10)

        val arO3 = if (o3 != null) (exp(BETA_O3 * cO3) - 1.0) * 100.0 else 0.0
        val arNo2 = if (no2 != null) (exp(BETA_NO2 * cNo2) - 1.0) * 100.0 else 0.0
        val arSo2 = if (so2 != null) (exp(BETA_SO2 * cSo2) - 1.0) * 100.0 else 0.0

        val totalAr = arNo2 + arSo2 + arO3 + arPm

        val (index, display, category) = when {
            totalAr <= 1.87 -> Triple(1, "1", "低")
            totalAr <= 3.73 -> Triple(2, "2", "低")
            totalAr <= 5.60 -> Triple(3, "3", "低")
            totalAr <= 7.46 -> Triple(4, "4", "中")
            totalAr <= 9.33 -> Triple(5, "5", "中")
            totalAr <= 11.20 -> Triple(6, "6", "中")
            totalAr <= 12.81 -> Triple(7, "7", "高")
            totalAr <= 14.94 -> Triple(8, "8", "甚高")
            totalAr <= 17.08 -> Triple(9, "9", "甚高")
            totalAr <= 19.21 -> Triple(10, "10", "甚高")
            else -> Triple(11, "10+", "严重")
        }

        return AqhiResult(
            index = index,
            displayValue = display,
            category = category,
            addedRisk = totalAr
        )
    }

    private fun isPpb(unit: String?): Boolean =
        unit?.trim()?.equals("ppb", ignoreCase = true) == true
}

/**
 * 香港 AQHI 的**统一取值口径**：只由分项浓度算（任何数据源都不提供 AQHI）。
 *
 * 与 [resolvedAqi] 配套：示例数据只给分项浓度，AQI 与 AQHI 都由 App 自算，
 * 与真实数据路径走同一套算法。
 */
fun AirQuality.resolvedAqhi(): AqhiCalculator.AqhiResult? = AqhiCalculator.calculate(
    pm25 = pm25, pm10 = pm10, o3 = o3, no2 = no2, so2 = so2,
    o3Unit = o3Unit, no2Unit = no2Unit, so2Unit = so2Unit
)
