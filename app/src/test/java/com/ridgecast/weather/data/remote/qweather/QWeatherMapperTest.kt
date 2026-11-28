package com.ridgecast.weather.data.remote.qweather

import com.ridgecast.weather.util.resolvedHourlyAqi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class QWeatherMapperTest {

    @Test
    fun `mapAirQuality calculates sub-indices and overall AQI using US EPA standard`() {
        // 模拟用户场景：和风国内站点返回浓度客观数据，同时带了国标分指数（subIndexes，qaqi 均为黄色良）
        val mockAirResponse = QWeatherAirResponse(
            indexes = listOf(
                QWeatherAirIndex(code = "qaqi", name = "中国综合指数", aqi = 90.0, category = "良")
            ),
            pollutants = listOf(
                QWeatherPollutant(
                    code = "pm2p5",
                    name = "PM2.5",
                    concentration = QWeatherConcentration(value = 43.0, unit = "μg/m3"),
                    subIndexes = listOf(QWeatherSubIndex(code = "qaqi", aqi = 60.0))
                ),
                QWeatherPollutant(
                    code = "pm10",
                    name = "PM10",
                    concentration = QWeatherConcentration(value = 83.0, unit = "μg/m3"),
                    subIndexes = listOf(QWeatherSubIndex(code = "qaqi", aqi = 67.0))
                ),
                QWeatherPollutant(
                    code = "o3",
                    name = "O3",
                    concentration = QWeatherConcentration(value = 192.0, unit = "μg/m3"),
                    subIndexes = listOf(QWeatherSubIndex(code = "qaqi", aqi = 90.0))
                )
            )
        )

        val result = QWeatherMapper.mapAirQuality(mockAirResponse)
        assertNotNull(result)

        // 客观浓度数据正确映射
        assertEquals(43.0, result!!.pm25)
        assertEquals(83.0, result.pm10)
        assertEquals(192.0, result.o3)

        // 分项 IAQI 必须按美标计算，不受国标 subIndexes 干扰
        // PM2.5 43 μg/m³ -> 美标 IAQI 119 (轻度不健康)
        assertEquals(119, result.pm25Iaqi)
        // PM10 83 μg/m³ -> 美标 IAQI 65 (中等)
        assertEquals(65, result.pm10Iaqi)
        // O3 192 μg/m³ ≈ 97.8 ppb -> 美标 IAQI 179 (不健康)
        assertEquals(179, result.o3Iaqi)

        // 综合 AQI 取各分项美标最大值
        assertEquals(179.0, result.aqi?.usa)
        assertEquals("不健康", result.description?.usa)
        assertEquals("O₃", result.primaryPollutant)
    }

    @Test
    fun `mapAirHourly converts China cn-mee indexes to US AQI via primary pollutant`() {
        // 和风官方说明：中国区空气质量预报不提供污染物详细数据，
        // 逐时响应只有 indexes（cn-mee / cn-mee-1h），没有 pollutants。
        // 已知首要污染物时，按中国标准反推浓度，再用美标公式换算。
        val mockHourlyAir = QWeatherAirHourlyResponse(
            hours = listOf(
                QWeatherAirHour(
                    forecastTime = "2026-11-07T05:00Z",
                    indexes = listOf(
                        QWeatherAirIndex(
                            code = "cn-mee-1h",
                            aqi = 100.0,
                            category = "良",
                            primaryPollutant = QWeatherAirPrimaryPollutant(code = "pm2p5")
                        )
                    ),
                    pollutants = emptyList()
                ),
                QWeatherAirHour(
                    forecastTime = "2026-11-07T06:00Z",
                    indexes = listOf(
                        QWeatherAirIndex(
                            code = "cn-mee-1h",
                            aqi = 100.0,
                            category = "良",
                            primaryPollutant = QWeatherAirPrimaryPollutant(code = "pm10")
                        )
                    ),
                    pollutants = emptyList()
                )
            )
        )

        val result = QWeatherMapper.mapAirHourly(mockHourlyAir)
        assertNotNull(result)
        // PM2.5 75 μg/m³ -> 165；PM10 150 μg/m³ -> 98
        assertEquals(listOf(165, 98), result!!.resolvedHourlyAqi())
        // 换算成美标后不再使用官方中文等级，交给 UI 的美标阈值
        assertEquals(null, result.aqi?.firstOrNull()?.category)
        // 原始中国 AQI 仍保留在 chn 字段
        assertEquals(100.0, result.aqi?.firstOrNull()?.value?.chn)
    }

    @Test
    fun `mapAirHourly falls back to median when China primary pollutant is absent`() {
        val mockHourlyAir = QWeatherAirHourlyResponse(
            hours = listOf(
                QWeatherAirHour(
                    forecastTime = "2026-11-07T05:00Z",
                    indexes = listOf(
                        QWeatherAirIndex(code = "cn-mee-1h", aqi = 100.0, category = "良")
                    ),
                    pollutants = emptyList()
                )
            )
        )

        val result = QWeatherMapper.mapAirHourly(mockHourlyAir)
        assertNotNull(result)
        // 六种污染物换算值的中位数
        assertEquals(listOf(128), result!!.resolvedHourlyAqi())
        assertEquals(null, result.aqi?.firstOrNull()?.category)
    }

    @Test
    fun `mapAirHourly still prefers pollutant series when available`() {
        val mockHourlyAir = QWeatherAirHourlyResponse(
            hours = listOf(
                QWeatherAirHour(
                    forecastTime = "2026-11-07T05:00Z",
                    indexes = listOf(
                        QWeatherAirIndex(code = "cn-mee-1h", aqi = 200.0, category = "重度污染")
                    ),
                    pollutants = listOf(
                        QWeatherPollutant(
                            code = "pm2p5",
                            concentration = QWeatherConcentration(value = 10.0, unit = "μg/m3")
                        )
                    )
                )
            )
        )

        val result = QWeatherMapper.mapAirHourly(mockHourlyAir)
        assertNotNull(result)
        // 有分项浓度时不使用官方指数，保持本地 US EPA 口径（PM2.5 10 -> AQI 53）
        assertNull(result!!.aqi)
        assertEquals(listOf(53), result.resolvedHourlyAqi())
    }
}
