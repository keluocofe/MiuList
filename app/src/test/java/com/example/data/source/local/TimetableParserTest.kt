package com.example.data.source.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * OCR 网格 → 课程的字段识别规则。
 *
 * 夹具是按一张 7 列课表截图手工摆的文本块（坐标为像素），课程名/教师/教室都是虚构值。
 * 这里钉住四处最容易安静出错的规则：
 * 1. 列头「周一…周日」按 x 中心归列；
 * 2. 左侧 gutter 的「第1-2节」按 y 中心归行；
 * 3. 周次区间与单双周取交集（`第1-8周(单)` → 1,3,5,7）；
 * 4. 教师 / 教室 / 周次被识别后，剩下的首行才是课程名。
 */
class TimetableParserTest {

    private fun block(
        text: String,
        centerX: Float,
        centerY: Float,
        width: Float = 80f,
        height: Float = 18f
    ) = OcrTextBlock(
        text = text,
        left = centerX - width / 2,
        top = centerY - height / 2,
        right = centerX + width / 2,
        bottom = centerY + height / 2
    )

    private fun fixture(): List<OcrTextBlock> {
        val blocks = mutableListOf<OcrTextBlock>()
        // 列头：周一 … 周日，x 中心 50、150 … 650。
        listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
            .forEachIndexed { i, label ->
                blocks += block(label, centerX = 50f + 100f * i, centerY = 20f, width = 60f)
            }
        // 左侧 gutter 节次标签。
        blocks += block("第1-2节", centerX = 20f, centerY = 100f, width = 40f)
        blocks += block("第3-4节", centerX = 20f, centerY = 260f, width = 40f)

        // 周一 第1-2 节：高等数学。
        blocks += block("高等数学", centerX = 50f, centerY = 95f)
        blocks += block("第1-16周", centerX = 50f, centerY = 112f)
        blocks += block("王教授", centerX = 50f, centerY = 129f)
        blocks += block("教二-301", centerX = 50f, centerY = 146f)

        // 周三 第3-4 节：大学物理，单周 1-8 周。
        blocks += block("大学物理", centerX = 250f, centerY = 205f)
        blocks += block("第1-8周(单)", centerX = 250f, centerY = 222f)
        blocks += block("李教授", centerX = 250f, centerY = 239f)
        blocks += block("西2-504", centerX = 250f, centerY = 256f)
        return blocks
    }

    @Test
    fun `parses courses day period classroom and weeks`() {
        val outcome = TimetableParser.parse(fixture(), pageWidth = 700f, pageHeight = 900f)
        assertEquals(2, outcome.courses.size)

        val math = outcome.courses.first { it.name == "高等数学" }
        assertEquals("王教授", math.teacher)
        val mathSlot = math.slots.first()
        assertEquals(1, mathSlot.dayOfWeek)
        assertEquals(1, mathSlot.startPeriod)
        assertEquals(2, mathSlot.endPeriod)
        assertEquals("教二-301", mathSlot.classroom)
        assertEquals((1..16).toList(), mathSlot.weeks)

        val physics = outcome.courses.first { it.name == "大学物理" }
        assertEquals("李教授", physics.teacher)
        val physicsSlot = physics.slots.first()
        assertEquals(3, physicsSlot.dayOfWeek)
        assertEquals(3, physicsSlot.startPeriod)
        assertEquals(4, physicsSlot.endPeriod)
        assertEquals("西2-504", physicsSlot.classroom)
        assertEquals(listOf(1, 3, 5, 7), physicsSlot.weeks)
    }

    @Test
    fun `empty input yields no courses`() {
        val outcome = TimetableParser.parse(emptyList(), 700f, 900f)
        assertEquals(0, outcome.courses.size)
        assertNull(outcome.skipReason)
    }

    @Test
    fun `week parser handles range parity and bare parity`() {
        assertEquals(listOf(2, 4, 6, 8), TimetableParser.parseWeeks("第1-8周(双)"))
        assertNotNull(TimetableParser.parseWeeks("单周"))
        assertNull(TimetableParser.parseWeeks("每周"))
    }

    @Test
    fun `period parser reads range single and time`() {
        assertEquals(3 to 4, TimetableParser.parsePeriod("第3-4节"))
        assertEquals(5 to 5, TimetableParser.parsePeriod("第5节"))
        val fromTime = TimetableParser.parsePeriod("10:00-11:35")
        assertNotNull(fromTime)
        assertEquals(3, fromTime!!.first)
    }

