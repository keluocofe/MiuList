package com.example.data.source.local

import com.example.data.calendar.EpochDays
import java.time.LocalDate

/**
 * 校历 OCR 解析结果。识别不出来的字段留 null，由用户在校历弹层里手补，
 * 解析层不替人猜一个日期填进去。
 *
 * @property startEpochDay 学期起始日（校历上「第 1 周」对应的那天；不一定是周一）。
 * @property firstMondayEpochDay 起始日所在周的周一；周次判定用它。
 * @property endEpochDay 学期结束日（「最后一周」对应的那天）。
 * @property totalWeeks 教学周数；识别不到就 null。
 * @property foundDateCount 这份文档里一共认出多少个日期（用来判断 OCR 是不是基本没读到）。
 * @property notes 识别过程里值得提示给用户的点（哪些字段没认出来）。
 */
data class CalendarOcrResult(
    val startEpochDay: Long?,
    val firstMondayEpochDay: Long?,
    val endEpochDay: Long?,
    val totalWeeks: Int?,
    val foundDateCount: Int,
    val notes: List<String>
) {
    val hasAnyDate: Boolean get() = startEpochDay != null || endEpochDay != null
}

/**
 * 把校历海报 / 表格截图的 OCR 文本块解析成学期日期与周数。
 *
 * 这一层**不依赖 Android / Room / 协程**，纯 Kotlin + [LocalDate]，可以直接在 JUnit 里用
 * 合成的文本块测：校历样式各校不同，先把「认日期、认周次」这条纯逻辑钉住，再谈界面。
 *
 * ## 识别口径
 *
 * - 日期两种写法都认：`2026-09-07` / `2026/9/7` / `2026年9月7日`，以及没有年份的 `9月7日`。
 * - 周次认「第 1 周」「第16周」；总周次认「共 16 周」「教学周 16」，认不到就取出现过的最大周次。
 * - 没有年份的中文日期按**学年边界**补年份：8–12 月属于当年学年，1–7 月属于上一学年。
 */
object CalendarOcrParser {

    private val isoDate = Regex("(\\d{4})[-/.年](\\d{1,2})[-/.月](\\d{1,2})")
    private val cnDate = Regex("(\\d{1,2})月(\\d{1,2})日")
    private val weekNo = Regex("第\\s*(\\d{1,2})\\s*周")

    /**
     * 总周次。「共 16 周」「总计 16 周」数字后面带「周」，
     * 而「教学周 16」「学期周 16」「周数 16」通常**不**带 —— 所以结尾那个「周」必须是可选的。
     * 原写法强制它存在，于是注释里承诺能认的「教学周 16」一次都认不出来。
     */
    private val totalWeeksRegex = Regex("(?:共|总计|教学周|学期周|周数)\\s*(\\d{1,2})\\s*周?")

    fun parse(
        blocks: List<OcrTextBlock>,
        nowEpochDay: Long = EpochDays.today()
    ): CalendarOcrResult {
        val notes = mutableListOf<String>()
        val lines = groupLines(blocks)

        val dateByWeek = LinkedHashMap<Int, LocalDate>()
        val allDates = mutableListOf<LocalDate>()
        var explicitTotal: Int? = null
        var maxWeek = 0

        val now = LocalDate.ofEpochDay(nowEpochDay)

        for (line in lines) {
            val week = weekNo.find(line)?.groupValues?.get(1)?.toIntOrNull()
            if (week != null) maxWeek = maxOf(maxWeek, week)

            val total = totalWeeksRegex.find(line)?.groupValues?.get(1)?.toIntOrNull()
            if (total != null && total in 1..60) explicitTotal = total

            val date = extractDate(line, now)
            if (date != null) {
                allDates += date
                if (week != null) dateByWeek.putIfAbsent(week, date)
            }
        }

        val totalWeeks = explicitTotal ?: maxWeek.takeIf { it > 0 }

        val startFromWeek = dateByWeek[1]
        val endFromWeek = totalWeeks?.let { dateByWeek[it] }
        val start = startFromWeek ?: allDates.minOrNull()
        val end = endFromWeek ?: allDates.maxOrNull()

        if (allDates.isEmpty()) {
            notes += "没有从这份文档里认出任何日期，建议换一张更清晰、日期完整的校历"
        }
        // 兜底要**说出来**。原先只判断 start/end 是否为 null，但用 min/max 兜过之后
        // 它们几乎不可能为 null，于是「没认出学期开始日期」这句永远不出现 ——
        // 用户看到的是一个被静默替换成「文档里最早的那天」的开始日期。
        // 校历里混进报到日、放假通知之类日期的场景并不少见。
        if (startFromWeek == null && start != null) {
            notes += "没找到「第 1 周」对应的日期，学期开始按文档中最早的一天（$start）推测，请核对"
        }
        if (endFromWeek == null && end != null && totalWeeks != null) {
            notes += "没找到第 $totalWeeks 周对应的日期，学期结束按文档中最晚的一天（$end）推测，请核对"
        }
        if (start == null) notes += "没认出学期开始日期"
        if (end == null) notes += "没认出学期结束日期"
        if (totalWeeks == null) notes += "没认出教学周数"

        val startEpoch = start?.toEpochDay()
        val firstMonday = startEpoch?.let { EpochDays.mondayOf(it) }

        return CalendarOcrResult(
            startEpochDay = startEpoch,
            firstMondayEpochDay = firstMonday,
            endEpochDay = end?.toEpochDay(),
            totalWeeks = totalWeeks,
            foundDateCount = allDates.size,
            notes = notes
        )
    }

    /** 按 y 坐标粗分一行，行内按 x 排序拼起来：OCR 常把一行拆成多个块。 */
    private fun groupLines(blocks: List<OcrTextBlock>): List<String> {
        val buckets = LinkedHashMap<Int, MutableList<OcrTextBlock>>()
        for (block in blocks) {
            val key = (block.top / 12f).toInt()
            buckets.getOrPut(key) { mutableListOf() } += block
        }
        return buckets.values.map { row ->
            row.sortedBy { it.left }.joinToString(" ") { it.text.trim() }
        }.filter { it.isNotBlank() }
    }

    private fun extractDate(line: String, now: LocalDate): LocalDate? {
        isoDate.find(line)?.let { m ->
            val y = m.groupValues[1].toIntOrNull() ?: return null
            val mo = m.groupValues[2].toIntOrNull() ?: return null
            val d = m.groupValues[3].toIntOrNull() ?: return null
            return runCatching { LocalDate.of(y, mo, d) }.getOrNull()
        }
        cnDate.find(line)?.let { m ->
            val mo = m.groupValues[1].toIntOrNull() ?: return null
            val d = m.groupValues[2].toIntOrNull() ?: return null
            val year = inferYear(now, mo)
            return runCatching { LocalDate.of(year, mo, d) }.getOrNull()
        }
        return null
    }

    /** 没有年份时按学年边界补：8–12 月属于当年，1–7 月属于上一学年。 */
    private fun inferYear(now: LocalDate, month: Int): Int = when {
        month >= 8 -> now.year
        now.monthValue >= 8 -> now.year + 1
        else -> now.year
    }
}
