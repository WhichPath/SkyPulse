package com.ridgecast.weather.util

import kotlin.math.roundToInt

/**
 * 中国 AQI（HJ 633）→ 美国 EPA AQI 的近似换算。
 *
 * ## 为什么不能只用一条 AQI→AQI 曲线
 * 中美 AQI 都是「各污染物分指数取最大值」，但两国同一浓度的分指数不同，
 * 且中国区逐时预报**只给 AQI 和首要污染物，不给各污染物浓度**。
 * 因此同一个中国 AQI 可能对应很宽的美国 AQI 区间：
 * 例如中国 AQI 100，若首要污染物是 PM2.5，美国 AQI 约 165；
 * 若是 PM10，则约 98；若是 O3，则约 190。
 * 单一拟合曲线只能给出一个统计代表值，无法同时准确覆盖所有污染物。
 *
 * ## 本转换器的两层策略
 * 1. **已知首要污染物**（`indexes[].primaryPollutant.code`）：
 *    用中国标准表反推该污染物的浓度，再直接调用 [AqiCalculator] 的 US EPA
 *    公式计算美国 AQI。这是公式解，不是拟合，也没有蒙特卡罗误差。
 * 2. **首要污染物缺失**（中国标准规定 IAQI < 50 时首要污染物为空，或接口未给）：
 *    对六种污染物分别执行第 1 步，取六值中位数。
 *    这等价于「首要污染物在六种污染物上均匀分布」时的蒙特卡罗中位数，
 *    但直接解析计算，无随机采样、无运行期抖动。
 *
 * ## 标准依据
 * - 中国：HJ 633—2012 / HJ 633—2026 表 1（2026 修订未改浓度限值）。
 * - 美国：App 内 [AqiCalculator] 使用的 EPA 分段线性表。
 *
 * 注意：中国区逐时 `cn-mee-1h` 的 PM 使用 1 小时浓度、24 小时限值；
 * 气态污染物使用 1 小时限值。`cn-mee`（24 小时）使用 24 小时限值，
 * O3 使用 8 小时限值。两套表分别见 [CN_HOURLY] / [CN_DAILY]。
 */
object ChinaAqiConverter {

    /** 中国 AQI 分指数断点（0-500，六段）。 */
    private val IAQI = intArrayOf(0, 50, 100, 150, 200, 300, 400, 500)

    /**
     * 中国标准浓度限值表。
     *
     * @param concentrations 与 [IAQI] 一一对应的浓度限值
     * @param unit 浓度单位（用于交给 [AqiCalculator] 做美标单位换算）
     */
    private data class Table(
        val concentrations: DoubleArray,
        val unit: String
    )

    /**
     * 逐时 `cn-mee-1h` 表。
     *
     * - PM2.5 / PM10：实时报用 1 小时浓度，但限值仍为 24 小时限值；
     * - O3 / CO / SO2 / NO2：使用 1 小时限值；
     * - SO2 1 小时限值只到 800 μg/m³（IAQI 200），更高段按 HJ 633 改用
     *   24 小时限值（1600 / 2100 / 2620），中间线性过渡。
     */
    private val CN_HOURLY = mapOf(
        "pm2p5" to Table(
            doubleArrayOf(0.0, 35.0, 75.0, 115.0, 150.0, 250.0, 350.0, 500.0),
            "μg/m³"
        ),
        "pm10" to Table(
            doubleArrayOf(0.0, 50.0, 150.0, 250.0, 350.0, 420.0, 500.0, 600.0),
            "μg/m³"
        ),
        "o3" to Table(
            doubleArrayOf(0.0, 160.0, 200.0, 300.0, 400.0, 800.0, 1000.0, 1200.0),
            "μg/m³"
        ),
        "co" to Table(
            doubleArrayOf(0.0, 5.0, 10.0, 35.0, 60.0, 90.0, 120.0, 150.0),
            "mg/m³"
        ),
        "so2" to Table(
            doubleArrayOf(0.0, 150.0, 500.0, 650.0, 800.0, 1600.0, 2100.0, 2620.0),
            "μg/m³"
        ),
        "no2" to Table(
            doubleArrayOf(0.0, 100.0, 200.0, 700.0, 1200.0, 2340.0, 3090.0, 3840.0),
            "μg/m³"
        )
    )

    /**
     * 24 小时 `cn-mee` 表。
     *
     * - PM2.5 / PM10：24 小时限值（与逐时表相同）；
     * - O3：8 小时滑动平均限值；
     * - CO / SO2 / NO2：24 小时限值。
     */
    private val CN_DAILY = mapOf(
        "pm2p5" to CN_HOURLY.getValue("pm2p5"),
        "pm10" to CN_HOURLY.getValue("pm10"),
        // O3 8h 限值只到 800 μg/m³（IAQI 200）；更高段按标准改用 1h 限值，
        // 因此高段接 1000 / 1200，避免 AQI 继续升高时浓度反而变平。
        "o3" to Table(
            doubleArrayOf(0.0, 100.0, 160.0, 215.0, 265.0, 800.0, 1000.0, 1200.0),
            "μg/m³"
        ),
        "co" to Table(
            doubleArrayOf(0.0, 2.0, 4.0, 14.0, 24.0, 36.0, 48.0, 60.0),
            "mg/m³"
        ),
        "so2" to Table(
            doubleArrayOf(0.0, 50.0, 150.0, 475.0, 800.0, 1600.0, 2100.0, 2620.0),
            "μg/m³"
        ),
        "no2" to Table(
            doubleArrayOf(0.0, 40.0, 80.0, 180.0, 280.0, 565.0, 750.0, 940.0),
            "μg/m³"
        )
    )

