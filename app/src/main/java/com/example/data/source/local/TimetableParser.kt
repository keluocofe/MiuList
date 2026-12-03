package com.example.data.source.local

import com.example.data.model.CourseKeys
import com.example.data.timetable.PeriodTable

/**
 * OCR 课表（截图 / 照片）→ [LocalCourse] 的纯 Kotlin 解析器。
 *
 * ## 为什么抽成纯函数
 *
 * 网格切分、星期 / 节次 / 周次 / 教师 / 教室的字段识别是整条链上最容易「安静出错」的
 * 地方：少认一门课、排错一节，界面上都不会报错。把它放在不依赖 Android 的对象里，
 * 可以用固定的文本块夹具直接跑 JUnit，不必每次出网或开真机。
 *
 * ## 输入形状
 *
 * 浙大钉 / 教务网个人课表截图通常是一张 7 列网格：列头是周一…周日，左侧 gutter 是
 * 节次（第 1-2 节 / 08:00-09:35），单元格内多行依次是课程名、周次、教师、教室。
 * OCR 给回的是带坐标的文本块，本解析器按坐标归到「列 × 行」的格子里，再在格子内
 * 做字段分类。识别不出的条目进 [LocalScheduleOutcome.skipReason]，不静默丢弃。
 *
 * 解析失败的字段一律保守降级：周次认不出 = 每周；节次认不出 = 整条跳过并记原因，
 * 不让一门课排到错误的节次上。
 */
object TimetableParser {

    /** 未配置学期时沿用的周数上界，与 [com.example.data.timetable.WeekSet.FALLBACK_TOTAL_WEEKS] 一致。 */
    private const val FALLBACK_TOTAL_WEEKS = 25

    private val DAY_CN = mapOf(
        "一" to 1, "二" to 2, "三" to 3, "四" to 4,
        "五" to 5, "六" to 6, "日" to 7, "天" to 7
    )
    private val DAY_EN = mapOf(
        "mon" to 1, "tue" to 2, "wed" to 3, "thu" to 4,
        "fri" to 5, "sat" to 6, "sun" to 7
    )

    private val DAY_HEADER_REGEX = Regex("""(?:星期|周)([一二三四五六日天])""")
    // 节次必须带「节」字结尾，否则会把「第1-16周」「西2-504」误判成节次区间。
    private val PERIOD_RANGE_REGEX = Regex("""第?\s*(\d{1,2})\s*[-–—~至]\s*(\d{1,2})\s*节""")
    private val PERIOD_SINGLE_REGEX = Regex("""第?\s*(\d{1,2})\s*节""")
    // gutter 标签允许 OCR 漏字 / 误识：「第1-2节」可能被认成「1-25」（节→5）、丢「第」。
    // 只在左侧 gutter 用这套宽松规则，单元格内仍走上面的严格正则，避免劫走周次 / 教室号。
    private val GUTTER_PERIOD_RANGE_REGEX = Regex("""第?\s*(\d{1,2})\s*[-–—~至]\s*(\d{1,2})""")
    private val GUTTER_PERIOD_SINGLE_REGEX = Regex("""第?\s*(\d{1,2})""")
    private val TIME_RANGE_REGEX = Regex("""(\d{1,2}):(\d{2})\s*[-–—~至]\s*(\d{1,2}):(\d{2})""")
    private val WEEK_RANGE_REGEX = Regex("""第?\s*(\d{1,2})\s*(?:[-–—~至]\s*(\d{1,2}))?\s*周""")
    private val COURSE_CODE_REGEX = Regex("""[A-Za-z]{2,5}\d{3,4}[A-Za-z0-9]*""")
    private val TEACHER_REGEX = Regex("""^[一-龥·]{1,5}(老师|教授|副教授|讲师|助教|导师)$""")

    /**
     * 起止时刻与默认节次对不上时，允许的最大偏差（分钟）。
     *
     * 一节课 45 分钟、课间 10 分钟，正常识别误差远小于 20 分钟；
     * 超过就说明这一格压根不是「时间」字段，宁可退回别的判据也不硬猜。
     */
    private const val PERIOD_TIME_TOLERANCE_MINUTES = 20

    // 注意不要放单字「教」：课程名里的「教学 / 教授」会被误劫成教室。教室号由
    // [ROOM_CODE_REGEX] 兜底，关键词只用于「东教学楼」这类没有编号的教室描述。
    private val ROOM_KEYWORDS = listOf("室", "楼", "馆", "堂", "场", "园", "中心", "校区")
    private val ROOM_CODE_REGEX = Regex("""[A-Za-z0-9]{1,4}[-]?\d{2,3}""")

