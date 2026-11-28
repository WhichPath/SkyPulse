package com.ridgecast.weather.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChinaAqiConverterTest {

    @Test
    fun `primary pollutant conversions use Chinese inversion plus US EPA formula`() {
        // 中国 AQI 100 反推各污染物浓度，再按美标计算：
        // PM2.5 75 μg/m³ -> 165；PM10 150 -> 98；O3(1h) 200 -> 190；
        // CO(1h) 10 mg/m³ -> 93；SO2(1h) 500 -> 153；NO2(1h) 200 -> 102。
        assertEquals(165, ChinaAqiConverter.toUsAqi(100.0, "pm2p5", hourly = true))
        assertEquals(98, ChinaAqiConverter.toUsAqi(100.0, "pm10", hourly = true))
        assertEquals(190, ChinaAqiConverter.toUsAqi(100.0, "o3", hourly = true))
        assertEquals(93, ChinaAqiConverter.toUsAqi(100.0, "co", hourly = true))
        assertEquals(153, ChinaAqiConverter.toUsAqi(100.0, "so2", hourly = true))
        assertEquals(102, ChinaAqiConverter.toUsAqi(100.0, "no2", hourly = true))
    }

    @Test
    fun `daily cn-mee uses 24 hour tables`() {
        // cn-mee 的 PM2.5 表与逐时相同；O3 改用 8 小时限值：
        // 中国 AQI 100 -> O3 8h 160 μg/m³ -> 81 ppb -> 美国 AQI 136。
        assertEquals(165, ChinaAqiConverter.toUsAqi(100.0, "pm2p5", hourly = false))
        assertEquals(136, ChinaAqiConverter.toUsAqi(100.0, "o3", hourly = false))
    }

    @Test
    fun `fallback is median of all pollutant mappings`() {
        // 六值排序后为 93, 98, 102, 153, 165, 190，中位数 = (102+153)/2 = 127.5 -> 128
        assertEquals(128, ChinaAqiConverter.toUsAqi(100.0, null, hourly = true))
        assertEquals(128, ChinaAqiConverter.fallbackUsAqi(100.0, hourly = true))
        assertEquals(64, ChinaAqiConverter.fallbackUsAqi(50.0, hourly = true))
        assertEquals(213, ChinaAqiConverter.fallbackUsAqi(200.0, hourly = true))
        // EPA 2024 PM2.5 Hazardous (225.5-325.4 -> 301-500) 下，250 μg/m³ 对应 350，
        // 六值排序为 [294, 299, 303, 350, 403, 500]，中位数 = (303 + 350) / 2 = 326.5 -> 327
        assertEquals(327, ChinaAqiConverter.fallbackUsAqi(300.0, hourly = true))
    }

    @Test
    fun `range contains all pollutant conversions`() {
        val range = ChinaAqiConverter.possibleRange(100.0, hourly = true)
        assertNotNull(range)
        assertEquals(93, range!!.first)
        assertEquals(190, range.last)
    }

    @Test
    fun `fallback is monotonic from 0 to 500`() {
        var previous = -1
        for (aqi in 0..500) {
            val converted = ChinaAqiConverter.fallbackUsAqi(aqi.toDouble(), hourly = true)
            assertNotNull(converted)
            assertTrue("AQI $aqi converted $converted < previous $previous", converted!! >= previous)
            previous = converted
        }
        assertEquals(0, ChinaAqiConverter.fallbackUsAqi(0.0, hourly = true))
        // 中国 AQI 500 的 PM10/SO2/NO2 浓度换算到美标略低于 500，
        // 六污染物中位数为 499，属于正常的标准差异，不做硬性拉满。
        assertEquals(499, ChinaAqiConverter.fallbackUsAqi(500.0, hourly = true))
    }

    @Test
    fun `invalid input returns null`() {
        assertEquals(null, ChinaAqiConverter.toUsAqi(Double.NaN, "pm2p5", hourly = true))
        assertEquals(null, ChinaAqiConverter.toUsAqi(-1.0, "pm2p5", hourly = true))
    }
}
