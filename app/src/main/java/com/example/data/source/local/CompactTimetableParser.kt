package com.example.data.source.local

import com.example.data.model.CourseKeys

/**
 * 「教务系统打印课表」解析器 —— 针对国内高校教务系统那张课表表的截图。
 *
 * ## 为什么不能沿用 [TimetableParser]
 *
 * [TimetableParser] 假设每个格子里是「课程名 / 周次 / 教师 / 教室」各占一行，
 * 按行做字段分类即可。教务系统打印的课表不是这样：**一个格子只有一段连续长文本**，
 * 形如
 *
 * ```
 * 化工仪表及自动化★
 * (1-2节)1-17周/校区:河西校区/场地:西区理工楼132/教师:杨鹏/选课人数:40/学分:2.0
 * ```
 *
 * 这段文本会被 OCR 断成任意多行（折行位置取决于渲染宽度），所以「一行一个字段」
 * 的前提不成立。真正稳定的是**字段标签**：`(N-M节)`、`N-M周`、`教师:`、`场地:`、
 * `学分:` 这些词在任何一家教务系统的模板里都在。所以这里不猜行，直接按标签抽。
 *
 * ## 两个必须处理的版式陷阱
 *
 * 1. **合并块**：ML Kit 会把同一视觉行里跨列的文字当一个块返回，中间夹着表格竖线
 *    被识别成的 `|`。这种块的 bbox 横跨好几列，按中心点归列会整体错位。
 *    这里按 `|` 切开，再按字符数比例还原每个片段在块内的 x 区间。
 * 2. **左侧 gutter**：节次数字（1/2/3…）和「上午/下午/晚上」在表格最左边，
 *    不属于任何一列。用「首列左边界」一刀切掉，不用再单独识别 gutter。
 *
 * 节次也不从 y 坐标推：`(5-7节)` 里的数字就是权威值，而课程块跨几行并不固定
 * （`(5-8节)` 会跨 5 到 8 四行），按行带切反而容易错位。
 */
object CompactTimetableParser {

    /** 星期表头。`星期一`/`垦期三`/`呈期日` 都是同一栏被 OCR 认花了，一并收。 */
    private val DAY_HEADER_REGEX = Regex("""[星垦呈][期朗]\s*([一二三四五六日天])""")

    private val DAY_CN = mapOf(
        "一" to 1, "二" to 2, "三" to 3, "四" to 4,
        "五" to 5, "六" to 6, "日" to 7, "天" to 7
    )

    /** 正文里的节次声明，如 `(1-2节)`、`（5-5节）`。必须带括号，避免吃掉周次。 */
    private val INLINE_PERIOD_REGEX =
        Regex("""[（(]\s*(\d{1,2})\s*[-–—~至]\s*(\d{1,2})\s*节\s*[）)]""")

    private val WEEK_RANGE_REGEX = Regex("""(\d{1,2})\s*[-–—~至]\s*(\d{1,2})\s*周""")
    private val WEEK_SINGLE_REGEX = Regex("""第\s*(\d{1,2})\s*周""")

    /**
     * 教师名。教务系统打印时常把「教师」二字折到上一行末尾，拼回来是完整的；
     * 但冒号经常被 OCR 丢掉（`师杨鹏/选课人数`），所以 `[:：]` 只能是可选的。
     * 结尾用前瞻截断，避免把「选课人数」「学分」一起吃进名字里。
     */
    private val TEACHER_REGEX = Regex("""(?:教)?师\s*[:：]?\s*(.+?)(?=选课人数|学分|/|／|$)""")

    /** 上课地点。`场地:西区理工楼132`，到「教师」或「选课人数」为止。 */
    private val ROOM_REGEX = Regex("""场\s*地\s*[:：]?\s*(.+?)(?=(?:教)?师\s*[:：]|选课人数|学分|/|／|$)""")

    /** 校区。`校区:河西校区`，到「场地」为止。 */
    private val CAMPUS_REGEX = Regex("""校\s*区\s*[:：]?\s*(.+?)(?=场\s*地|选课人数|学分|$)""")

    /** 课程名末尾的课程性质标记：★ 讲课 / ☆ 实验 / ◆ 上机 / ■ 实践 / 〇 课外。 */
    private val NAME_TAIL_NOISE = setOf('★', '☆', '◆', '■', '〇', '●', '◎', '◇', '＊', '*')

