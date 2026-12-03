package com.example.widget

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.calendar.AppZone
import com.example.data.di.AppContainer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar

/**
 * 小组件快照的跨天渲染。Robolectric + 真实 Room（空库）。
 *
 * 这一层要守住的是**「今天」会变**：卡片的日期、星期完全由「渲染那一刻」决定，
 * 和库里有几门课无关。所以即使空库也能验 —— 11/27 渲染出来必须是 11/27 周五，
 * 到了 11/28 必须变成 11/28 周六，而不是继续画前一天。
 *
 * 卡片的翻天入口已经删掉，快照不再接受 dayOffset：任何一次渲染都只能画当下这一天。
 * 这条约束是「卡片显示的时间跟今日不同」那类故障的根，所以单独钉一条用例。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetSnapshotLoaderTest {

    private lateinit var container: AppContainer
    private val loader get() = WidgetSnapshotLoader(container)

    @Before
    fun setUp() {
        container = AppContainer(ApplicationProvider.getApplicationContext<Context>())
    }

    private fun millisOf(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        AppZone.calendar().apply {
            set(year, month - 1, day, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    @Test
    fun `同一天渲染出的日期就是当天`() = runBlocking {
        val snapshot = loader.load(millisOf(2026, 11, 28, 10, 0))

        assertEquals("11/28", snapshot.dateLabel)
        assertEquals("周六", snapshot.weekdayLabel)
    }

    @Test
    fun `跨到第二天后日期与星期一起翻`() = runBlocking {
        val friday = loader.load(millisOf(2026, 11, 27, 10, 0))
        val saturday = loader.load(millisOf(2026, 11, 28, 10, 0))

        assertEquals("11/27", friday.dateLabel)
        assertEquals("周五", friday.weekdayLabel)
        assertEquals("11/28", saturday.dateLabel)
        assertEquals("周六", saturday.weekdayLabel)
    }

    @Test
    fun `跨过零点这一分钟内渲染的就是新的一天`() = runBlocking {
        val beforeMidnight = loader.load(millisOf(2026, 11, 28, 23, 59))
        val afterMidnight = loader.load(millisOf(2026, 11, 29, 0, 1))

        assertEquals("11/28", beforeMidnight.dateLabel)
        assertEquals("11/29", afterMidnight.dateLabel)
        assertEquals("周日", afterMidnight.weekdayLabel)
    }

    @Test
    fun `停留一整夜后再渲染就是新的一天`() = runBlocking {
        // 用户描述的场景：晚上锁屏、第二天中午才亮屏。快照这一层不能再出现
        // 「渲染时刻是 12/2、画出来却是 12/1」的可能 —— 它没有别的日期可画。
        val overnight = loader.load(millisOf(2026, 12, 1, 23, 50))
        val nextNoon = loader.load(millisOf(2026, 12, 2, 12, 8))

        assertEquals("12/1", overnight.dateLabel)
        assertEquals("周二", overnight.weekdayLabel)

        assertEquals("12/2", nextNoon.dateLabel)
        assertEquals("周三", nextNoon.weekdayLabel)
    }

    @Test
    fun `空库时日期照常渲染且列表为空`() = runBlocking {
        // 空库不该让日期变成占位符 —— 周末没有课是常态，日期仍要正确。
        val snapshot = loader.load(millisOf(2026, 11, 28, 10, 0))

        assertTrue(snapshot.courses.isEmpty())
        assertEquals("0节课", snapshot.courseCountLabel)
        assertEquals("11/28", snapshot.dateLabel)
    }
}
