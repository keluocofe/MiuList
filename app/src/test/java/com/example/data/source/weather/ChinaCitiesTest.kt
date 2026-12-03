package com.example.data.source.weather

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 内置国内城市两级表：搜索（城市名 / 省名）与「城市 → 坐标」映射。
 */
class ChinaCitiesTest {

    @Test
    fun `空查询返回全部城市`() {
        val all = ChinaCities.search("")
        assertTrue(all.size > 50)
    }

    @Test
    fun `按城市名命中并带上所属一级行政区`() {
        val matches = ChinaCities.search("杭州")
        assertEquals(1, matches.size)
        assertEquals("杭州", matches.first().city.name)
        assertEquals("浙江", matches.first().region)
    }

    @Test
    fun `按省名命中该省下全部城市`() {
        val matches = ChinaCities.search("江苏")
        assertTrue(matches.size >= 3)
        assertTrue(matches.all { it.region == "江苏" })
    }

    @Test
    fun `不区分大小写且去空白`() {
        assertEquals("杭州", ChinaCities.search(" 杭州 ").first().city.name)
    }

    @Test
    fun `映射成坐标地点`() {
        val match = ChinaCities.search("杭州").first()
        val location = ChinaCities.toLocation(match)
        assertEquals("杭州", location.name)
        // 杭州大致经纬度，落在浙江省内范围即可。
        assertTrue(location.latitude in 29.0..31.0)
        assertTrue(location.longitude in 119.0..121.5)
    }

    @Test
    fun `直辖市是自身一档`() {
        val matches = ChinaCities.search("北京")
        assertEquals("北京", matches.first().region)
        assertEquals("北京", matches.first().city.name)
    }
}