    /** 明细行特征：出现这些就说明这一行不是课程名，而是课程属性。 */
    private val DETAIL_MARKERS = listOf("节)", "节）", "周", "教师", "场地", "校区", "学分", "选课人数")

    private const val MAX_NAME_LENGTH = 40
    private const val MAX_PERIOD = 20

    /**
     * 判断这份识别结果是不是「教务系统紧凑格式」。
     *
     * 两个条件同时成立才接管：正文里有多处 `(N-M节)` 括号节次，且出现带标签的
     * `教师:` / `学分:`。浙大钉那种「一行一个字段」的截图不会命中，继续走旧解析器。
     */
    fun looksLike(blocks: List<OcrTextBlock>): Boolean {
        var periods = 0
        var labels = 0
        for (block in blocks) {
            if (INLINE_PERIOD_REGEX.containsMatchIn(block.text)) periods++
            if (block.text.contains("学分") || block.text.contains("教师")) labels++
        }
        return periods >= 3 && labels >= 3
    }

    fun parse(
        blocks: List<OcrTextBlock>,
        pageWidth: Float,
        pageHeight: Float
    ): LocalScheduleOutcome {
        val cleaned = blocks.filter { it.text.isNotBlank() }
        if (cleaned.isEmpty()) return LocalScheduleOutcome(emptyList(), 0, null)

        // 1. 表头：确定 7 列的中心与左右边界。
        val headers = cleaned
            .mapNotNull { b -> dayOfHeader(b.text)?.let { d -> b to d } }
            .distinctBy { it.second }
            .sortedBy { it.first.centerX }
        if (headers.size < 4) return LocalScheduleOutcome(emptyList(), 0, null)

        val centers = headers.map { it.first.centerX to it.second }
        val columnGap = if (centers.size >= 2) {
            (centers.last().first - centers.first().first) / (centers.size - 1)
        } else {
            pageWidth / 7f
        }
        val halfGap = columnGap / 2f
        // 首列左边界再放宽一点：块内文字左对齐，块左边比列中心更贴左，用半宽刚好。
        val firstLeftBound = centers.first().first - halfGap
        val lastRightBound = centers.last().first + halfGap

        // 表头行的底边：它上面全是标题 / 学期字样，不是课表内容。
        val headerBottom = headers.maxOf { it.first.bottom }

        // 2. 过滤：去掉表头、表头以上的页眉、以及左侧 gutter（节次数字、上午/下午）。
        val body = cleaned.filter { b ->
            b !in headers.map { it.first } &&
                b.centerY > headerBottom &&
                b.centerX >= firstLeftBound &&
                b.centerX <= lastRightBound
        }

        // 3. 合并块拆开再逐列归位。
        val byDay = LinkedHashMap<Int, MutableList<OcrTextBlock>>()
        var skipped = 0
        for (piece in body.flatMap { splitMergedBlock(it) }) {
            val day = dayFor(piece, centers) ?: continue
            byDay.getOrPut(day) { mutableListOf() } += piece
        }

        // 4. 每列内按纵向顺序扫，遇到 `(N-M节)` 就开一条新记录，名字取这一行之前攒下的行。
        val slotsByKey = LinkedHashMap<String, MutableList<LocalSlot>>()
        val metaByKey = LinkedHashMap<String, LocalCourseMeta>()
        val problems = mutableListOf<String>()
        var unslotted = 0

        for ((day, pieces) in byDay) {
            val ordered = pieces.sortedWith(compareBy({ it.top }, { it.left }))
            var pendingName = StringBuilder()
            var detail: StringBuilder? = null

            fun flush() {
                val text = detail?.toString().orEmpty()
                detail = null
                if (text.isBlank()) {
                    pendingName = StringBuilder()
                    return
                }
                val period = parseInlinePeriod(text)
                val name = cleanName(pendingName.toString())
                pendingName = StringBuilder()

                if (period == null || name.length < 2) {
                    if (name.length >= 2) problems += "「$name」没认出节次"
                    return
                }
                val slot = LocalSlot(
                    dayOfWeek = day,
                    startPeriod = period.first,
                    endPeriod = period.second,
                    classroom = parseClassroom(text),
                    weeks = parseWeeks(text)
                )
                val teacher = parseTeacher(text)
                val key = CourseKeys.compute("", name, teacher.orEmpty())
                slotsByKey.getOrPut(key) { mutableListOf() } += slot
                metaByKey.putIfAbsent(key, LocalCourseMeta(name, teacher))
            }

            for (piece in ordered) {
                val line = piece.text.replace('|', ' ').replace('｜', ' ').trim()
                if (line.isEmpty()) continue

                when {
                    // 节次行 = 新条目开始。上一门课到此为止，不管它的「学分」有没有认出来。
                    INLINE_PERIOD_REGEX.containsMatchIn(line) -> {
                        if (detail != null) flush()
                        detail = StringBuilder(line)
                    }
                    // 课程名行 = 条目结束的信号。之所以不拿「学分」当结束标记：
                    // 实测有 3 处「学分」被 OCR 认成「学*」「学|」，靠它收尾会漏，
                    // 漏一次就把下一门课的名字吞进上一门的详情里。
                    isNameCandidate(line) -> {
                        if (detail != null) flush()
                        if (pendingName.length + line.length > MAX_NAME_LENGTH) pendingName = StringBuilder()
                        pendingName.append(line)
                    }
                    line.contains("其他课程") -> {
                        // 「其他课程：形势与政策 9-14周」这类没有星期与节次，排不进格子。
                        unslotted += countOtherCourses(line)
                    }
                    // 其余都是上一门课详情的折行（教师名单、场地、学分尾数）。
                    else -> detail?.append(line)
                }
            }
            flush()
        }

        val courses = mergeSimilar(metaByKey.map { (key, meta) ->
            LocalCourse(meta.name, null, meta.teacher, slotsByKey[key].orEmpty())
        }.filter { it.slots.isNotEmpty() })

        skipped = problems.size
        val reason = buildList {
            if (unslotted > 0) add("另有 $unslotted 门「其他课程」没有星期和节次，未导入")
            if (problems.isNotEmpty()) add(problems.distinct().take(3).joinToString("；"))
        }.joinToString("；").takeIf { it.isNotBlank() }

        return LocalScheduleOutcome(courses, skipped, reason)
    }

