package com.example.data.webdav.document

import com.example.data.calendar.AppZone
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/**
 * WebDAV 文件里的时间：**ISO-8601 带时区**（`2026-12-20T23:59:00+08:00`）。
 *
 * 库里存的是 epoch 毫秒，而且有几个哨兵值（`Long.MIN_VALUE` = 无截止、0 = 未公布）。
 * 文件给人和外部工具看，不该把它们暴露出去；同时合并又要比大小，所以统一经过
 * 这个对象：写出去是带时区的 ISO，读回来解析成毫秒，缺省/非法都落回 null。
 *
 * 定长输出（统一 +08:00）还有个用处：**同一时刻在不同设备上写出来的字符串相同**，
 * 合并前的「内容是否一致」比较不会被时区写法差异误判成「改了」。
 */
internal object WebDavTime {

    private val FORMATTER: DateTimeFormatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME

    fun toIso(millis: Long?): String? {
        if (millis == null) return null
        return OffsetDateTime.ofInstant(Instant.ofEpochMilli(millis), AppZone.ZONE).format(FORMATTER)
    }

    /**
     * 解析成 epoch 毫秒。认这几种写法（别的工具写出来的常见形态）：
     * - `2026-12-20T23:59:00+08:00` / `2026-12-20T15:59:00Z`（带时区或 Z）
     * - `2026-12-20T23:59:00`（不带时区 → 按 App 时区理解）
     * - `2026-12-20`（只有日期 → 当天 00:00）
     *
     * 解析不了返回 null —— 不猜、不截断。
     */
    fun parse(text: String?): Long? {
        val raw = text?.trim().orEmpty()
        if (raw.isEmpty()) return null
        runCatching { return OffsetDateTime.parse(raw).toInstant().toEpochMilli() }
        runCatching { return Instant.parse(raw).toEpochMilli() }
        runCatching { return LocalDateTime.parse(raw).atZone(AppZone.ZONE).toInstant().toEpochMilli() }
        runCatching { return LocalDate.parse(raw).atStartOfDay(AppZone.ZONE).toInstant().toEpochMilli() }
        return null
    }

    /** 解析再按本文件的定长写法写回；缺省/非法 → null。用于规范化输入。 */
    fun normalize(text: String?): String? = toIso(parse(text))
}
