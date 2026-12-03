package com.example.data.source.usx

import com.example.data.calendar.EpochDays
import com.example.data.timetable.PeriodSlot

/**
 * 把绍兴大学官网页 `xl2026.html` 的 HTML 解析成 [UsxCalendar]。
 *
 * ## 为什么按「整块文本 + 正则」，而不是严格的 DOM 树
 *
 * 这一页是学校手工维护的老式表格：周次有的写 `<b>第1周</b>`，有的拆成
 * `<b>第</b><b>2</b><b>周</b>`；「开始上课」还写在「寒假周」那一行的
 * `rowspan` 记事格里，而不是第 1 周那一行。 striking 这些排版细节不携带语义，
 * 所以先把标签剥成纯文本，再在**整个学期块**里按语义抓：
 * - 学期名来自 `<h*>` 标题；
 * - 起止日来自记事里的「X月X日：开始上课 / 学期结束」；
 * - 周数取「第N周」的最大值。
 *
 * 这样学校把记事挪到相邻单元格、给周次多套一层 `<b>`，解析都不受影响。
 *
 * ## 年份
 *
 * 页面里的日期只有「月日」，没有年份。年份由标题里的学年推：
 * - 「2025-2026学年**第二**学期」整段落在 2026 年（2–7 月），用学年末；
 * - 「2026-2027学年**第一**学期」跨年：8–12 月用学年首、1–7 月用学年末。
 */
object UsxCalendarParser {

    // 标题在 stripTags 之后已是纯文本（如「2025-2026学年第二学期」），正则不再依赖 <h*> 标签。
    private val termHeading = Regex(
        "\\d{4}-\\d{4}学年(?:第[一二]学期|秋冬学期|春夏学期)"
    )
    // 「开始上课」必须紧跟日期（可选冒号）：只认本科正式开学那天。
    // 不能放宽成日期后夹任意字，否则会先命中「9月20日：研究生新生开始上课」。
    private val firstMondayNote = Regex("(\\d{1,2})月(\\d{1,2})日[：:]?\\s*开始上课")
    private val endNote = Regex("(\\d{1,2})月(\\d{1,2})日[：:]?\\s*学期结束")
    private val weekNo = Regex("第\\s*(\\d{1,2})\\s*周")
    private val periodRow = Regex("第([一二三四五六七八九十]+)节")

    fun parse(html: String): UsxCalendar {
        val clean = stripTags(stripComments(html))
        val headings = termHeading.findAll(clean).toList()

        val terms = headings.mapIndexedNotNull { index, heading ->
            val name = heading.value
            val blockEnd = headings.getOrNull(index + 1)?.range?.first
                ?: clean.indexOf("上课时间表").takeIf { it > heading.range.first }
                ?: clean.length
            val block = clean.substring(heading.range.first, blockEnd)
            parseTerm(name, block)
        }

        val periodBlock = run {
            val i = clean.indexOf("上课时间表")
            if (i >= 0) clean.substring(i) else ""
        }
        val periods = parsePeriods(periodBlock)
        return UsxCalendar(terms, periods)
    }

    private fun parseTerm(name: String, block: String): UsxTerm? {
        val yearStart = name.take(4).toIntOrNull() ?: return null
        val yearEnd = name.drop(5).take(4).toIntOrNull() ?: return null
        val isSecond = name.contains("第二学期") || name.contains("春夏")

        fun yearOf(month: Int): Int = if (isSecond) {
            // 第二学期整段在次年上半年（2–7 月）
            yearEnd
        } else {
            // 第一学期跨年：8–12 月属学年首年，1–7 月属次年
            if (month >= 8) yearStart else yearEnd
        }

        val startMatch = firstMondayNote.find(block)
        val endMatch = endNote.find(block)
        val weeks = weekNo.findAll(block).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()
        val totalWeeks = weeks.maxOrNull()

        val startDate = startMatch?.let { m ->
            ymd(m.groupValues[1], m.groupValues[2], ::yearOf)
        }
        val endDate = endMatch?.let { m ->
            ymd(m.groupValues[1], m.groupValues[2], ::yearOf)
        }

        val startEpoch = startDate?.toEpochDay() ?: 0L
        val firstMonday = startDate?.let { EpochDays.mondayOf(it.toEpochDay()) } ?: 0L
        val endEpoch = endDate?.toEpochDay() ?: 0L

        return UsxTerm(
            name = name,
            yearSpan = "$yearStart-$yearEnd",
            term = if (isSecond) "春夏" else "秋冬",
            startEpochDay = startEpoch,
            firstMondayEpochDay = firstMonday,
            endEpochDay = endEpoch,
            totalWeeks = totalWeeks ?: 0
        )
    }

