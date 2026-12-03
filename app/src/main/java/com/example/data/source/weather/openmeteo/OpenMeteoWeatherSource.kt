package com.example.data.source.weather.openmeteo

import com.example.data.source.weather.DailyWeather
import com.example.data.source.weather.AqiStandard
import com.example.data.source.weather.WeatherFailureKind
import com.example.data.source.weather.WeatherFetch
import com.example.data.source.weather.WeatherLocation
import com.example.data.source.weather.WeatherSource
import com.example.data.source.weather.describe
import com.example.data.source.weather.parseEpochDay
import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.time.Duration

/**
 * Open-Meteo 直连数据源。
 *
 * 与托管心知源平行：天气本体取 Open-Meteo 数值模式的逐日预报，空气质量取它的
 * air-quality 端点原生美国 EPA 口径（`us_aqi`）。**国标 AQI 这里不给** —— 浓度→指数
 * 的国标换算只在托管心知源的服务端做（见 `DailyWeather.aqi` 的注释），客户端不猜、不换算。
 *
 * 免费、无需密钥；代价是数值模式与地面实测存在偏差，界面文案已在 Open-Meteo 署名条里说明。
 */
class OpenMeteoWeatherSource(
    private val client: OkHttpClient = defaultClient(),
    /** 单测注入：给定文本完全跳过网络。 */
    private val responseText: String? = null,
    /** 单测注入：空气读数原文。 */
    private val airResponseText: String? = null
) : WeatherSource {

    /** 独立空气端点只给美国 EPA 口径，读数挂到 [DailyWeather.usAqi]。 */
    override val airStandard: AqiStandard = AqiStandard.US

    override suspend fun fetchToday(location: WeatherLocation): WeatherFetch {
        if (responseText != null) return WeatherFetch.Got(responseText)
        return withContext(Dispatchers.IO) {
            val url = forecastUrl(location)
            try {
                client.newCall(Request.Builder().url(url).get().build()).execute().use { res ->
                    val body = res.body?.string()
                    if (body.isNullOrBlank()) {
                        WeatherFetch.Unavailable("Open-Meteo 返回了空内容", WeatherFailureKind.REJECTED)
                    } else if (res.code !in 200..299) {
                        WeatherFetch.Unavailable("HTTP ${res.code}", WeatherFailureKind.REJECTED)
                    } else {
                        WeatherFetch.Got(body)
                    }
                }
            } catch (e: Exception) {
                WeatherFetch.Unavailable(e.describe(), WeatherFailureKind.OFFLINE)
            }
        }
    }

    override fun parseToday(text: String, location: WeatherLocation): DailyWeather? {
        val dto = runCatching { forecastAdapter.fromJson(text) }.getOrNull() ?: return null
        val daily = dto.daily ?: return null
        val date = daily.time?.firstOrNull() ?: return null
        val epochDay = parseEpochDay(date) ?: return null
        val weatherCode = daily.weatherCode?.firstOrNull()
        val high = daily.temperatureMax?.firstOrNull()?.roundToIntSafe()
        val low = daily.temperatureMin?.firstOrNull()?.roundToIntSafe()

        return DailyWeather(
            cityName = location.name,
            epochDay = epochDay,
            textDay = weatherCode?.let(::weatherCodeText) ?: "",
            textNight = "",
            high = high,
            low = low,
            // 直连源不做国标换算：国标值留空，美国值由空气端点补。
            aqi = null,
            aqiQuality = null,
            usAqi = null,
            usAqiQuality = null,
            updatedAtMillis = System.currentTimeMillis()
        )
    }

    override suspend fun fetchAirQuality(location: WeatherLocation): WeatherFetch {
        if (airResponseText != null) return WeatherFetch.Got(airResponseText)
        return withContext(Dispatchers.IO) {
            try {
                client.newCall(Request.Builder().url(airQualityUrl(location)).get().build()).execute().use { res ->
                    val body = res.body?.string()
                    if (body.isNullOrBlank()) {
                        WeatherFetch.Unavailable("空气质量返回了空内容", WeatherFailureKind.REJECTED)
                    } else if (res.code !in 200..299) {
                        WeatherFetch.Unavailable("HTTP ${res.code}", WeatherFailureKind.REJECTED)
                    } else {
                        WeatherFetch.Got(body)
                    }
                }
            } catch (e: Exception) {
                WeatherFetch.Unavailable(e.describe(), WeatherFailureKind.OFFLINE)
            }
        }
    }

    override fun parseAirQuality(text: String): Int? {
        val dto = runCatching { airAdapter.fromJson(text) }.getOrNull() ?: return null
        return dto.current?.usAqi?.roundToIntSafe()
    }

    private fun forecastUrl(location: WeatherLocation): String =
        "https://api.open-meteo.com/v1/forecast" +
            "?latitude=${location.latitude}" +
            "&longitude=${location.longitude}" +
            "&daily=temperature_2m_max,temperature_2m_min,weather_code" +
            "&timezone=Asia/Shanghai&forecast_days=1"

    private fun airQualityUrl(location: WeatherLocation): String =
        "https://air-quality-api.open-meteo.com/v1/air-quality" +
            "?latitude=${location.latitude}" +
            "&longitude=${location.longitude}" +
            "&current=us_aqi&timezone=Asia/Shanghai"

    private fun Double.roundToIntSafe(): Int = Math.round(this).toInt()

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(Duration.ofSeconds(5))
            .readTimeout(Duration.ofSeconds(8))
            .build()

        private val forecastAdapter by lazy {
            Moshi.Builder().build().adapter(ForecastDto::class.java)
        }
        private val airAdapter by lazy {
            Moshi.Builder().build().adapter(AirQualityDto::class.java)
        }

        /**
         * WMO weather interpretation codes → 中文天气词。
         *
         * 只做粗一档归类：Open-Meteo 的码比心知细，界面那一行只放得下一个词。
         */
        internal fun weatherCodeText(code: Int): String = when (code) {
            0 -> "晴"
            1 -> "大部晴"
            2 -> "多云"
            3 -> "阴"
            45, 48 -> "雾"
            51, 53, 55 -> "毛毛雨"
            56, 57 -> "冻雨"
            61 -> "小雨"
            63 -> "中雨"
            65 -> "大雨"
            66, 67 -> "冻雨"
            71 -> "小雪"
            73 -> "中雪"
            75, 77 -> "大雪"
            80 -> "小阵雨"
            81 -> "阵雨"
            82 -> "强阵雨"
            85, 86 -> "阵雪"
            95 -> "雷暴"
            96, 99 -> "雷暴伴冰雹"
            else -> "未知"
        }
    }
}

@JsonClass(generateAdapter = true)
internal data class ForecastDto(
    @Json(name = "daily") val daily: DailyDto? = null
)

@JsonClass(generateAdapter = true)
internal data class DailyDto(
    @Json(name = "time") val time: List<String>? = null,
    @Json(name = "temperature_2m_max") val temperatureMax: List<Double?>? = null,
    @Json(name = "temperature_2m_min") val temperatureMin: List<Double?>? = null,
    @Json(name = "weather_code") val weatherCode: List<Int?>? = null
)

@JsonClass(generateAdapter = true)
internal data class AirQualityDto(
    @Json(name = "current") val current: CurrentAir? = null
)

@JsonClass(generateAdapter = true)
internal data class CurrentAir(
    @Json(name = "us_aqi") val usAqi: Double? = null
)
