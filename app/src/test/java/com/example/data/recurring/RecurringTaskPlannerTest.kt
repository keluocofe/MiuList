package com.example.data.recurring

import com.example.data.local.RecurringRuleEntity
import com.example.data.local.TaskEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 循环规则的命中判定与截止换算。
 *
 * 这几条是循环任务最容易静默出错的地方：单双周反了、周范围差一周、
 * 「次日」算成「当天 23:59」—— 它们都不会崩，只会每天多生成或少生成一条，
 * 而用户要过很久才发现。所以全部用纯函数钉死，不依赖数据库、不依赖系统日期。
 */
class RecurringTaskPlannerTest {

    private fun rule(
        weekdays: String = "1",
        startWeek: Int = 1,
        endWeek: Int = 16,
        parity: Int = RecurringTaskPlanner.PARITY_ALL,
        dueDayMode: Int = RecurringTaskPlanner.DUE_SAME_DAY,
        hour: Int = 23,
        minute: Int = 59
    ) = RecurringRuleEntity(
        title = "交作业",
        startWeek = startWeek,
        endWeek = endWeek,
        weekParity = parity,
        weekdays = weekdays,
        dueDayMode = dueDayMode,
        dueHour = hour,
        dueMinute = minute
    )

    // ---- 星期几 ----

    @Test
    fun `只命中选中的星期几`() {
        val r = rule(weekdays = "1,3")

        assertTrue(RecurringTaskPlanner.occursOn(r, teachingWeek = 5, dayOfWeek = 1))
        assertTrue(RecurringTaskPlanner.occursOn(r, teachingWeek = 5, dayOfWeek = 3))
        assertFalse(RecurringTaskPlanner.occursOn(r, teachingWeek = 5, dayOfWeek = 2))
        assertFalse(RecurringTaskPlanner.occursOn(r, teachingWeek = 5, dayOfWeek = 7))
    }

    @Test
    fun `星期几的脏数据被丢掉而不是抛异常`() {
        assertEquals(listOf(1, 3), RecurringTaskPlanner.parseWeekdays("1,3"))
        assertEquals(listOf(2), RecurringTaskPlanner.parseWeekdays(" 2 , 2 "))
        assertEquals(emptyList<Int>(), RecurringTaskPlanner.parseWeekdays("0,8,abc,,"))
    }

    @Test
    fun `一个都不选时不生成`() {
        assertFalse(RecurringTaskPlanner.occursOn(rule(weekdays = ""), 5, 1))
        assertFalse(RecurringTaskPlanner.isUsable(rule(weekdays = "")))
    }

    // ---- 周范围 ----

    @Test
    fun `在周范围内才生成`() {
        val r = rule(weekdays = "1", startWeek = 3, endWeek = 8)

        assertFalse("第 2 周还没开始", RecurringTaskPlanner.occursOn(r, 2, 1))
        assertTrue("第 3 周是闭区间的起点", RecurringTaskPlanner.occursOn(r, 3, 1))
        assertTrue("第 8 周是闭区间的终点", RecurringTaskPlanner.occursOn(r, 8, 1))
        assertFalse("第 9 周已经结束", RecurringTaskPlanner.occursOn(r, 9, 1))
    }

    // ---- 单双周 ----

    @Test
    fun `单周只在奇数教学周生成`() {
        val r = rule(weekdays = "1", parity = RecurringTaskPlanner.PARITY_ODD)

        assertTrue(RecurringTaskPlanner.occursOn(r, 1, 1))
        assertFalse(RecurringTaskPlanner.occursOn(r, 2, 1))
        assertTrue(RecurringTaskPlanner.occursOn(r, 3, 1))
        assertFalse(RecurringTaskPlanner.occursOn(r, 4, 1))
    }

    @Test
    fun `双周只在偶数教学周生成`() {
        val r = rule(weekdays = "1", parity = RecurringTaskPlanner.PARITY_EVEN)

        assertFalse(RecurringTaskPlanner.occursOn(r, 1, 1))
        assertTrue(RecurringTaskPlanner.occursOn(r, 2, 1))
        assertFalse(RecurringTaskPlanner.occursOn(r, 3, 1))
        assertTrue(RecurringTaskPlanner.occursOn(r, 4, 1))
    }

    // ---- 没有校历 ----

    @Test
    fun `没配校历时忽略周范围与单双周只看星期几`() {
        // 一条「第 10 周才生效、只双周」的规则：没有教学周时这些条件无从判断，
        // 不能因此一条都不生成 —— 与课表对「未配学期」的处理保持一致。
        val r = rule(weekdays = "2", startWeek = 10, endWeek = 12, parity = RecurringTaskPlanner.PARITY_EVEN)

        assertTrue(RecurringTaskPlanner.occursOn(r, teachingWeek = null, dayOfWeek = 2))
        assertFalse(RecurringTaskPlanner.occursOn(r, teachingWeek = null, dayOfWeek = 3))
    }

    // ---- 截止时刻 ----

    @Test
    fun `当天截止落在当天的指定钟点`() {
        val r = rule(dueDayMode = RecurringTaskPlanner.DUE_SAME_DAY, hour = 23, minute = 59)
        // 2026-11-28 = 纪元日 20785
        val due = RecurringTaskPlanner.dueMillis(r, 20785L)

        assertEquals("2026-11-28 23:59", format(due))
    }

    @Test
    fun `次日截止是次日的同一钟点而不是次日深夜`() {
        // 用户设 08:00 就是想「明天早上交」，算成次日 23:59 等于这个选项没有意义。
        val r = rule(dueDayMode = RecurringTaskPlanner.DUE_NEXT_DAY, hour = 8, minute = 0)
        val due = RecurringTaskPlanner.dueMillis(r, 20785L)

        assertEquals("2026-11-29 08:00", format(due))
    }

    // ---- 摘要 ----

    @Test
    fun `摘要说清哪些天与什么时候交`() {
        val r = rule(
            weekdays = "1,3",
            parity = RecurringTaskPlanner.PARITY_ODD,
            dueDayMode = RecurringTaskPlanner.DUE_NEXT_DAY,
            hour = 8,
            minute = 0
        )

        assertEquals("单周 周一、周三 · 次日 08:00", RecurringTaskPlanner.summary(r))
    }

    private fun format(millis: Long): String {
        val sdf = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
        sdf.timeZone = com.example.data.calendar.AppZone.TIME_ZONE
        return sdf.format(java.util.Date(millis))
    }

    // ---- 「这条待办算不算今天的实例」 ----

    @Test
    fun `到期在今天的待办顶替今天的实例`() {
        val today = 20786L // 2026-11-29
        val due = RecurringTaskPlanner.dueMillis(rule(hour = 23, minute = 59), today)

        assertTrue(RecurringTaskPlanner.countsAsTodaysInstance(due, today))
    }

    @Test
    fun `到期在几天后的待办不顶替今天的实例`() {
        // 编辑弹层新建待办的默认截止是几天后。把它当成今天的实例，会让用户设好
        // 「每周日」之后看不到今天的这一条 —— 真实例会一直被跳过。
        val today = 20786L
        val laterDue = RecurringTaskPlanner.dueMillis(rule(), today + 6)

        assertFalse(RecurringTaskPlanner.countsAsTodaysInstance(laterDue, today))
    }

    @Test
    fun `没有截止的待办不顶替今天的实例`() {
        assertFalse(
            RecurringTaskPlanner.countsAsTodaysInstance(
                TaskEntity.NO_DUE_TIMESTAMP,
                20786L
            )
        )
    }
}
