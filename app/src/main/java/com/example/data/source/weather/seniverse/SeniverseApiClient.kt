package com.example.data.source.weather.seniverse

import com.example.data.source.weather.WeatherFailureKind
import com.example.data.source.weather.WeatherFetch
import com.example.data.source.weather.describe
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * 心知天气托管文件的**纯网络层**：只负责对单个镜像发一次请求、把结果归成
 * [WeatherFetch]，不掺任何业务挑选逻辑（镜像回退、今天校验、新旧比较都在
 * `SeniverseWeatherSource` 里）。
 */
internal class SeniverseApiClient(
    private val client: OkHttpClient
) {
    /** 对单个地址发一次 GET；异常统一归成 [WeatherFailureKind.OFFLINE]，原因原样带回。 */
    fun fetch(url: String): WeatherFetch = try {
        client.newCall(Request.Builder().url(url).get().build()).execute().use { res ->
            classify(res.body?.string(), res.code)
        }
    } catch (e: Exception) {
        WeatherFetch.Unavailable(e.describe(), WeatherFailureKind.OFFLINE)
    }

    /** 正文 / HTTP 状态归类；空内容与非 2xx 都是 [WeatherFailureKind.REJECTED]。 */
    internal fun classify(body: String?, httpCode: Int): WeatherFetch {
        if (body.isNullOrBlank()) {
            return WeatherFetch.Unavailable("天气托管文件返回了空内容", WeatherFailureKind.REJECTED)
        }
        if (httpCode !in 200..299) {
            return WeatherFetch.Unavailable("HTTP $httpCode", WeatherFailureKind.REJECTED)
        }
        return WeatherFetch.Got(body)
    }

    /** 取镜像域名用于日志/原因串；解析不出就回退整段 URL。 */
    fun hostOf(url: String): String = url.toHttpUrlOrNull()?.host ?: url
}
