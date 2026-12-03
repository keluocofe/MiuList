package com.example.data.source.weather.seniverse

import com.example.data.calendar.AppZone
import com.example.data.source.weather.DailyWeather
import com.example.data.source.weather.WeatherFailureKind
import com.example.data.source.weather.WeatherFetch
import com.example.data.source.weather.WeatherLocation
import com.example.data.source.weather.WeatherSource
import com.example.data.source.weather.parseEpochDay
import com.squareup.moshi.Moshi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.time.Duration

/**
 * 静态托管的心知天气数据源。
 *
 * ## 分层
 * - 端点 / 超时 / 新鲜度阈值：[SeniverseEndpoints]
 * - 单次镜像请求与归类：[SeniverseApiClient]
 * - JSON 形状：[StaticWeatherDto]
 * - 本类：镜像回退编排、今天校验、新旧比较、DTO → [DailyWeather] 映射。
 *
 * ## 天气来自心知，空气来自 Open-Meteo
 *
 * `weather.json` 是**两个上游拼**的：天气本体走心知，空气质量走 Open-Meteo。
 * 所以类名里的 Seniverse 只对**天气**成立；空气是同一份文件里的另一个字段。
 *
 * ## 文件里有两套 AQI
 *
 * Open-Meteo 原生给的是美国 EPA 的 `us_aqi`，不是国标。文件里同时带
 * **国标值**（服务端按 HJ 633-2012 从六污染物换算）和**美国值**，
 * 客户端设置里二选一（见父包 `AqiStandard` 与 `DailyWeather.airQualityLabel`）。
 *
 * 旧文件只有一个 `aqi`，而且那一个是美国值 —— [parseToday] 会把它搬到
 * `usAqi`，国标留空。宁可国标模式暂时不显示，也不把美国数当国标。
 */
