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
 * 课程表小组件的列表数据源。
 *
 * 为什么需要它：桌面小组件只能用 [RemoteViews]，而 [RemoteViews] 的手势事件不会
 * 传给宿主 —— 普通的 `LinearLayout` 里塞多少行都**不可能**滚动。能滚的只有
 * `ListView` / `GridView` 这类「集合控件」（widget collection），而集合控件的数据
 * 必须由一个 [RemoteViewsService] 提供，桌面通过 BIND_REMOTEVIEWS 绑上来按需取行。
 *
 * 所以上下滚动不是加个 `ScrollView` 就有的事：布局、数据源、Manifest 声明三处
 * 缺一不可，漏掉任何一处，控件会一直停在加载态（转圈或空白）而不是报错。
 *
 * 每次 [ScheduleListFactory.onDataSetChanged] 都重新读库，是因为勾掉待办、改课、
 * 跨天之后列表内容都会变，而集合控件没有「局部更新某一行」的能力 —— 只能整份重取。
 *
 * ## 空状态也是列表的一行
 *
 * 卡片头部（日期/节数）由 Provider 用 RemoteViews 写，列表由这里按需取行 —— 两条
 * 通道各自读一次库。曾经把「这一天没有课程」画在头部那一层，于是只要列表这次取空了
 * （读库超时、adapter 先绑后取），屏幕上就出现「右上角写着 3 节课、下面空白」的
 * 自相矛盾画面。现在空态是 adapter 的一行：有没有课这件事只有一个答案来源。
 */
class ScheduleWidgetService : RemoteViewsService() {

    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        ScheduleListFactory(
            context = applicationContext,
            widgetId = intent.getIntExtra(
                AppWidgetManager.EXTRA_APPWIDGET_ID,
                AppWidgetManager.INVALID_APPWIDGET_ID
            )
        )
}

private class ScheduleListFactory(
    private val context: Context,
    private val widgetId: Int
) : RemoteViewsService.RemoteViewsFactory {

    private val lines = ArrayList<WidgetCourseLine>()

    /** 空列表时那一行要说什么。读库失败与「今天没课」是两件事，用户能据此判断要不要等。 */
    private var emptyText: String = "今天没有课程"

    override fun onCreate() = Unit

    /**
     * 桌面在后台线程调用这里，允许阻塞 —— 这正是读库的地方。
     *
     * 但「允许阻塞」不等于「可以无限等」：这是绑定在**桌面进程的 UI 线程**上的一次
     * 调用，卡太久会把启动器拖到 ANR。所以给一个硬超时，超时就先给空列表，
     * 下一次刷新再补。
     */
    override fun onDataSetChanged() {
        lines.clear()
        emptyText = "今天没有课程"
        val app = context.applicationContext as? MiuListApplication ?: run {
            Log.e(TAG, "applicationContext is not MiuListApplication, widgetId=$widgetId")
            emptyText = "读取课程失败，稍后自动重试"
            return
        }
        val snapshot = runCatching {
            runBlocking {
                withTimeoutOrNull(LOAD_TIMEOUT_MS) {
                    WidgetSnapshotLoader(app.container).load()
                }
            }
        }.onFailure {
            Log.e(TAG, "schedule list load failed, widgetId=$widgetId", it)
        }.getOrNull()
        if (snapshot == null) {
            Log.w(TAG, "schedule list empty after load, widgetId=$widgetId")
            emptyText = "读取课程失败，稍后自动重试"
            return
        }
        lines += snapshot.courses
    }

    override fun getViewAt(position: Int): RemoteViews {
        // 空列表也要有一行 —— 见类注释「空状态也是列表的一行」。
        if (lines.isEmpty()) {
            val blank = RemoteViews(context.packageName, R.layout.widget_schedule_empty_row)
            blank.setTextViewText(R.id.widget_schedule_empty_text, emptyText)
            return blank
        }
        val row = RemoteViews(context.packageName, R.layout.widget_schedule_row)
        val line = lines.getOrNull(position) ?: return row

        row.setTextViewText(R.id.widget_row_title, "“${line.label}”")
        row.setTextViewText(R.id.widget_row_time, line.timeRange)
        if (line.location.isBlank()) {
            row.setViewVisibility(R.id.widget_row_location, View.GONE)
        } else {
            row.setViewVisibility(R.id.widget_row_location, View.VISIBLE)
            row.setTextViewText(R.id.widget_row_location, line.location)
        }
        row.setImageViewResource(
            R.id.widget_row_dot,
            when (line.state) {
                CourseTimeState.ACTIVE -> R.drawable.widget_dot_active
                CourseTimeState.UPCOMING -> R.drawable.widget_dot
                CourseTimeState.DONE -> R.drawable.widget_dot_done
            }
        )
        val titleColor = if (line.state == CourseTimeState.DONE)
            R.color.widget_text_done else R.color.widget_text_primary
        val detailColor = if (line.state == CourseTimeState.DONE)
            R.color.widget_text_done else R.color.widget_text_secondary
        row.setTextColor(R.id.widget_row_title, context.getColor(titleColor))
        row.setTextColor(R.id.widget_row_time, context.getColor(detailColor))
        row.setTextColor(R.id.widget_row_location, context.getColor(detailColor))

        // 列里的每一项都要自带 fill-in intent，否则点了没有任何反应：
        // 卡片级的 PendingIntent 只是「模板」，真正被点中的是哪一行由这里决定。
        // 落点用总览页的「今日课程」而不是普通总览：用户点的是某一节课，
        // 进去就该停在课程那一段，而不是又得自己找。
        //
        // 同 [TodoWidgetService] 那侧一样：HyperOS 桌面不合并 fill-in，点下去会落到
        // 模板里的落点（普通总览）。这里按平台标准写法保留，合规桌面即按「今日课程」走。
        row.setOnClickFillInIntent(
            R.id.widget_row_root,
            Intent().putExtra(
                NotificationNavigation.EXTRA_DESTINATION,
                NotificationNavigation.DEST_TODAY_COURSES
            )
        )
        return row
    }

    /** 空列表返回 1：那一行是空状态说明，不是课程。 */
    override fun getCount(): Int = if (lines.isEmpty()) 1 else lines.size

    /** 加载中不占位：给 null 让桌面画自己的占位，比自己造一个空行更像原生。 */
    override fun getLoadingView(): RemoteViews? = null

    override fun getViewTypeCount(): Int = 1

    override fun getItemId(position: Int): Long = position.toLong()

    override fun hasStableIds(): Boolean = false

    override fun onDestroy() {
        lines.clear()
    }

    companion object {
        private const val TAG = "MiuWidgetDbg"

        /** 读库硬超时。超时先给空列表，下一次刷新再补，不把桌面卡死。 */
        private const val LOAD_TIMEOUT_MS = 5_000L
    }
}
