package com.example.data.source.usx

import com.example.data.timetable.PeriodSlot

/**
 * 绍兴大学（原绍兴文理学院）官网页 `xl2026.html` 的校历解析结果。
 *
 * 一页里有**两个**学年学期（如「2025-2026学年第二学期」「2026-2027学年第一学期」），
 * 每个都能单独导入；另外还有一张「上课时间表」（11 节，冬令时 / 夏令时两列）。
 * 这一层不依赖 Android / Room / 协程，纯 Kotlin，能用合成的 HTML 直接单测。
 */
data class UsxCalendar(
    val terms: List<UsxTerm>,
    val periods: List<PeriodSlot>
) {
    val isEmpty: Boolean get() = terms.isEmpty()
}

/**
 * 一个学期的解析结果。字段口径与 [com.example.data.source.local.CalendarOcrResult] 一致，
 * 便于「学在绍大」把结果灌进校历弹层的草稿，走既有的「预览 → 确认 → 落库」链路。
 *
 * - [startEpochDay]：开学上课那天（校历「开始上课」），未必是周一；
 * - [firstMondayEpochDay]：第一周的周一，周次判定用它；
 * - [endEpochDay]：学期结束那天；
 * - [totalWeeks]：校历上周次的最大编号。
 */
data class UsxTerm(
    val name: String,
    val yearSpan: String,
    val term: String,
    val startEpochDay: Long,
    val firstMondayEpochDay: Long,
    val endEpochDay: Long,
    val totalWeeks: Int
) {
    val hasAnyDate: Boolean get() = startEpochDay > 0 || endEpochDay > 0
}
