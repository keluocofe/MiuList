package com.example.data.source.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class CalendarOcrParserTest {

    private fun block(text: String, top: Int, left: Int = 0): OcrTextBlock =
        OcrTextBlock(text, left = left.toFloat(), top = top.toFloat(), right = (left + 200).toFloat(), bottom = (top + 20).toFloat())

    private fun epoch(year: Int, month: Int, day: Int): Long =
        LocalDate.of(year, month, day).toEpochDay()

    @Test
    fun `识别第1周与第16周日期以及总周数`() {
        val blocks = listOf(
            block("2026-2027学年 秋冬学期", top = 10),
            block("第1周 2026-09-07 – 2026-09-13", top = 30),
            block("第16周 2026-12-21 – 2026-12-27", top = 50),
            block("共16周", top = 70)
        )

        val result = CalendarOcrParser.parse(blocks, nowEpochDay = epoch(2026, 9, 1))

        assertEquals(epoch(2026, 9, 7), result.startEpochDay)
        assertEquals(epoch(2026, 12, 21), result.endEpochDay)
        assertEquals(16, result.totalWeeks)
        // 2026-09-07 是周一，首个周一同日。
        assertEquals(epoch(2026, 9, 7), result.firstMondayEpochDay)
        // 每行只取区间首个日期：第 1 周一行、第 16 周一行，共 2 个。
        assertEquals(2, result.foundDateCount)
        assertTrue(result.notes.isEmpty())
    }

    @Test
    fun `起始日不是周一时回推到所在周周一`() {
        val blocks = listOf(
            block("第1周 2026-09-06 – 2026-09-13", top = 30)
        )

        val result = CalendarOcrParser.parse(blocks, nowEpochDay = epoch(2026, 9, 1))

        assertEquals(epoch(2026, 9, 6), result.startEpochDay)
        assertEquals(epoch(2026, 8, 31), result.firstMondayEpochDay)
    }

    @Test
    fun `没有年份的中文日期按学年边界补年份`() {
        // now = 2026 年 11 月；9 月仍属 2026 学年。
        val blocks = listOf(
            block("第1周 9月7日 – 9月13日", top = 30),
            block("第16周 12月21日 – 12月27日", top = 50)
        )

        val result = CalendarOcrParser.parse(blocks, nowEpochDay = epoch(2026, 11, 20))

        assertEquals(epoch(2026, 9, 7), result.startEpochDay)
        assertEquals(epoch(2026, 12, 21), result.endEpochDay)
    }

    @Test
    fun `OCR 完全读不到日期时结果为空并给出提示`() {
        val result = CalendarOcrParser.parse(
            listOf(block("浙江大学 校历", top = 10)),
            nowEpochDay = epoch(2026, 9, 1)
        )

        assertNull(result.startEpochDay)
        assertNull(result.endEpochDay)
        assertNull(result.totalWeeks)
        assertEquals(0, result.foundDateCount)
        assertTrue(result.notes.any { it.contains("任何日期") })
    }

    @Test
    fun `认不到总周数时取出现过的最大周次`() {
        val blocks = listOf(
            block("第1周 2026-09-07", top = 30),
            block("第18周 2027-01-18", top = 50)
        )

        val result = CalendarOcrParser.parse(blocks, nowEpochDay = epoch(2026, 9, 1))

        assertEquals(18, result.totalWeeks)
        assertNotNull(result.endEpochDay)
    }
}
