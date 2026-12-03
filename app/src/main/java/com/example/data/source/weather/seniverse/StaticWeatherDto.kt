package com.example.data.source.weather.seniverse

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

/**
 * 静态托管的天气 JSON 格式（由 `scripts/sync_weather.py` 生成）。
 *
 * 文件里同时带两套 AQI：Open-Meteo 原生给美国 EPA 的 `us_aqi`，
 * 国标值由服务端按 HJ 633-2012 从六污染物换算；客户端设置里二选一。
 */
@JsonClass(generateAdapter = true)
data class StaticWeatherDto(
    /** 文件自己的写入时刻（epoch 毫秒），判断新鲜度的唯一依据。 */
    @Json(name = "lastUpdated") val lastUpdated: Long? = null,
    @Json(name = "cityName") val cityName: String? = null,
    @Json(name = "date") val date: String? = null,
    @Json(name = "textDay") val textDay: String? = null,
    @Json(name = "textNight") val textNight: String? = null,
    @Json(name = "high") val high: Int? = null,
    @Json(name = "low") val low: Int? = null,
    /** 中国国标 AQI。旧文件里这个键装的是美国值，由解析层按字段形状判定。 */
    @Json(name = "aqi") val aqi: Int? = null,
    @Json(name = "aqiQuality") val aqiQuality: String? = null,
    /** 美国 EPA AQI（Open-Meteo 原生 `us_aqi`）。新文件才有。 */
    @Json(name = "usAqi") val usAqi: Int? = null,
    @Json(name = "usAqiQuality") val usAqiQuality: String? = null,
    /** `"CN"` = [aqi] 是国标；缺省时靠 [usAqi] 是否存在区分新旧格式。 */
    @Json(name = "aqiStandard") val aqiStandard: String? = null
)
