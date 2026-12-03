package com.example.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.example.R

/**
 * 课表小组件列表的**空状态**必须由 adapter 自己给出来。
 *
 * 这一条以前是缺口：空态画在卡片的头部（Provider 那一层），而列表由
 * `RemoteViewsService` 单独取行。两条通道各读一次库，只要列表这次取空
 * （读库超时、adapter 先绑后取），屏幕就会同时出现「右上角写着 3 节课」
 * 和「下面一片空白、连一句提示都没有」。用户看到的「显示异常」就是这个。
 *
 * 现在空列表也返回一行 —— 那一行是说明文字，不是课程。这条用例钉住
 * 「空列表 → 恰好一行 → 那一行是空态布局」。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScheduleListEmptyTest {

    @Test
    fun `没有课程时列表给出恰好一行空态`() {
        // Robolectric 给的是空库，正好等于「今天没课」。
        val service = Robolectric.buildService(ScheduleWidgetService::class.java).create().get()

        val factory = service.onGetViewFactory(
            Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 1)
        )
        factory.onCreate()
        factory.onDataSetChanged()

        assertEquals("空列表也要占一行，否则卡片下方什么都没有", 1, factory.count)
        assertEquals(
            "那一行必须是空态布局",
            R.layout.widget_schedule_empty_row,
            factory.getViewAt(0).layoutId
        )
        assertEquals(1, factory.viewTypeCount)
    }
}