    fun parse(
        blocks: List<OcrTextBlock>,
        pageWidth: Float,
        pageHeight: Float
    ): LocalScheduleOutcome {
        val cleaned = blocks.filter { it.text.isNotBlank() }
        if (cleaned.isEmpty()) {
            return LocalScheduleOutcome(emptyList(), 0, null)
        }

        // 教务系统打印的课表是「一格一段长文本、字段带标签」，与下面这套
        // 「一行一个字段」的假设不兼容，先交给专用解析器。它一门课都没认出来时
        // 才回落到这里 —— 分流判据是文本特征，不是文件名，判错了也有兜底。
        if (CompactTimetableParser.looksLike(cleaned)) {
            val compact = CompactTimetableParser.parse(cleaned, pageWidth, pageHeight)
            if (compact.courses.isNotEmpty()) return compact
        }

        // 1. 列头：周一…周日 / Mon…Sun。
        val headers = cleaned.mapNotNull { b -> dayOfHeader(b.text)?.let { d -> b to d } }
        val headerBlocks = headers.map { it.first }.toSet()
        val dayByX: List<Pair<Float, Int>> = headers.sortedBy { it.first.centerX }
            .map { it.first.centerX to it.second }

        // 2. 左侧 gutter 的节次标签，用来把纵向坐标切成行带。
        val gutterLabels = cleaned.filter { b ->
            isGutterLabel(b, dayByX, pageWidth)
        }
        val gutterBlocks = gutterLabels.toSet()
        val bands = periodBands(gutterLabels)

        // 3. 其余文本块归到「列 × 行」的格子。
        val cells = LinkedHashMap<CellKey, MutableList<OcrTextBlock>>()
        val skipped = mutableListOf<String>()

        for (block in cleaned) {
            if (block in headerBlocks) continue
            if (block in gutterBlocks) continue

            val day = dayFor(block, dayByX, pageWidth)
            if (day == null) {
                skipped += "无法识别星期：${block.text}"
                continue
            }
            val band = bandFor(block, bands)
            cells.getOrPut(CellKey(day, band)) { mutableListOf() } += block
        }

        // 4. 格子内做字段分类，再按课程自然键合并时段。
        val slotsByKey = LinkedHashMap<String, MutableList<LocalSlot>>()
        val metaByKey = LinkedHashMap<String, LocalCourseMeta>()

        for ((key, cellBlocks) in cells) {
            val lines = cellBlocks
                .sortedWith(compareBy({ it.top }, { it.left }))
                .map { it.text.trim() }
                .filter { it.isNotEmpty() }

            val fields = classify(lines)
            val period = fields.period ?: key.band?.period

            if (fields.name == null) {
                skipped += "课程名无法识别：${lines.joinToString(" ")}"
                continue
            }
            if (period == null) {
                skipped += "「${fields.name}」节次无法识别"
                continue
            }

            val slot = LocalSlot(
                dayOfWeek = key.day,
                startPeriod = period.first,
                endPeriod = period.second,
                classroom = fields.classroom.orEmpty(),
                weeks = fields.weeks
            )
            val courseKey = CourseKeys.compute(fields.code ?: "", fields.name!!, fields.teacher ?: "")
            slotsByKey.getOrPut(courseKey) { mutableListOf() } += slot
            metaByKey.putIfAbsent(
                courseKey,
                LocalCourseMeta(fields.name!!, fields.code, fields.teacher)
            )
        }

        val courses = metaByKey.map { (k, m) ->
            LocalCourse(m.name, m.code, m.teacher, slotsByKey[k].orEmpty())
        }

        return LocalScheduleOutcome(
            courses = courses,
            skipped = skipped.size,
            skipReason = skipped.takeIf { it.isNotEmpty() }?.joinToString("；")
        )
    }

    // ------------------------------------------------------------ 列与行

    private fun dayOfHeader(text: String): Int? {
        val cn = DAY_HEADER_REGEX.find(text.trim())
        if (cn != null) return DAY_CN[cn.groupValues[1]]
        val en = text.trim().lowercase().take(3)
        return DAY_EN[en]
    }

    private fun isGutterLabel(
        block: OcrTextBlock,
        dayByX: List<Pair<Float, Int>>,
        pageWidth: Float
    ): Boolean {
        if (parseGutterPeriod(block.text) == null) return false
        val leftBound = dayByX.firstOrNull()?.first ?: pageWidth * 0.12f
        return block.centerX < leftBound
    }

