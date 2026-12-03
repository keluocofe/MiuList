package com.example.ui.components

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.data.repository.WeatherSourceKind
import com.example.data.source.weather.AqiStandard
import com.example.data.source.weather.WeatherLocation
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 「天气」设置弹层：AQI 口径、天气源、所在城市。
 *
 * AQI 两档是同一个连体分段控件（标签 testTag 沿用原设置页的 `settings_aqi_*`）；
 * 天气源两颗单选行；城市表支持按城市 / 省份搜索。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WeatherSettingsDialogTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setContent(
        aqi: AqiStandard = AqiStandard.CN,
        source: WeatherSourceKind = WeatherSourceKind.HOSTED_SENIVERSE,
        location: WeatherLocation = WeatherLocation.DEFAULT,
        onAqi: (AqiStandard) -> Unit = {},
        onSource: (WeatherSourceKind) -> Unit = {},
        onCity: (WeatherLocation) -> Unit = {}
    ) {
        composeTestRule.setContent {
            WeatherSettingsDialog(
                aqiStandard = aqi,
                onAqiStandardChange = onAqi,
                sourceKind = source,
                onSourceKindChange = onSource,
                location = location,
                onCityChange = onCity,
                onDismiss = {}
            )
        }
    }

    @Test
    fun `弹层展示 AQI 两档与两个天气源`() {
        setContent()

        composeTestRule.onNodeWithTag("settings_aqi_cn_label").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_aqi_us_label").assertIsDisplayed()
        // 源行与城市行在可滚动内容里，离屏时只要求节点存在。
        composeTestRule.onNodeWithTag("weather_source_hosted_seniverse").assertExists()
        composeTestRule.onNodeWithTag("weather_source_open_meteo").assertExists()
        composeTestRule.onNodeWithTag("weather_city_search").assertExists()
    }

    @Test
    fun `默认国标选中中国端`() {
        setContent(aqi = AqiStandard.CN)

        composeTestRule.onNodeWithTag("settings_aqi_cn_label").assertIsSelected()
        composeTestRule.onNodeWithTag("settings_aqi_us_label").assertIsNotSelected()
    }

    @Test
    fun `美国模式选中美国端`() {
        setContent(aqi = AqiStandard.US)

        composeTestRule.onNodeWithTag("settings_aqi_us_label").assertIsSelected()
        composeTestRule.onNodeWithTag("settings_aqi_cn_label").assertIsNotSelected()
    }

    @Test
    fun `点美国端把美国标准交出去`() {
        var changed: AqiStandard? = null
        setContent(onAqi = { changed = it })

        composeTestRule.onNodeWithTag("settings_aqi_us_label").performClick()
        assertEquals(AqiStandard.US, changed)
    }

    @Test
    fun `点中国端把国标交出去`() {
        var changed: AqiStandard? = null
        setContent(aqi = AqiStandard.US, onAqi = { changed = it })

        composeTestRule.onNodeWithTag("settings_aqi_cn_label").performClick()
        assertEquals(AqiStandard.CN, changed)
    }

    @Test
    fun `切换到 Open-Meteo 源回调对应枚举`() {
        var changed: WeatherSourceKind? = null
        setContent(onSource = { changed = it })

        composeTestRule.onNodeWithTag("weather_source_open_meteo").performClick()
        assertEquals(WeatherSourceKind.OPEN_METEO, changed)
    }

    // 城市搜索与坐标映射的纯逻辑覆盖在 ChinaCitiesTest 里，这里不跟视口滚动较劲。
}
