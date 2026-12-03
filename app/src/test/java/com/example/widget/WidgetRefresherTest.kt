package com.example.widget

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 刷新器发出的更新广播。
 *
 * 这条链是「打开 App 后卡片会不会被修正」的关键：App 回前台只能通过这条广播
 * 让系统用**真实的 Provider 实例**回调 onUpdate（直接 new 一个 Provider 调 onUpdate
 * 会在 goAsync 上崩，见 WidgetRefresher 的注释）。所以至少要守住两件事：
 *
 * - 两个组件各发一条，不能只刷课表漏掉待办；
 * - 广播里要带上实例 id，否则系统不知道要刷哪几张卡片。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetRefresherTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `两个组件各收到一条带实例 id 的更新广播`() {
        val manager = AppWidgetManager.getInstance(context)
        val shadowManager = shadowOf(manager)
        shadowManager.createWidget(ScheduleWidgetProvider::class.java, R.layout.widget_schedule)
        shadowManager.createWidget(TodoWidgetProvider::class.java, R.layout.widget_todo)

        WidgetRefresher.refreshAll(context)

        val updates = shadowOf(context as Application).broadcastIntents
            .filter { it.action == AppWidgetManager.ACTION_APPWIDGET_UPDATE }

        assertEquals("课表与待办都要刷，不能漏", 2, updates.size)
        val components = updates.mapNotNull { it.component?.className }
        assertTrue(components.contains(ScheduleWidgetProvider::class.java.name))
        assertTrue(components.contains(TodoWidgetProvider::class.java.name))
        updates.forEach { intent ->
            val ids = intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS)
            assertTrue("广播必须带实例 id，否则系统不知道刷哪张卡片", ids != null && ids.isNotEmpty())
        }
    }

    @Test
    fun `没有挂载组件时什么都不发`() {
        WidgetRefresher.refreshAll(context)

        val updates = shadowOf(context as Application).broadcastIntents
            .filter { it.action == AppWidgetManager.ACTION_APPWIDGET_UPDATE }

        // 桌面上没有卡片时不该白广播一轮，更不该因此读库。
        assertTrue(updates.isEmpty())
    }
}