    @Test
    fun `gutter period tolerates dropped di and misread jie`() {
        assertEquals(1 to 2, TimetableParser.parseGutterPeriod("1-25"))
        assertEquals(3 to 4, TimetableParser.parseGutterPeriod("3-45"))
        assertEquals(1 to 2, TimetableParser.parseGutterPeriod("第1-2节"))
    }

    private fun raw(        text: String, l: Float, t: Float, r: Float, b: Float
    ) = OcrTextBlock(text, l, t, r, b)

    @Test
    fun `reproduce on-device png blocks`() {
        val blocks = listOf(
            raw("1-25", 21f, 356f, 113f, 381f),
            raw("3-45", 21f, 916f, 112f, 941f),
            raw("周一", 167f, 34f, 234f, 63f),
            raw("高等数学", 146f, 120f, 250f, 146f),
            raw("第1-16周", 147f, 168f, 252f, 193f),
            raw("王教授", 146f, 214f, 222f, 241f),
            raw("教二-301", 146f, 262f, 239f, 286f),
            raw("周二", 319f, 34f, 385f, 63f),
            raw("程序设计基础", 298f, 116f, 451f, 149f),
            raw("第1-12周", 298f, 165f, 402f, 193f),
            raw("张老师", 299f, 213f, 374f, 241f),
            raw("东1-203", 298f, 264f, 386f, 287f),
            raw("周三", 470f, 34f, 537f, 64f),
            raw("周四", 623f, 34f, 688f, 65f),
            raw("大学物理", 437f, 678f, 563f, 709f),
            raw("线性代数", 602f, 680f, 706f, 706f),
            raw("第1-8周(单)第2-16周(双)", 451f, 727f, 751f, 757f),
            raw("李教授", 450f, 774f, 527f, 800f),
            raw("2-504", 484f, 822f, 533f, 847f),
            raw("赵副教授", 602f, 776f, 705f, 801f),
            raw("紫金港-305", 603f, 824f, 724f, 847f),
            raw("周五", 774f, 32f, 839f, 63f),
            raw("周六", 927f, 32f, 993f, 63f),
            raw("周日", 1078f, 32f, 1139f, 65f),
        )
        val outcome = TimetableParser.parse(blocks, 1200f, 1500f)
        assertEquals(4, outcome.courses.size)

        val math = outcome.courses.first { it.name == "高等数学" }
        assertEquals("王教授", math.teacher)
        assertEquals("教二-301", math.slots.first().classroom)
        assertEquals(1, math.slots.first().dayOfWeek)
        assertEquals(1, math.slots.first().startPeriod)
        assertEquals(2, math.slots.first().endPeriod)
        assertEquals((1..16).toList(), math.slots.first().weeks)

        val prog = outcome.courses.first { it.name == "程序设计基础" }
        assertEquals("张老师", prog.teacher)
        assertEquals("东1-203", prog.slots.first().classroom)
        assertEquals(2, prog.slots.first().dayOfWeek)
        assertEquals(1, prog.slots.first().startPeriod)
        assertEquals(2, prog.slots.first().endPeriod)

        val physics = outcome.courses.first { it.name == "大学物理" }
        assertEquals("李教授", physics.teacher)
        assertEquals(3, physics.slots.first().dayOfWeek)
        assertEquals(3, physics.slots.first().startPeriod)
        assertEquals(4, physics.slots.first().endPeriod)

        val algebra = outcome.courses.first { it.name == "线性代数" }
        assertEquals("赵副教授", algebra.teacher)
        assertEquals("紫金港-305", algebra.slots.first().classroom)
        assertEquals(4, algebra.slots.first().dayOfWeek)
        assertEquals(3, algebra.slots.first().startPeriod)
        assertEquals(4, algebra.slots.first().endPeriod)
    }

    @Test
    fun `course name containing jiao is not hijacked as classroom`() {
        val blocks = mutableListOf<OcrTextBlock>()
        blocks += block("周一", centerX = 50f, centerY = 20f, width = 60f)
        blocks += block("第1-2节", centerX = 20f, centerY = 100f, width = 40f)
        blocks += block("高等教学", centerX = 50f, centerY = 95f)
        blocks += block("第1-16周", centerX = 50f, centerY = 112f)
        blocks += block("王教授", centerX = 50f, centerY = 129f)
        blocks += block("教二-301", centerX = 50f, centerY = 146f)

        val outcome = TimetableParser.parse(blocks, 700f, 900f)
        assertEquals(1, outcome.courses.size)
        assertEquals("高等教学", outcome.courses.first().name)
        assertEquals("教二-301", outcome.courses.first().slots.first().classroom)
    }
}