    /** 六种污染物的固定顺序（用于中位数回退）。 */
    private val CN_CODES = listOf("pm2p5", "pm10", "o3", "co", "so2", "no2")

    /**
     * 中国 AQI → 美国 AQI。
     *
     * @param chinaAqi 官方中国 AQI（0-500）
     * @param primaryPollutantCode 官方首要污染物代码（`pm2p5` / `pm10` / `o3` /
     *   `co` / `so2` / `no2`）；为空或未知时走六污染物中位数回退
     * @param hourly true 表示 `cn-mee-1h`（1 小时表），false 表示 `cn-mee`（24 小时表）
     * @return 美国 AQI（0-500）；输入非法时返回 null
     */
    fun toUsAqi(
        chinaAqi: Double,
        primaryPollutantCode: String?,
        hourly: Boolean
    ): Int? {
        val table = if (hourly) CN_HOURLY else CN_DAILY
        val code = normalizeCode(primaryPollutantCode)
        if (code != null) {
            return pollutantUsAqi(chinaAqi, code, table.getValue(code))
                ?.roundToInt()
                ?.coerceIn(0, 500)
        }
        return fallbackUsAqi(chinaAqi, hourly)
    }

    /**
     * 无首要污染物时的回退：六种污染物各自换算后取中位数。
     *
     * 这就是「遍历所有首要污染物」的解析中位数，不需要蒙特卡罗采样。
     */
    fun fallbackUsAqi(chinaAqi: Double, hourly: Boolean): Int? {
        val table = if (hourly) CN_HOURLY else CN_DAILY
        val values = CN_CODES.mapNotNull { code ->
            pollutantUsAqi(chinaAqi, code, table.getValue(code))
        }.sorted()
        if (values.isEmpty()) return null
        val median = if (values.size % 2 == 1) {
            values[values.size / 2]
        } else {
            (values[values.size / 2 - 1] + values[values.size / 2]) / 2.0
        }
        return median.roundToInt().coerceIn(0, 500)
    }

    /**
     * 同一中国 AQI 在六种首要污染物下可能对应的美国 AQI 区间。
     * 仅用于测试/诊断，UI 不直接展示（区间可能很宽）。
     */
    fun possibleRange(chinaAqi: Double, hourly: Boolean): IntRange? {
        val table = if (hourly) CN_HOURLY else CN_DAILY
        val values = CN_CODES.mapNotNull { code ->
            pollutantUsAqi(chinaAqi, code, table.getValue(code))
        }.map { it.roundToInt().coerceIn(0, 500) }
        if (values.isEmpty()) return null
        return values.min()..values.max()
    }

    private fun normalizeCode(code: String?): String? = when (code?.trim()?.lowercase()) {
        "pm2p5", "pm25" -> "pm2p5"
        "pm10" -> "pm10"
        "o3" -> "o3"
        "co" -> "co"
        "so2" -> "so2"
        "no2" -> "no2"
        else -> null
    }

    /**
     * 中国 AQI → 该污染物浓度 → 美国 AQI。
     *
     * 第一步用中国标准表做分段线性反插值；第二步直接复用 App 的 US EPA
     * 计算器，保证与实况卡/分项 IAQI 的美标口径完全一致。
     */
    private fun pollutantUsAqi(chinaAqi: Double, code: String, table: Table): Double? {
        val concentration = cnConcentration(chinaAqi, table) ?: return null
        return when (code) {
            "pm2p5" -> AqiCalculator.calculatePm25Aqi(concentration)?.toDouble()
            "pm10" -> AqiCalculator.calculatePm10Aqi(concentration)?.toDouble()
            "o3" -> AqiCalculator.calculateO3Aqi(concentration, table.unit)?.toDouble()
            "co" -> AqiCalculator.calculateCoAqi(concentration, table.unit)?.toDouble()
            "so2" -> AqiCalculator.calculateSo2Aqi(concentration, table.unit)?.toDouble()
            "no2" -> AqiCalculator.calculateNo2Aqi(concentration, table.unit)?.toDouble()
            else -> null
        }
    }

    /** 中国标准分段线性反插值：IAQI → 浓度。 */
    private fun cnConcentration(chinaAqi: Double, table: Table): Double? {
        if (chinaAqi.isNaN() || chinaAqi < 0.0) return null
        val a = chinaAqi.coerceIn(0.0, 500.0)
        val concentrations = table.concentrations
        for (i in 0 until IAQI.lastIndex) {
            val lo = IAQI[i].toDouble()
            val hi = IAQI[i + 1].toDouble()
            if (a <= hi) {
                val cLo = concentrations[i]
                val cHi = concentrations[i + 1]
                if (hi <= lo) return cHi
                return cLo + (a - lo) * (cHi - cLo) / (hi - lo)
            }
        }
        return concentrations.last()
    }
}