    // ------------------------------------------------------------ 列定位

    private fun dayOfHeader(text: String): Int? {
        val match = DAY_HEADER_REGEX.find(text.trim()) ?: return null
        return DAY_CN[match.groupValues[1]]
    }

    private fun dayFor(block: OcrTextBlock, centers: List<Pair<Float, Int>>): Int? {
        if (centers.isEmpty()) return null
        val nearest = centers.minByOrNull { kotlin.math.abs(it.first - block.centerX) } ?: return null
        // 离得比一整列还远，说明是版面边缘的碎字，不是课表内容。
        val gap = if (centers.size >= 2) {
            (centers.last().first - centers.first().first) / (centers.size - 1)
        } else {
            Float.MAX_VALUE
        }
        return if (kotlin.math.abs(nearest.first - block.centerX) <= gap) nearest.second else null
    }

    /**
     * 拆开「同一视觉行里跨多列」的块。
     *
     * ML Kit 把相邻格子的文字并成一个块时，中间的表格竖线会以 `|` 出现。按它切开，
     * 再按每段字符数占全长的比例还原 x 区间 —— 中文表格里每个字宽度接近，
     * 这个近似足够把片段归回正确的列（误差远小于一列宽度）。
     */
    private fun splitMergedBlock(block: OcrTextBlock): List<OcrTextBlock> {
        val text = block.text
        if (!text.contains('|') && !text.contains('｜')) return listOf(block)

        val parts = mutableListOf<OcrTextBlock>()
        val total = text.length.coerceAtLeast(1)
        val charWidth = block.width / total
        var cursor = 0
        var segmentStart = 0
        for (i in 0..text.length) {
            val atEnd = i == text.length
            if (!atEnd && text[i] != '|' && text[i] != '｜') continue
            val segment = text.substring(segmentStart, i)
            if (segment.isNotBlank()) {
                val left = block.left + cursor * charWidth
                val right = block.left + (cursor + segment.length) * charWidth
                parts += OcrTextBlock(segment.trim(), left, block.top, right, block.bottom)
            }
            cursor += segment.length + 1
            segmentStart = i + 1
        }
        return parts.ifEmpty { listOf(block) }
    }

    // ------------------------------------------------------------ 字段抽取

    private fun parseInlinePeriod(text: String): Pair<Int, Int>? {
        val match = INLINE_PERIOD_REGEX.find(text) ?: return null
        val start = match.groupValues[1].toIntOrNull() ?: return null
        val end = match.groupValues[2].toIntOrNull() ?: return null
        if (start !in 1..MAX_PERIOD || end !in start..MAX_PERIOD) return null
        return start to end
    }

