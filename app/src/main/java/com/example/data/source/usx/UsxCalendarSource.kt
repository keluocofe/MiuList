package com.example.data.source.usx

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 从用户给的校历链接抓 HTML 并解析成 [UsxCalendar]。
 *
 * 链接不在代码里写死成唯一值：默认预填的是绍兴大学 2026 校历
 * （[DEFAULT_CALENDAR_URL]），用户可以在「学在绍大」页里改成学校后来换的年份页，
 * 只要还是同一套静态表格，[UsxCalendarParser] 就能解析。
 */
class UsxCalendarSource(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
) {
    sealed interface Result {
        data class Success(val calendar: UsxCalendar) : Result
        data class Failure(val reason: String) : Result
    }

    suspend fun load(url: String): Result = withContext(Dispatchers.IO) {
        if (url.isBlank()) return@withContext Result.Failure("请先填写校历链接")
        val full = normalizeUrl(url)
        if (!full.startsWith("http://") && !full.startsWith("https://")) {
            return@withContext Result.Failure("链接必须以 http:// 或 https:// 开头")
        }
        val html = try {
            client.newCall(Request.Builder().url(full).get().build()).execute().use { res ->
                if (!res.isSuccessful) return@withContext Result.Failure("网页返回 HTTP ${res.code}")
                val body = res.body?.string()
                if (body.isNullOrBlank()) return@withContext Result.Failure("网页返回了空内容")
                body
            }
        } catch (e: java.net.UnknownHostException) {
            return@withContext Result.Failure("域名解析不了，检查一下网络（$url）")
        } catch (e: java.net.SocketTimeoutException) {
            return@withContext Result.Failure("连接超时，稍后重试")
        } catch (e: javax.net.ssl.SSLException) {
            return@withContext Result.Failure("安全连接失败，稍后重试")
        } catch (e: Exception) {
            return@withContext Result.Failure(e.message ?: "读取网页失败")
        }

        val calendar = runCatching { UsxCalendarParser.parse(html) }.getOrNull()
            ?: return@withContext Result.Failure("校历页面格式无法解析，确认链接是否是学校的校历表格页")
        if (calendar.isEmpty) {
            return@withContext Result.Failure("没从这个页面里认出学期，确认链接是否正确")
        }
        Result.Success(calendar)
    }

    companion object {
        /** 本版本预置的学校校历页；可在「学在绍大」里改成其他年份。 */
        const val DEFAULT_CALENDAR_URL = "https://www.usx.edu.cn/dfiles/xl/xl2026.html"

        private fun normalizeUrl(raw: String): String = raw.trim()
    }
}
