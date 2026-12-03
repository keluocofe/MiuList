package com.example.data.source.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「教务系统打印课表」解析器的回归测试，夹具是**一份真实班级课表 PDF 的 OCR 结果**
 * （84 个文本块，含 ML Kit 把相邻几列并进同一个块、把「星期三」认成「垦期三」、
 * 把 ★ 认成「大」这些真实缺陷）。
 *
 * 钉住四件事：
 * 1. 合并块按 `|` 切开后能正确归回各列，不会被整块塞进一列；
 * 2. 课程名可能折成两三行，拼接后去尾标记得出完整名字；
 * 3. 节次取 `(N-M节)` 里的数字，不依赖课程块跨了几行；
 * 4. 单双周 `(单)`、单周 `第5周` 都要展开成具体周号集合。
 */
class CompactTimetableParserTest {

    private fun fixture(): List<OcrTextBlock> {
        val stream = checkNotNull(javaClass.classLoader?.getResourceAsStream("real-timetable-ocr.tsv")) {
            "缺少夹具 real-timetable-ocr.tsv"
        }
        return stream.bufferedReader(Charsets.UTF_8).readLines()
            .filter { it.isNotBlank() }
            .map { line ->
                val parts = line.split('\t')
                OcrTextBlock(
                    text = parts[0],
                    left = parts[1].toFloat(),
                    top = parts[2].toFloat(),
                    right = parts[3].toFloat(),
                    bottom = parts[4].toFloat()
                )
            }
    }

    private fun parse(): LocalScheduleOutcome {
        val blocks = fixture()
        assertTrue("应被判为教务系统紧凑格式", CompactTimetableParser.looksLike(blocks))
        return TimetableParser.parse(blocks, pageWidth = 2122f, pageHeight = 1500f)
    }

    private fun LocalScheduleOutcome.course(name: String): LocalCourse? =
        courses.firstOrNull { it.name.contains(name) }

    @Test
    fun `认出全部十门有固定时段的课`() {
        val outcome = parse()
        assertEquals(
            "课名：${outcome.courses.map { it.name }}",
            10,
            outcome.courses.size
        )
    }

    @Test
    fun `周一两节连排的课落在周一的第1到2节`() {
        val course = checkNotNull(parse().course("化工仪表及自动化")) { "没认出化工仪表及自动化" }
        val slot = course.slots.single()
        assertEquals(1, slot.dayOfWeek)
        assertEquals(1, slot.startPeriod)
        assertEquals(2, slot.endPeriod)
        assertEquals((1..17).toList(), slot.weeks)
        assertEquals("杨鹏", course.teacher)
        assertTrue("教室应取自「场地」：${slot.classroom}", slot.classroom.contains("理工楼132"))
    }

    /**
     * 「仪器分析」在周五 1-2 节和周四 3-4 节各上一次，后者限单周。
     * 周五那一格的课程名被 OCR 认成「仪器分析大」，必须靠去尾噪声并回同一门课，
     * 否则会多出一门叫「仪器分析大」的课。
     */
    @Test
    fun `同名课跨两天合并且单周正确展开`() {
        val course = checkNotNull(parse().course("仪器分析")) { "没认出仪器分析" }
        assertEquals("不应出现「仪器分析大」这种残名", 2, course.slots.size)

        val friday = course.slots.first { it.dayOfWeek == 5 }
        assertEquals(1, friday.startPeriod)
        assertEquals(2, friday.endPeriod)
        assertEquals((1..17).toList(), friday.weeks)

        val thursday = course.slots.first { it.dayOfWeek == 4 }
        assertEquals(3, thursday.startPeriod)
        assertTrue("周四应为单周", thursday.weeks!!.all { it % 2 == 1 })
        assertEquals(listOf(1, 3, 5, 7, 9, 11, 13, 15, 17), thursday.weeks)
    }

    /** `(5-8节)` 跨四行，节次只能从括号里读，不能按占了几行数。 */
    @Test
    fun `跨四行的实验课节次仍取括号里的区间`() {
        val course = checkNotNull(parse().course("化工原理实验")) { "没认出化工原理实验" }
        val slot = course.slots.single()
        assertEquals(2, slot.dayOfWeek)
        assertEquals(5, slot.startPeriod)
        assertEquals(8, slot.endPeriod)
        assertEquals((8..14).toList(), slot.weeks)
        assertEquals("陈斌", course.teacher)
    }

    /** `第5周` 是单周上课，不是 1-5 周。 */
    @Test
    fun `只上第五周的课不会铺成整个学期`() {
        val course = checkNotNull(parse().course("大学生职业发展")) { "没认出职业发展课" }
        assertEquals(listOf(5), course.slots.single().weeks)
        assertEquals(9, course.slots.single().startPeriod)
        assertEquals(11, course.slots.single().endPeriod)
    }

    /** 名字被 OCR 折成两行、且中间夹了合并块的碎字，拼接后仍要得到完整课名。 */
    @Test
    fun `折成两行的长课名要拼回一门课`() {
        val course = checkNotNull(parse().course("习近平新时代")) { "没认出习近平新时代…概论" }
        val slot = course.slots.single()
        assertEquals(4, slot.dayOfWeek)
        assertEquals(5, slot.startPeriod)
        assertEquals(6, slot.endPeriod)
    }

    /** 同一门课的「讲课」与「实验」是两格，但要并成一门课两个时段。 */
    @Test
    fun `讲课与实验两格并成一门课`() {
        val course = checkNotNull(parse().course("计算机辅助化工设计")) { "没认出计算机辅助化工设计" }
        assertEquals(2, course.slots.size)
        assertTrue(course.slots.all { it.dayOfWeek == 5 })
        assertEquals(setOf(5 to 5, 6 to 8), course.slots.map { it.startPeriod to it.endPeriod }.toSet())
    }

    /** 「其他课程」那行没有星期和节次，排不进课表，但要在提示里说出来，不能悄悄丢。 */
    @Test
    fun `其他课程无固定时段要记进提示`() {
        val outcome = parse()
        val reason = outcome.skipReason.orEmpty()
        assertTrue("应提示另有其他课程未导入：$reason", reason.contains("其他课程"))
        assertTrue("应说出是 2 门：$reason", reason.contains("2 门"))
    }
}