    private fun dayFor(
        block: OcrTextBlock,
        dayByX: List<Pair<Float, Int>>,
        pageWidth: Float
    ): Int? {
        if (dayByX.isNotEmpty()) {
            val nearest = dayByX.minByOrNull { kotlin.math.abs(it.first - block.centerX) }!!
            return nearest.second
        }
        // 没有列头时按七等分兜底。
        if (pageWidth <= 0f) return null
        val column = (block.centerX / (pageWidth / 7f)).toInt()
        return (column + 1).coerceIn(1, 7)
    }

    private data class Band(val top: Float, val bottom: Float, val period: Pair<Int, Int>?)

    private fun periodBands(labels: List<OcrTextBlock>): List<Band> {
        val sorted = labels.sortedBy { it.centerY }
        return sorted.mapIndexed { i, label ->
            // 课表单元格是顶部对齐、gutter 标签垂直居中的：不能按标签自身高度切带，
            // 否则贴带顶的课程文本会落到带外。带边界取相邻标签中心的中点，首带到页面顶、
            // 末带到页面底。
            val top = if (i == 0) 0f else (sorted[i - 1].centerY + label.centerY) / 2f
            val bottom = if (i == sorted.lastIndex) {
                Float.MAX_VALUE
            } else {
                (sorted[i + 1].centerY + label.centerY) / 2f
            }
            Band(top, bottom, parseGutterPeriod(label.text))
        }
    }

    private fun bandFor(block: OcrTextBlock, bands: List<Band>): Band? =
        bands.firstOrNull { block.centerY in it.top..it.bottom }

    private data class CellKey(val day: Int, val band: Band?)

    // ------------------------------------------------------------ 格子内字段

    private class LocalCourseMeta(val name: String, val code: String?, val teacher: String?)

    private class CellFields {
        var name: String? = null
        var code: String? = null
        var teacher: String? = null
        var classroom: String? = null
        var period: Pair<Int, Int>? = null
        var weeks: List<Int>? = null
    }

    private fun classify(lines: List<String>): CellFields {
        val fields = CellFields()
        val remaining = mutableListOf<String>()

        for (line in lines) {
            when {
                parsePeriod(line)?.also { fields.period = it } != null -> Unit
                parseWeeks(line)?.also { fields.weeks = it } != null -> Unit
                // 教师先于教室：「教授」里的「教」不能被教室关键词先劫走。
                matchTeacher(line)?.also { fields.teacher = it } != null -> Unit
                matchClassroom(line)?.also { fields.classroom = it } != null -> Unit
                else -> remaining += line
            }
        }

        val codeLine = remaining.firstOrNull { COURSE_CODE_REGEX.containsMatchIn(it) }
        if (codeLine != null) {
            fields.code = COURSE_CODE_REGEX.find(codeLine)!!.value
        }
        fields.name = remaining.firstOrNull { it != codeLine }
            ?: remaining.maxByOrNull { it.length }

        return fields
    }

    /** 节次：优先 `第3-4节` / `3-4节`，其次 `第3节`，最后用起止时刻对照表反推。 */
    internal fun parsePeriod(text: String): Pair<Int, Int>? {
        PERIOD_RANGE_REGEX.find(text)?.let { m ->
            val start = m.groupValues[1].toIntOrNull() ?: return null
            val end = m.groupValues[2].toIntOrNull() ?: return null
            if (start in 1..20 && end >= start) return start to end
        }
        PERIOD_SINGLE_REGEX.find(text)?.let { m ->
            val p = m.groupValues[1].toIntOrNull() ?: return null
            if (p in 1..20) return p to p
        }
        TIME_RANGE_REGEX.find(text)?.let { m ->
            val startMinute = m.groupValues[1].toIntOrNull()!! * 60 + m.groupValues[2].toIntOrNull()!!
            val endMinute = m.groupValues[3].toIntOrNull()!! * 60 + m.groupValues[4].toIntOrNull()!!
            return periodsFromTimeRange(startMinute, endMinute)
        }
        return null
    }