    private fun parseTeacher(text: String): String? =
        TEACHER_REGEX.find(text)?.groupValues?.get(1)
            ?.trim()
            ?.trimEnd('、', ',', '，', '/')
            ?.takeIf { it.isNotBlank() && it.length <= 30 }

    /**
     * 教室优先取「场地」，没有就退回「校区」。教务系统里的「未排地点」是占位词，
     * 当成空串处理 —— 显示成教室号会误导人。
     */
    private fun parseClassroom(text: String): String {
        val room = ROOM_REGEX.find(text)?.groupValues?.get(1)?.trim()?.trim(':', '：', ',', '，', '/', '／', '；', ';')
        if (!room.isNullOrBlank() && !room.contains("未排")) return room
        val campus = CAMPUS_REGEX.find(text)?.groupValues?.get(1)?.trim()?.trim(':', '：', ',', '，', '/', '／', '；', ';')
        return if (!campus.isNullOrBlank()) campus else ""
    }

    /**
     * 周次：`1-17周` 区间、`第5周` 单周、以及 `(单)` / `(双)` 的单双周限定。
     * 认不出返回 null（= 每周），交给学期校验兜底，绝不瞎猜一个区间。
     */
    private fun parseWeeks(text: String): List<Int>? {
        val parity = when {
            text.contains("(单)") || text.contains("（单）") || text.contains("单周") -> 1
            text.contains("(双)") || text.contains("（双）") || text.contains("双周") -> 2
            else -> 0
        }

        val range = WEEK_RANGE_REGEX.find(text)
        val base: List<Int> = if (range != null) {
            val from = range.groupValues[1].toIntOrNull() ?: return null
            val to = range.groupValues[2].toIntOrNull() ?: from
            if (from < 1 || to > 30 || from > to) return null
            (from..to).toList()
        } else {
            val single = WEEK_SINGLE_REGEX.find(text) ?: return null
            val week = single.groupValues[1].toIntOrNull() ?: return null
            if (week < 1 || week > 30) return null
            listOf(week)
        }

        val filtered = when (parity) {
            1 -> base.filter { it % 2 == 1 }
            2 -> base.filter { it % 2 == 0 }
            else -> base
        }
        return filtered.takeIf { it.isNotEmpty() }
    }

    private fun isNameCandidate(line: String): Boolean {
        if (line.length > MAX_NAME_LENGTH) return false
        if (line.all { it.isDigit() || it.isWhitespace() }) return false
        if (DETAIL_MARKERS.any { line.contains(it) }) return false
        // 详情行里的分隔符。教师名单「瑛,赵保雨,金銀櫻」是典型的一行多个名字，
        // 课程名不会用逗号顿号断句，靠这条把它们留在详情里。
        if (line.any { it in ",，、:：/／" }) return false
        if (line.contains("课表") || line.contains("学期") || line.contains("专业")) return false
        return true
    }

    /**
     * 已知的形近误识，按词修正。只收「几乎不可能出现在真实校名里」的组合：
     * 没有课程叫「仅器…」「…捕助…」「…主叉…」，改掉只会更准。
     * 单个字的错误（如「与」认成「手」）不做猜测，留着比改错好。
     */
    private val OCR_WORD_FIXES = listOf(
        "仅器" to "仪器",
        "捕助" to "辅助",
        "主叉" to "主义",
        "手CAD" to "与CAD",
        // 「分析」的第二个字在截图里常被认成「折 / 祈」（笔画细、字号小）。
        // 这两个字不会出现在正常的课名里，放心直接替换。
        "分折" to "分析",
        "分祈" to "分析"
    )

    /** 去掉课程性质标记与多余空白。`仪器分析大` 里的「大」是 ★ 被误识的结果，一并收掉。 */
    private fun cleanName(raw: String): String {
        var name = raw.replace("\n", "").replace(" ", "").replace("|", "").replace("｜", "").trim()
        name = name.trimEnd(*NAME_TAIL_NOISE.toCharArray())
        // 这是个启发式：★ 被 OCR 认成「大」是最常见的误识之一。但它是**无条件**删的，
        // 所以只在足够长的名字上做（≥4 字）。三字课名末字被砍掉会变成另一个词
        // （「体育大」→「体育」还算对，但「XX大」这类简称就废了），代价大于收益。
        if (name.length > 3 && name.endsWith("大")) name = name.dropLast(1)
        for ((wrong, right) in OCR_WORD_FIXES) {
            if (name.contains(wrong)) name = name.replace(wrong, right)
        }
        return name
    }

