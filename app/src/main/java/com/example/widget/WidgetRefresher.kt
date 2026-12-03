package com.example.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent

/**
 * 数据写库后主动触发两个桌面小组件重绘。
 *
 * **必须走广播，不能反射构造 Provider 实例再直接调 onUpdate。**
 * 曾经这里用 `getDeclaredConstructor().newInstance()` 造一个对象调
 * [android.appwidget.AppWidgetProvider.onUpdate]，导致保存待办后崩溃回桌面：
 * 伪造实例没有真实广播上下文，[android.content.BroadcastReceiver.goAsync] 返回 null，
 * `onUpdate` 末尾 `pendingResult.finish()` 抛 NPE，而它发生在 IO 协程里无人捕获，
 * 整个进程被系统杀掉。发 [AppWidgetManager.ACTION_APPWIDGET_UPDATE] 后由系统用
 * 真正的 receiver 实例回调，生命周期才正确。
 */
object WidgetRefresher {

    private val providers = listOf(
        ScheduleWidgetProvider::class.java,
        TodoWidgetProvider::class.java
    )

    fun refreshAll(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        providers.forEach { providerClass ->
            val component = ComponentName(context, providerClass)
            val ids = manager.getAppWidgetIds(component)
            if (ids.isEmpty()) return@forEach
            val intent = Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).apply {
                setComponent(component)
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
            }
            context.sendBroadcast(intent)
        }
    }
}
