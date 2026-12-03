package com.example.data.source.usx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** 用真实校历页验证解析：起止日 / 周数 / 第一周周一 / 作息节数。 */
class UsxCalendarParserTest {

    private fun html(): String =
        javaClass.classLoader.getResource("xl2026.html").readText(Charsets.UTF_8)

    @Test
    fun `parses both terms with correct dates and weeks`() {
        val cal = UsxCalendarParser.parse(html())
        assertEquals(2, cal.terms.size)

        val second = cal.terms.first { it.name.contains("第二学期") }
        assertEquals(LocalDate.of(2026, 3, 2).toEpochDay(), second.startEpochDay)
        assertEquals(LocalDate.of(2026, 3, 2).toEpochDay(), second.firstMondayEpochDay)
        assertEquals(LocalDate.of(2026, 7, 9).toEpochDay(), second.endEpochDay)
        assertEquals(19, second.totalWeeks)
        assertEquals("春夏", second.term)

        val first = cal.terms.first { it.name.contains("第一学期") }
        assertEquals(LocalDate.of(2026, 9, 14).toEpochDay(), first.startEpochDay)
        assertEquals(LocalDate.of(2026, 9, 14).toEpochDay(), first.firstMondayEpochDay)
        assertEquals(LocalDate.of(2027, 1, 21).toEpochDay(), first.endEpochDay)
        assertEquals(19, first.totalWeeks)
        assertEquals("秋冬", first.term)
    }

    @Test
    fun `parses 11 periods with sane times`() {
        val cal = UsxCalendarParser.parse(html())
        assertEquals(11, cal.periods.size)
        assertEquals(8 * 60, cal.periods.first { it.period == 1 }.startMinute)
        assertEquals(8 * 60 + 45, cal.periods.first { it.period == 1 }.endMinute)
        // 第五节下午 13:30 起（冬令时列）
        assertEquals(13 * 60 + 30, cal.periods.first { it.period == 5 }.startMinute)
        assertTrue(cal.periods.all { it.period in 1..11 })
    }
}