    /** 「其他课程：A★张三(共6周)/9-14周; B■李四(共2周)/18-19周;」里有几门。 */
    private fun countOtherCourses(line: String): Int {
        val body = line.substringAfter("其他课程", "").trimStart(':', '：')
        if (body.isBlank()) return 0
        return body.split(';', '；').count { it.isNotBlank() }
    }

    // ------------------------------------------------------------ 收尾合并

    /**
     * 同一门课在课表里占两格（讲课 ★ + 实验 ☆）时，两格的课名是各自 OCR 的，
     * 常常差一个形近字：「仪器分析实验」↔「仅器分析实验」、
     * 「计算机辅助化工设计」↔「计算机捕助化工设计」。
     * 按自然键分组会把它拆成两门课，用户看到课表里同名课出现两次。
     *
     * 并回去的条件是三条同时成立：**教师相同**、**名字等长或差一字**、
     * **编辑距离 ≤ 1**。教师相同是关键的一条 —— 只靠名字，两门真不同的课
     * （高等数学 A / B）也可能只差一个字。
     */
    private fun mergeSimilar(courses: List<LocalCourse>): List<LocalCourse> {
        val merged = mutableListOf<LocalCourse>()
        for (course in courses) {
            val twin = merged.firstOrNull { shouldMerge(it, course) }
            if (twin == null) {
                merged += course
            } else {
                val index = merged.indexOf(twin)
                // 名字留先出现的那个：先出现的一般是「讲课」格，字号更大、认得更准。
                merged[index] = twin.copy(slots = twin.slots + course.slots)
            }
        }
        return merged
    }

    /**
     * 两门课该不该并成一门。
     *
     * ## 名字差一个字时，必须有教师做旁证
     *
     * 原先的判据是「教师相同**或一方为空** + 名字差 ≤1 字」。问题出在「一方为空」：
     * 教师没认出来时，名字差一个字就成了唯一依据，而「高等数学 A / B」
     * 「大学物理（上）/（下）」这类**真不同的课**正好只差一个字 —— 一并就把两门课
     * 合成一门，学时和节次全乱。
     *
     * 现在分两种情况：
     * - 名字**完全一致**：教师一致或一方缺失都算同一门（同名课基本就是同一门）；
     * - 名字**差一个字**：必须两侧教师都认出来了、且是同一个人，才认定是
     *   「同一门课的两格各自 OCR 的形近误识」。
     */
    private fun shouldMerge(existing: LocalCourse, incoming: LocalCourse): Boolean {
        val nameA = existing.name
        val nameB = incoming.name
        if (kotlin.math.abs(nameA.length - nameB.length) > 1) return false
        if (!withinOneEdit(nameA, nameB)) return false
        val teacherA = existing.teacher
        val teacherB = incoming.teacher
        if (nameA == nameB) return teacherMatches(teacherA, teacherB)
        if (teacherA.isNullOrBlank() || teacherB.isNullOrBlank()) return false
        return withinOneEdit(teacherA, teacherB)
    }

    /**
     * 教师是否算同一个人。**不能要求字面相等**：同一门课两格的教师名是各自 OCR 的，
     * 「肖慧泉」和「肖意泉」就是同一格里的两种读法（实测出现在同一份课表上）。
     * 一方没认出来时也不否决 —— 那正好是名字相似度该独自决定的情况。
     */
    private fun teacherMatches(a: String?, b: String?): Boolean {
        if (a == b) return true
        if (a.isNullOrBlank() || b.isNullOrBlank()) return true
        return withinOneEdit(a, b)
    }

    /** 判断两个等长/差一字的字符串是否只差一个字符（替换、插入或删除）。 */
    private fun withinOneEdit(a: String, b: String): Boolean {
        if (a == b) return true
        if (kotlin.math.abs(a.length - b.length) > 1) return false
        if (a.length == b.length) {
            var diff = 0
            for (i in a.indices) {
                if (a[i] != b[i] && ++diff > 1) return false
            }
            return true
        }
        val (shorter, longer) = if (a.length < b.length) a to b else b to a
        var i = 0
        var j = 0
        var skipped = false
        while (i < shorter.length && j < longer.length) {
            if (shorter[i] == longer[j]) {
                i++; j++
            } else {
                if (skipped) return false
                skipped = true
                j++
            }
        }
        return true
    }

    private class LocalCourseMeta(val name: String, val teacher: String?)
}