class SeniverseWeatherSource(
    private val client: OkHttpClient = defaultClient(),
    /** 静态文件远程地址列表，逐个尝试。 */
    private val remoteUrls: List<String> = REMOTE_URLS,
    /** 单测注入：给定文本完全跳过网络。 */
    private val responseText: String? = null,
    /**
     * 单测注入：固定「现在」，这样「这份文件有多旧」是确定的值而不是碰运气。
     * 默认走系统时钟。用途：算文件年龄、判断够不够新（见 [FRESH_FILE_WINDOW_MILLIS]）。
     */
    private val nowMillis: () -> Long = { System.currentTimeMillis() }
) : WeatherSource {

    private val apiClient = SeniverseApiClient(client)

    override suspend fun fetchToday(location: WeatherLocation): WeatherFetch {
        if (responseText != null) return apiClient.classify(responseText, 200)
        return withContext(Dispatchers.IO) {
            val reasons = mutableListOf<String>()
            // 拿到了、但日期不是今天的那些。留着当兜底：万一所有镜像都只给得出
            // 昨天的文件，把它交上去，好让决策层说「不是今天的数据」，
            // 而不是一句笼统的「拉取失败」。
            var notToday: WeatherFetch.Got? = null
            // 今天的那几份里**最新的**那个（按文件自己的 lastUpdated 比）。
            var best: WeatherFetch.Got? = null
            var bestAge = Long.MAX_VALUE
            // 「找更新的那份」的时间预算。见 [SEARCH_BUDGET_MILLIS]。
            var searchDeadline = 0L

            for (url in remoteUrls) {
                // 已经有一份今天的了，后面的镜像就只是「去看看有没有更新的」——
                // 那就不值得再等满一整个超时，超时上限压到剩余预算里。
                val searching = searchDeadline > 0L
                val callClient = if (searching) {
                    val remaining = searchDeadline - nowMillis()
                    if (remaining <= 0L) {
                        reasons += "${apiClient.hostOf(url)}: 找更新的时间预算用完了"
                        break
                    }
                    client.newBuilder().callTimeout(Duration.ofMillis(remaining)).build()
                } else {
                    client
                }

                when (val result = SeniverseApiClient(callClient).fetch(url)) {
                    is WeatherFetch.Got -> {
                        val parsed = parseToday(result.text, location)
                        if (parsed == null || parsed.epochDay != AppZone.todayEpochDay()) {
                            if (notToday == null) notToday = result
                            reasons += if (parsed == null) {
                                "${apiClient.hostOf(url)}: 正文解析不出来"
                            } else {
                                "${apiClient.hostOf(url)}: 文件不是今天的"
                            }
                            continue
                        }
                        val age = ageOf(parsed.updatedAtMillis)
                        // 已经选过一份、而这份不比它新 → 不用再管这个镜像。
                        if (best != null && age >= bestAge) {
                            reasons += "${apiClient.hostOf(url)}: 比已选中的那份还旧"
                            continue
                        }
                        best = result
                        bestAge = age
                        // 从这一刻起才算「找更新的」：预算从此刻开始走。
                        if (searchDeadline == 0L) {
                            searchDeadline = nowMillis() + SEARCH_BUDGET_MILLIS
                        }
                        // **够新就收手**：后面的镜像推的是同一份文件，只是推送时刻不同，
                        // 再问下去只是白等。
                        if (age in 0 until FRESH_FILE_WINDOW_MILLIS) {
                            return@withContext result
                        }
                    }
                    is WeatherFetch.Unavailable -> {
                        reasons += "${apiClient.hostOf(url)}: ${result.reason}"
                    }
                }
            }

            best ?: notToday ?: WeatherFetch.Unavailable(
                reasons.joinToString("；").ifEmpty { "没有配置任何天气远程地址" },
                WeatherFailureKind.OFFLINE
            )
        }
    }

    /**
     * 这份文件有多旧（毫秒）。
     *
     * **没有 `lastUpdated` 的文件按「无限旧」算**，而不是按「刚刚」算：
     * 判不出年龄就等于判不出新旧，把它当成新的会正好毁掉这个机制。
     * 时间戳在未来（时钟不一致）同样按「无限旧」算。
     */
    private fun ageOf(updatedAtMillis: Long?): Long {
        if (updatedAtMillis == null) return Long.MAX_VALUE
        val age = nowMillis() - updatedAtMillis
        return if (age < 0) Long.MAX_VALUE else age
    }

    override fun parseToday(text: String, location: WeatherLocation): DailyWeather? {
        val dto = runCatching { adapter.fromJson(text) }.getOrNull() ?: return null
        val epochDay = parseEpochDay(dto.date) ?: return null

        // 新格式（2026-11 起）：`aqi` 是国标，`usAqi` 是美国值，文件里同时有两个。
        // 旧格式：只有 `aqi`，而那个值其实是当时的美国 `us_aqi` —— 把它当国标
        // 显示，就是这次要修的错的根源。所以旧格式一律搬到 `usAqi`，国标留空。
        //
        // 判据不是版本号，而是**字段形状**：有 `usAqi` 或明确写了
        // `aqiStandard: "CN"`，说明 `aqi` 是国标；否则就是旧文件。
        val standard = dto.aqiStandard?.trim()?.uppercase()
        val hasCnField = dto.usAqi != null || standard == "CN"

        val cnAqi = if (hasCnField) dto.aqi else null
        val cnQuality = if (hasCnField) dto.aqiQuality.cleanQuality() else null
        val usAqi = when {
            standard == "US" -> dto.usAqi ?: dto.aqi
            hasCnField -> dto.usAqi
            else -> dto.aqi
        }
        val usQuality = when {
            standard == "US" -> dto.usAqiQuality.cleanQuality() ?: dto.aqiQuality.cleanQuality()
            hasCnField -> dto.usAqiQuality.cleanQuality()
            else -> dto.aqiQuality.cleanQuality()
        }

        return DailyWeather(
            cityName = dto.cityName?.takeIf { it.isNotBlank() } ?: location.name,
            epochDay = epochDay,
            textDay = dto.textDay.orEmpty(),
            textNight = dto.textNight.orEmpty(),
            high = dto.high,
            low = dto.low,
            aqi = cnAqi,
            // **有上游等级就用上游那份**。服务端现在会把国标等级一起写进文件；
            // 旧文件/异常文件没有时才走 describeAqi 兜底。
            aqiQuality = cnQuality,
            usAqi = usAqi,
            usAqiQuality = usQuality,
            // **文件自己的写入时刻**。这是判断「这份数据有多旧」的唯一依据，
            // 少了它，客户端只能靠 `date`（是不是今天）去猜新鲜度。
            updatedAtMillis = dto.lastUpdated
        )
    }

    /** 空白等级等于没给；别让它进到「空气 $word」里变成两个空格。 */
    private fun String?.cleanQuality(): String? =
        this?.trim()?.takeIf { it.isNotBlank() }

    /**
     * 空气质量已合并在静态 `weather.json` 中，由 [parseToday] 一并解析。
     * 无需单独发网络请求。
     */
    override suspend fun fetchAirQuality(location: WeatherLocation): WeatherFetch =
        WeatherFetch.Unavailable("空气质量已内嵌于天气文件中", WeatherFailureKind.REJECTED)

    override fun parseAirQuality(text: String): Int? =
        runCatching { adapter.fromJson(text)?.aqi }.getOrNull()

    companion object {
        /** 见 [SeniverseEndpoints.FRESH_FILE_WINDOW_MILLIS]。 */
        const val FRESH_FILE_WINDOW_MILLIS: Long = SeniverseEndpoints.FRESH_FILE_WINDOW_MILLIS

        /** 见 [SeniverseEndpoints.SEARCH_BUDGET_MILLIS]。 */
        const val SEARCH_BUDGET_MILLIS: Long = SeniverseEndpoints.SEARCH_BUDGET_MILLIS

        /** 托管镜像列表，委托给 [SeniverseEndpoints.REMOTE_URLS]。 */
        val REMOTE_URLS: List<String> get() = SeniverseEndpoints.REMOTE_URLS

        /** 默认网络客户端，委托给 [SeniverseEndpoints.defaultClient]。 */
        fun defaultClient(): OkHttpClient = SeniverseEndpoints.defaultClient()

        private val adapter by lazy {
            Moshi.Builder().build().adapter(StaticWeatherDto::class.java)
        }
    }
}