    private fun ymd(
        monthRaw: String,
        dayRaw: String,
        yearOf: (Int) -> Int
    ): java.time.LocalDate? {
        val month = monthRaw.toIntOrNull() ?: return null
        val day = dayRaw.toIntOrNull() ?: return null
        return runCatching { java.time.LocalDate.of(yearOf(month), month, day) }.getOrNull()
    }

    /**
     * 从「上课时间表」块解析 11 节作息。
     *
     * 页面给出冬令时（10/1–4/30）与夏令时（5/1–9/30）两列。取**冬令时**那列作为
     * 默认作息（与 App 现有 [PeriodTable.DEFAULT] 的 8:00 起步一致），并在段落里
     * 若能读到夏令时则保留为 [PeriodSlot] 列表的同节次——这里只落一套，避免把
     * 两列时间塞进同一个 period。学校页面本身也是二选一按季节执行。
     *
     * 中文节号 → 数字：四节以内直接读，「十一」单独处理。
     */
    private fun parsePeriods(block: String): List<PeriodSlot> {
        val out = mutableListOf<PeriodSlot>()
        val segmentRegex = Regex("上午|下午|晚上")
        var lastSegment = "上午"
        // 按「节」切，每节拿它后面跟的第一组 HH:mm—HH:mm（冬令时列）
        val timeRegex = Regex("(\\d{1,2}):(\\d{2})\\s*[—–~\\-]\\s*(\\d{1,2}):(\\d{2})")
        var cursor = 0
        while (cursor < block.length) {
            val nextSegment = segmentRegex.find(block, cursor)
            val periodMatch = periodRow.find(block, cursor) ?: break
            // 节标题出现在下一个大节标记之前才归属当前大节
            if (nextSegment != null && nextSegment.range.first < periodMatch.range.first) {
                lastSegment = nextSegment.value
                cursor = nextSegment.range.last + 1
                continue
            }
            lastSegment = when (periodMatch.groupValues[1]) {
                "第五节", "第六节", "第七节", "第八节" -> "下午"
                "第九节", "第十节", "第十一节" -> "晚上"
                else -> "上午"
            }
            val timeStart = periodMatch.range.last + 1
            val nextPeriod = periodRow.find(block, timeStart)
            val sliceEnd = nextPeriod?.range?.first ?: block.length
            val slice = block.substring(timeStart, sliceEnd)
            timeRegex.find(slice)?.let { t ->
                val sh = t.groupValues[1].toInt(); val sm = t.groupValues[2].toInt()
                val eh = t.groupValues[3].toInt(); val em = t.groupValues[4].toInt()
                val p = cnPeriodNumber(periodMatch.groupValues[1])
                if (p > 0) {
                    out += PeriodSlot(p, sh * 60 + sm, eh * 60 + em, lastSegment)
                }
            }
            cursor = if (nextPeriod != null) nextPeriod.range.first else block.length
        }
        return out.distinctBy { it.period }.sortedBy { it.period }
    }

    private fun cnPeriodNumber(raw: String): Int = when (raw) {
        "一" -> 1; "二" -> 2; "三" -> 3; "四" -> 4; "五" -> 5
        "六" -> 6; "七" -> 7; "八" -> 8; "九" -> 9; "十" -> 10
        "十一" -> 11
        else -> raw.toIntOrNull() ?: 0
    }

    private fun stripComments(s: String): String =
        s.replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")

    /** 标签 → 空白，HTML 实体还原；压缩连续空白，保留语义文本。 */
    private fun stripTags(s: String): String {
        val withSpaces = s.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<[^>]+>"), " ")
        return unescape(withSpaces).replace(Regex("\\s+"), " ")
    }

    private fun unescape(s: String): String = s
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
        .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
        .replace("&#160;", " ")
}
