package com.example.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import com.example.MiuListApplication
import com.example.R
import com.example.notification.NotificationNavigation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 待办小组件的列表数据源，作用与 [ScheduleWidgetService] 相同：
 * 让待办条能上下滑动。改前这里是静态 `LinearLayout`，最多 4 条，多出来的
 * 直接丢掉 —— 用户看不出「还有几条没显示」。
 *
 * 与课表那侧的区别在点击：课表整张卡片都去总览页，待办每条带 `EXTRA_TASK_ID`，
 * 由外层模板 PendingIntent 合并后送进 Activity，让清单页能定位到具体那一条。
 * 桌面不合并 fill-in 时（如 HyperOS）退化成「只打开清单页」，不会跳错。
 */
class TodoWidgetService : RemoteViewsService() {

    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        TodoListFactory(
            context = applicationContext,
            widgetId = intent.getIntExtra(
                AppWidgetManager.EXTRA_APPWIDGET_ID,
                AppWidgetManager.INVALID_APPWIDGET_ID
            )
        )
}

private class TodoListFactory(
    private val context: Context,
    private val widgetId: Int
) : RemoteViewsService.RemoteViewsFactory {

    private val lines = ArrayList<WidgetTodoLine>()

    override fun onCreate() = Unit

    /** 同 [ScheduleWidgetService]：允许阻塞读库，但必须有硬超时，别把桌面拖到 ANR。 */
    override fun onDataSetChanged() {
        lines.clear()
        val app = context.applicationContext as? MiuListApplication ?: run {
            Log.e(TAG, "applicationContext is not MiuListApplication, widgetId=$widgetId")
            return
        }
        val snapshot = runCatching {
            runBlocking {
                withTimeoutOrNull(LOAD_TIMEOUT_MS) {
                    WidgetSnapshotLoader(app.container).load()
                }
            }
        }.onFailure {
            Log.e(TAG, "todo list load failed, widgetId=$widgetId", it)
        }.getOrNull()
        if (snapshot == null) {
            Log.w(TAG, "todo list empty after load, widgetId=$widgetId")
            return
        }
        lines += snapshot.todos
    }

    override fun getViewAt(position: Int): RemoteViews {
        val row = RemoteViews(context.packageName, R.layout.widget_todo_row)
        val line = lines.getOrNull(position) ?: return row

        row.setTextViewText(
            R.id.widget_todo_title,
            if (line.starred) "★ ${line.title}" else line.title
        )
        row.setViewVisibility(R.id.widget_todo_bell, if (line.alarm) View.VISIBLE else View.GONE)
        row.setInt(
            R.id.widget_todo_capsule,
            "setBackgroundResource",
            TONE_RES[line.tone.coerceIn(0, TONE_RES.lastIndex)]
        )
        // 点某一条 → 打开清单页，并把这一条的 id 交给宿主合并进模板 PendingIntent，
        // 由清单页把目标滚动到视野里并短暂描边定位。
        //
        // 注意（实测）：HyperOS 桌面**不会**把行内的 fill-in 传给模板 —— 点下去到的
        // 是模板里的落点，行内 extras 全丢，于是只落到清单页、不再定位到具体那一条。
        // 这是桌面侧的实现差异，不是这里少写了什么：集合控件里点单行本来就不允许
        // 单独挂 PendingIntent（平台只认模板 + fill-in），所以在不合并 fill-in 的
        // 桌面上没有第二条路可走。代码按标准写法保留，换到合规桌面即生效。
        row.setOnClickFillInIntent(
            R.id.widget_todo_capsule,
            Intent().putExtra(NotificationNavigation.EXTRA_TASK_ID, line.id)
        )
        return row
    }


    override fun getCount(): Int = lines.size

    override fun getLoadingView(): RemoteViews? = null

    override fun getViewTypeCount(): Int = 1

    override fun getItemId(position: Int): Long =
        lines.getOrNull(position)?.id ?: position.toLong()

    override fun hasStableIds(): Boolean = true

    override fun onDestroy() {
        lines.clear()
    }

    companion object {
        private const val TAG = "MiuWidgetDbg"
        private const val LOAD_TIMEOUT_MS = 5_000L

        private val TONE_RES = intArrayOf(
            R.drawable.widget_todo_tone0,
            R.drawable.widget_todo_tone1,
            R.drawable.widget_todo_tone2,
            R.drawable.widget_todo_tone3
        )
    }
}
