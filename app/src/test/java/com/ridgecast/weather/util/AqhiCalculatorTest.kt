package com.ridgecast.weather.util

import org.junit.Assert.*
import org.junit.Test

class AqhiCalculatorTest {

    @Test
    fun `calculate returns null when all pollutants are null`() {
        assertNull(AqhiCalculator.calculate())
    }

    @Test
    fun `calculate returns low risk level for clean air`() {
        val result = AqhiCalculator.calculate(
            pm25 = 5.0,
            pm10 = 10.0,
            o3 = 10.0,
            no2 = 5.0,
            so2 = 2.0
        )
        assertNotNull(result)
        assertTrue(result!!.index in 1..3)
        assertEquals("低", result.category)
        assertTrue(result.addedRisk <= 5.60)
    }

    @Test
    fun `calculate returns moderate risk level for moderate pollution with ppb units`() {
        // PM2.5 = 45.0 μg/m³, O3 = 50.0 ppb (~98.15 μg/m³), NO2 = 40.0 ppb (~75.2 μg/m³)
        val result = AqhiCalculator.calculate(
            pm25 = 45.0,
            o3 = 50.0,
            no2 = 40.0,
            o3Unit = "ppb",
            no2Unit = "ppb"
        )
        assertNotNull(result)
        assertTrue(result!!.index in 4..6)
        assertEquals("中", result.category)
        assertTrue(result.addedRisk > 5.60 && result.addedRisk <= 11.20)
    }

    @Test
    fun `calculate returns high or very high risk level for heavy combined pollution`() {
        // High multi-pollutant exposure (μg/m³)
        val result = AqhiCalculator.calculate(
            pm25 = 120.0,
            pm10 = 250.0,
            o3 = 160.0,
            no2 = 120.0,
            so2 = 80.0
        )
        assertNotNull(result)
        assertTrue(result!!.index >= 7)
        assertTrue(result.category in listOf("高", "甚高", "严重"))
        assertTrue(result.addedRisk > 11.20)
    }

    @Test
    fun `calculate handles serious level above 10 under 2025 thresholds`() {
        // Severe wildfire / heavy industrial event (μg/m³)
        val result = AqhiCalculator.calculate(
            pm25 = 500.0,
            pm10 = 800.0,
            o3 = 200.0,
            no2 = 200.0,
            so2 = 100.0
        )
        assertNotNull(result)
        assertEquals(11, result!!.index)
        assertEquals("10+", result.displayValue)
        assertEquals("严重", result.category)
        assertTrue(result.addedRisk > 19.21)
    }

    @Test
    fun `calculate treats missing unit and micro sign as ug per cubic meter`() {
        val resultDefault = AqhiCalculator.calculate(pm25 = 20.0, o3 = 99.0)
        val resultGreekMu = AqhiCalculator.calculate(pm25 = 20.0, o3 = 99.0, o3Unit = "μg/m³")
        val resultMicroSign = AqhiCalculator.calculate(pm25 = 20.0, o3 = 99.0, o3Unit = "µg/m3")

        assertNotNull(resultDefault)
        assertNotNull(resultGreekMu)
        assertNotNull(resultMicroSign)
        // PM2.5 = 20 (ar = 0.437%), O3 = 99 μg/m³ (ar = 4.958%), total = 5.395% -> 低 (index 3)
        assertEquals(3, resultDefault!!.index)
        assertEquals(3, resultGreekMu!!.index)
        assertEquals(3, resultMicroSign!!.index)
        assertEquals(resultGreekMu.addedRisk, resultDefault.addedRisk, 1e-9)
        assertEquals(resultGreekMu.addedRisk, resultMicroSign.addedRisk, 1e-9)
    }

    @Test
    fun `calculate applies 2025 EPD band boundaries accurately`() {
        // 5.60% 边界测试：O3 = 111.5 μg/m³ -> %AR ≈ 5.601% (4 级 中)，O3 = 111.4 μg/m³ -> %AR ≈ 5.596% (3 级 低)
        val band3 = AqhiCalculator.calculate(o3 = 111.4, o3Unit = "μg/m³")!!
        val band4 = AqhiCalculator.calculate(o3 = 111.5, o3Unit = "μg/m³")!!
        assertEquals(3, band3.index)
        assertEquals("低", band3.category)
        assertEquals(4, band4.index)
        assertEquals("中", band4.category)

        // 11.20% / 12.81% / 19.21% 边界测试
        val band6 = AqhiCalculator.calculate(o3 = 217.1, o3Unit = "μg/m³")!! // ~11.195%
        val band7 = AqhiCalculator.calculate(o3 = 217.2, o3Unit = "μg/m³")!! // ~11.201%
        assertEquals(6, band6.index)
        assertEquals(7, band7.index)
        assertEquals("高", band7.category)

        val band8 = AqhiCalculator.calculate(o3 = 246.7, o3Unit = "μg/m³")!! // ~12.816%
        assertEquals(8, band8.index)
        assertEquals("甚高", band8.category)

        val band10Plus = AqhiCalculator.calculate(o3 = 359.7, o3Unit = "μg/m³")!! // ~19.222%
        assertEquals(11, band10Plus.index)
        assertEquals("10+", band10Plus.displayValue)
        assertEquals("严重", band10Plus.category)
    }

    @Test
    fun `calculate matches verified multi-pollutant observation`() {
        // PM2.5=8.0, PM10=44, O3=80, SO2=6, NO2=10 (μg/m³) -> %AR ≈ 5.768% -> 4 (中)
        val result = AqhiCalculator.calculate(
            pm25 = 8.0,
            pm10 = 44.0,
            o3 = 80.0,
            so2 = 6.0,
            no2 = 10.0,
            o3Unit = "μg/m³",
            so2Unit = "μg/m³",
            no2Unit = "μg/m³"
        )!!
        assertEquals(4, result.index)
        assertEquals("中", result.category)
        assertEquals(5.7681, result.addedRisk, 0.001)
    }
}
