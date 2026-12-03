package com.example.data.repository

import android.content.Context
import com.example.data.source.weather.WeatherLocation

/**
 * 天气源的可选项。
 *
 * - [HOSTED_SENIVERSE]：默认。静态托管的 `weather.json`（天气本体心知、空气 Open-Meteo），
 *   私钥不进客户端，见 `data/source/weather/seniverse/README.md`。
 * - [OPEN_METEO]：客户端直连 Open-Meteo 数值模式。空气取它原生的美国 EPA 口径，
 *   国标值为空（客户端不做浓度→指数换算，见 `DailyWeather.aqi` 的注释）。
 */
enum class WeatherSourceKind(val label: String) {
    HOSTED_SENIVERSE("托管心知天气"),
    OPEN_METEO("Open-Meteo 直连");

    companion object {
        val DEFAULT = HOSTED_SENIVERSE

        fun fromName(name: String?): WeatherSourceKind =
            entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}

/**
 * 天气偏好：天气源与所在城市。
 *
 * AQI 口径（国标 / 美国）仍在 [AqiStandardPreference]，这里只管「从哪取、取哪里」。
 * 城市是「名字 + 坐标」成对存（[WeatherLocation]）：接口认坐标，界面显示名字。
 */
class WeatherPreference(
    context: Context,
    prefName: String = PREFS_NAME
) {

    private val prefs = context.applicationContext
        .getSharedPreferences(prefName, Context.MODE_PRIVATE)

    var sourceKind: WeatherSourceKind
        get() = WeatherSourceKind.fromName(prefs.getString(KEY_SOURCE, null))
        set(value) {
            prefs.edit().putString(KEY_SOURCE, value.name).apply()
        }

    /** 当前城市；没存过就回退 [WeatherLocation.DEFAULT]（杭州）。 */
    var location: WeatherLocation
        get() {
            val name = prefs.getString(KEY_CITY_NAME, null)?.takeIf { it.isNotBlank() }
                ?: return WeatherLocation.DEFAULT
            val lat = prefs.getString(KEY_CITY_LAT, null)?.toDoubleOrNull()
                ?: return WeatherLocation.DEFAULT
            val lon = prefs.getString(KEY_CITY_LON, null)?.toDoubleOrNull()
                ?: return WeatherLocation.DEFAULT
            return WeatherLocation(name = name, latitude = lat, longitude = lon)
        }
        set(value) {
            prefs.edit()
                .putString(KEY_CITY_NAME, value.name)
                .putString(KEY_CITY_LAT, value.latitude.toString())
                .putString(KEY_CITY_LON, value.longitude.toString())
                .apply()
        }

    companion object {
        private const val PREFS_NAME = "miulist_weather_prefs"
        private const val KEY_SOURCE = "weather_source"
        private const val KEY_CITY_NAME = "weather_city_name"
        private const val KEY_CITY_LAT = "weather_city_lat"
        private const val KEY_CITY_LON = "weather_city_lon"
    }
}
