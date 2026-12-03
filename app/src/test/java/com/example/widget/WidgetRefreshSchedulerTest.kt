package com.example.widget

import com.example.data.calendar.AppZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/**
 * 小组件「下一次唤醒」的时刻计算。
 *
 * 这组测试守的是 11/25 → 11/26 那次停更的复现条件：闹钟只能落在课程边界上，
 * 一旦当天没有下一节课，就再也醒不过来，卡片上的日期停在昨天。
 *
 * 四个必须成立的约束：
 * - 边界在近处 → 精确落在边界（高亮才能在下课那一刻挪走）；
 * - 边界比零点远 → 落在零点（跨天必须醒，否则日期/「今天」全错）；
 * - 边界已经过去 → 不许把闹钟排到过去（那会立刻触发并原地打转）；
 * - 无论哪种情况，都不许超过心跳上限，否则一次调度丢失就等一整天。
 */
class WidgetRefreshSchedulerTest {

    private val heartbeat = 30 * 60 * 1000L

    /** 固定到 2026-11-26 的某个时刻，避免用「现在」跑出依赖执行时间的结果。 */
    private fun at(hour: Int, minute: Int): Long = AppZone.calendar().apply {
        set(2026, Calendar.NOVEMBER, 26, hour, minute, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    /** 同上，但从给定的 now 顺延一天，用来表达「明天同一时刻」。 */
    private fun plusDays(millis: Long, days: Int): Long = AppZone.calendar(millis).apply {
        add(Calendar.DAY_OF_MONTH, days)
    }.timeInMillis

    @Test
    fun `边界在半小时内时精确落在边界`() {
        val now = at(9, 40)
        val boundary = 9 * 60 + 45 // 09:45

        val trigger = WidgetRefreshScheduler.nextTriggerMillis(now, boundary)

        assertEquals(at(9, 45), trigger)
        assertEquals(5 * 60 * 1000L, trigger - now)
    }

    @Test
    fun `当天没有下一节课时落在零点而不是停更`() {
        val now = at(23, 50)

        val trigger = WidgetRefreshScheduler.nextTriggerMillis(now, null)

        // 次日 00:00:05
        assertEquals(plusDays(at(0, 0), 1) + 5_000L, trigger)
        assertTrue("跨零点的唤醒必须早于心跳上限", trigger - now < heartbeat)
    }

    @Test
    fun `边界比零点远时优先零点`() {
        val now = at(23, 50)
        val boundary = 8 * 60 // 明早 08:00

        val trigger = WidgetRefreshScheduler.nextTriggerMillis(now, boundary)

        assertEquals(plusDays(at(0, 0), 1) + 5_000L, trigger)
    }

    @Test
    fun `边界已经过去时不会把闹钟排到过去`() {
        val now = at(9, 40)
        val boundary = 9 * 60 + 30 // 09:30，已过

        val trigger = WidgetRefreshScheduler.nextTriggerMillis(now, boundary)

        assertTrue("触发时刻必须在未来，实际差 ${trigger - now}ms", trigger > now)
    }

    @Test
    fun `远期边界被心跳上限截断`() {
        val now = at(10, 0)
        val boundary = 18 * 60 // 18:00，还有 8 小时

        val trigger = WidgetRefreshScheduler.nextTriggerMillis(now, boundary)

        assertEquals(now + heartbeat, trigger)
    }

    @Test
    fun `任何时刻都不会返回过去或超过心跳`() {
        // 覆盖一天里的各个整点，含零点前后这两个最容易算错的位置。
        listOf(0, 1, 7, 8, 12, 17, 23).forEach { hour ->
            listOf(0, 30, 59).forEach { minute ->
                val now = at(hour, minute)
                listOf(null, 0, 8 * 60, 12 * 60, 23 * 60 + 59).forEach { boundary ->
                    val trigger = WidgetRefreshScheduler.nextTriggerMillis(now, boundary)
                    assertTrue(
                        "now=$hour:$minute boundary=$boundary 排到了过去",
                        trigger > now
                    )
                    assertTrue(
                        "now=$hour:$minute boundary=$boundary 超出心跳上限 ${trigger - now}ms",
                        trigger - now <= heartbeat
                    )
                }
            }
        }
    }
}