    /**
     * 用起止时刻反推节次区间。
     *
     * ## 为什么必须读 [PeriodTable.DEFAULT_PERIODS] 而不是另记一张表
     *
     * 这里原先硬编码了第三份「节次→起始分钟」的表（每两节共用一个时刻，
     * 第 5 节写 13:00）。它与 [PeriodTable.DEFAULT_PERIODS] 只有第 1 节对得上：
     * 默认作息第 2 节是 8:55、第 5 节是 14:00、第 9 节是 18:30，那份表分别写的是
     * 8:00 / 13:00 / 16:55。用它反推，凡是没有明确「第 N 节」标注的格子
     * **节次一定错**，而错位的课表在界面上看不出异常，只是时间对不上。
     *
     * 跨度也改成按**结束时刻**反推，不再写死「两节」：连排三节的课原来会被
     * 截成两节。
     */
    private fun periodsFromTimeRange(startMinute: Int, endMinute: Int): Pair<Int, Int>? {
        val periods = PeriodTable.DEFAULT_PERIODS
        if (periods.isEmpty() || endMinute <= startMinute) return null
        val startIndex = periods.indices.minByOrNull {
            kotlin.math.abs(periods[it].startMinute - startMinute)
        } ?: return null
        // 对不上就宁可不认：OCR 把「8:00」认成「3:00」时，最接近的节次也会给出
        // 一个看似合理的结果，并把整门课排到错误的时段上。
        if (kotlin.math.abs(periods[startIndex].startMinute - startMinute) > PERIOD_TIME_TOLERANCE_MINUTES) {
            return null
        }
        val endIndex = periods.indices
            .filter { it >= startIndex }
            .minByOrNull { kotlin.math.abs(periods[it].endMinute - endMinute) }
            ?: startIndex
        val start = startIndex + 1
        val end = maxOf(endIndex, startIndex) + 1
        return start to end
    }

    /** gutter 专用宽松节次：容忍「第」「节」缺失，或结尾被 OCR 误识成别的字符（如「节」→5）。 */
    internal fun parseGutterPeriod(text: String): Pair<Int, Int>? {
        // 含「周」的是周次行（第1-16周），不是节次标签；宽松正则容易把它误读成节次区间。
        if (text.contains("周")) return null
        GUTTER_PERIOD_RANGE_REGEX.find(text)?.let { m ->
            val start = m.groupValues[1].toIntOrNull() ?: return null
            var end = m.groupValues[2].toIntOrNull()
            // 结尾「节」被误识成数字时，段号会多挂一位（如「3-45」= 3-4 + 5）；
            // 段号合法范围 ≤20，越界就把末位剥掉再认一次。
            if (end == null || end > 20) {
                end = m.groupValues[2].firstOrNull()?.digitToIntOrNull()
            }
            if (start in 1..20 && end != null && end in start..20) return start to end
        }
        GUTTER_PERIOD_SINGLE_REGEX.find(text)?.let { m ->
            val p = m.groupValues[1].toIntOrNull() ?: return null
            if (p in 1..20) return p to p
        }
        return null
    }

    /**
     * 周次：`第1-8周` / `1,3,5周` / 单周 / 双周。
     * 区间与单双周同时出现时取交集；只有单双周时在 1..[FALLBACK_TOTAL_WEEKS] 内展开。
     * 认不出返回 null（= 每周），交给校验期兜底。
     */
    internal fun parseWeeks(text: String): List<Int>? {
        val parity = when {
            text.contains("单周") || text.contains("(单)") || text.contains("（单）") -> 1
            text.contains("双周") || text.contains("(双)") || text.contains("（双）") -> 2
            text.trim() == "单" -> 1
            text.trim() == "双" -> 2
            else -> 0
        }

        val range = WEEK_RANGE_REGEX.find(text)
        val base: List<Int> = when {
            range != null -> {
                val from = range.groupValues[1].toIntOrNull() ?: return null
                val to = range.groupValues[2].takeIf { it.isNotBlank() }?.toIntOrNull() ?: from
                if (from > to) return null
                (from..to).toList()
            }
            parity != 0 -> (1..FALLBACK_TOTAL_WEEKS).toList()
            else -> return null
        }

        val filtered = when (parity) {
            1 -> base.filter { it % 2 == 1 }
            2 -> base.filter { it % 2 == 0 }
            else -> base
        }
        return filtered.takeIf { it.isNotEmpty() }
    }

    private fun matchClassroom(line: String): String? {
        if (line.length > 24) return null
        if (ROOM_KEYWORDS.any { line.contains(it) }) return line
        if (ROOM_CODE_REGEX.containsMatchIn(line)) return line
        return null
    }

    private fun matchTeacher(line: String): String? =
        TEACHER_REGEX.find(line.trim())?.value
}
