package com.example.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.RemoteViews
import com.example.MainActivity
import com.example.MiuListApplication
import com.example.R
import com.example.notification.NotificationNavigation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 待办桌面小组件，Material You 风格。
 *
 * 左侧彩色圆角胶囊列每条未完成待办（空心勾选圈 + 标题 + 有截止显示铃铛），
 * 右侧是未完成总数与「+」添加入口。列表**可上下滑动**，数据来自
 * [TodoWidgetService] —— 改前这里是静态 `LinearLayout` 且最多 4 条，
 * 多出来的待办既看不见也没有任何提示。
 */
class TodoWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        val application = context.applicationContext as? MiuListApplication
        if (application == null) {
            android.util.Log.e(
                "MiuWidgetDbg",
                "applicationContext is not MiuListApplication: ${context.applicationContext}"
            )
            return
        }
        val loader = WidgetSnapshotLoader(application.container)
        val pendingResult = goAsync()

        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val snapshot = runCatching { loader.load() }
                    .onFailure { android.util.Log.e("MiuWidgetDbg", "todo snapshot load failed", it) }
                    .getOrNull()
                android.util.Log.i(
                    "MiuWidgetDbg",
                    "todo snapshot=$snapshot date=${snapshot?.dateLabel} todos=${snapshot?.todos?.size}"
                )
                appWidgetIds.forEach { widgetId ->
                    val views = runCatching { buildViews(context, snapshot, widgetId) }
                        .onFailure { android.util.Log.e("MiuWidgetDbg", "todo buildViews failed", it) }
                        .getOrNull() ?: return@forEach
                    manager.updateAppWidget(widgetId, views)
                    // 列表内容归 RemoteViewsService 持有，不显式通知它重取，
                    // 勾掉一条待办后卡片上的数字变了、列表却还是旧的。
                    manager.notifyAppWidgetViewDataChanged(widgetId, R.id.widget_todo_list)
                }
            } catch (error: Throwable) {
                // 协程里未捕获的异常会杀掉整个进程（表现为小组件不刷新 + App 闪退）。
                android.util.Log.e("MiuWidgetDbg", "todo widget update failed", error)
            } finally {
                // goAsync() 只在真实广播上下文里非空；防御性包一层，绝不在这里抛异常。
                runCatching { pendingResult?.finish() }
            }
        }
    }

    private fun buildViews(
        context: Context,
        snapshot: WidgetSnapshot?,
        widgetId: Int
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_todo)
        views.setTextViewText(R.id.widget_todo_count, (snapshot?.todoCount ?: 0).toString())

        val hasTodos = !snapshot?.todos.isNullOrEmpty()
        views.setViewVisibility(R.id.widget_todo_list, if (hasTodos) View.VISIBLE else View.GONE)
        views.setViewVisibility(R.id.widget_todo_empty, if (hasTodos) View.GONE else View.VISIBLE)
        views.setTextViewText(
            R.id.widget_todo_empty,
            if (snapshot == null) "读取待办失败，稍后自动重试" else "没有未完成待办"
        )

        // data 里带 widgetId：同一桌面上的两个待办卡片必须各自持有一条数据源。
        val adapter = Intent(context, TodoWidgetService::class.java).apply {
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
            data = Uri.parse("miulist://widget/todo/list/$widgetId")
        }
        views.setRemoteAdapter(R.id.widget_todo_list, adapter)

        // 点卡片任意位置（含「+」）都落到应用内的待办清单页，而不是停在首页。
        // 列表里每一条再通过 fill-in intent 补上自己的 taskId，见 TodoWidgetService。
        val openChecklist = openChecklistPendingIntent(context)
        views.setOnClickPendingIntent(R.id.widget_todo_root, openChecklist)
        views.setOnClickPendingIntent(R.id.widget_todo_add, openChecklist)
        views.setOnClickPendingIntent(R.id.widget_todo_side, openChecklist)
        views.setPendingIntentTemplate(R.id.widget_todo_list, openChecklist)
        return views
    }

    /**
     * 点卡片打开应用并落到清单页。
     *
     * requestCode 与 data 都和课程表小组件不同，原因见
     * [ScheduleWidgetProvider][com.example.widget.ScheduleWidgetProvider] 的同名方法：
     * [PendingIntent] 的等价性判断不含 extras，两个小组件共用同一个 requestCode 会互相覆盖。
     */
    private fun openChecklistPendingIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            REQUEST_CODE,
            Intent(context, MainActivity::class.java).apply {
                action = NotificationNavigation.ACTION_OPEN
                data = Uri.parse("miulist://widget/todo")
                putExtra(
                    NotificationNavigation.EXTRA_DESTINATION,
                    NotificationNavigation.DEST_CHECKLIST
                )
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    companion object {
        /** 与 [ScheduleWidgetProvider][com.example.widget.ScheduleWidgetProvider] 区分开。 */
        private const val REQUEST_CODE = 2
    }
}
