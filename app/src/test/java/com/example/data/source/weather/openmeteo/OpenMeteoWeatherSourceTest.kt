package com.example.data.source.weather.openmeteo

import com.example.data.source.weather.AqiStandard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OpenMeteoWeatherSourceTest {

    private val source = OpenMeteoWeatherSource()

    @Test
    fun `独立空气端点是美国 EPA 口径`() {
        assertEquals(AqiStandard.US, source.airStandard)
    }

    @Test
    fun `parseAirQuality 提取 us_aqi`() {
        val body = """{"current":{"us_aqi":143}}"""
        assertEquals(143, source.parseAirQuality(body))
    }

    @Test
    fun `parseAirQuality 缺字段返回 null`() {
        assertNull(source.parseAirQuality("""{"current":{}}"""))
        assertNull(source.parseAirQuality("not json"))
    }
}
