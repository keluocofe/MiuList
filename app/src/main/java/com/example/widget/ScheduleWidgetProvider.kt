package com.example.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.net.Uri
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
 * 课程表桌面小组件（默认 2 宽 3 高），Material You 风格。
 *
 * 大号日期 + 星期/节数在顶部，下面是**可上下滑动**的课程列表（数据来自
 * [ScheduleWidgetService]）。
 *
 * ## 只画今天：卡片上不再有「翻天」
 *
 * 早先底部有一条「左右箭头 + 位置点」，可以在卡片上翻到别的日期。这条路径整个删掉了：
 *
 * - **它每天都在制造错的那一天**。翻到 +1 之后卡片要一直停在那个偏移量上，跨零点
 *   得靠一次刷新把它落回今天；而闹钟一旦被 ROM 丢掉（下面「刷新」一节会说），
 *   卡片就永远停在前一天，界面上还看不出它是旧的 —— 用户看到的是「12/1 周二」，
 *   而今天已经是 12/2。
 * - **它换来的东西很少**。想看得远一点，点开 App 的课表页本来就是整周视图，
 *   在 2×3 的卡片上一天一天翻是最费劲的那种查法。
 * - 少一条「每张卡片各自存一份状态」的路径，也就少了「同一个 id 被复用后继承旧日期」
 *   「两个卡片互相打架」这些分支 —— 卡片现在是无状态的：**渲染那一刻的今天就是它显示的那天**。
 *
 * 代价是 [WidgetDayOffset] 整个对象被删掉了。它当年存在的唯一理由就是这条翻天路径。
 *
 * ## 刷新：闹钟负责准点，作业（JobScheduler）负责醒后补齐
 *
 * 见 [WidgetRefreshScheduler] 与 [WidgetJobScheduler] 的注释。这里只负责在**任何一次**
 * 更新里把两条链路都重新接上：装包、重新添加组件、桌面主动刷新、用户从通知点进来，
 * 都会走到 [onUpdate]。
 */
class ScheduleWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        val application = context.applicationContext as? MiuListApplication
        if (application == null) {
            // 混淆后 applicationContext 若不是本应用 Application，小组件会永久停在
            // initialLayout（一块空卡片），而且在外部完全看不出原因 —— 打一行日志。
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
                // 所有实例画的是同一天，所以只读一次库。读失败也要把「读取失败」画出来，
                // 不能让卡片停在上一帧 —— 那正是「显示异常」最容易被误认为数据错误的情形。
                val snapshot = runCatching { loader.load() }
                    .onFailure {
                        android.util.Log.e("MiuWidgetDbg", "schedule snapshot load failed", it)
                    }
                    .getOrNull()

                appWidgetIds.forEach { widgetId ->
                    val views = runCatching { buildViews(context, snapshot, widgetId) }
                        .onFailure { android.util.Log.e("MiuWidgetDbg", "schedule buildViews failed", it) }
                        .getOrNull() ?: return@forEach
                    manager.updateAppWidget(widgetId, views)
                    // 光换掉表单不够：列表内容由 RemoteViewsService 单独持有，
                    // 不显式通知它重取，列表会停在上一份数据上（头部日期已经换了、
                    // 下面还是昨天的课 —— 这是用户报的「显示异常」里最常见的一种）。
                    manager.notifyAppWidgetViewDataChanged(widgetId, R.id.widget_schedule_list)
                }

                // 两条兜底链路每次更新都重接一遍。原先只有「进程启动」和「闹钟到点」
                // 两处排闹钟，一旦某次调度把链断了，就没有第三条路径把它接回来。
                runCatching { WidgetJobScheduler.ensure(context) }
                    .onFailure { android.util.Log.w("MiuWidgetDbg", "排小组件作业失败", it) }
                runCatching { WidgetRefreshScheduler.rescheduleNext(context, application) }
                    .onFailure { android.util.Log.w("MiuWidgetDbg", "重排小组件闹钟失败", it) }
            } catch (error: Throwable) {
                // 协程里未捕获的异常会直接杀掉进程（桌面上看就是小组件没刷、App 闪退）。
                android.util.Log.e("MiuWidgetDbg", "schedule widget update failed", error)
            } finally {
                // goAsync() 只在真实广播上下文里非空；防御性包一层，绝不在这里抛异常。
                runCatching { pendingResult?.finish() }
            }
        }
    }

    private fun buildViews(context: Context, snapshot: WidgetSnapshot?, widgetId: Int): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_schedule)
        // 「7/24」→ 月「7/」淡灰 + 日「24」深色粗体高亮
        val dateParts = (snapshot?.dateLabel.orEmpty()).split('/')
        val monthPart = if (dateParts.size >= 2) "${dateParts[0]}/" else ""
        val dayPart = if (dateParts.size >= 2) dateParts[1] else dateParts.firstOrNull().orEmpty()
        views.setTextViewText(R.id.widget_schedule_month, monthPart)
        views.setTextViewText(R.id.widget_schedule_day, dayPart)
        views.setTextViewText(R.id.widget_schedule_weekday, snapshot?.weekdayLabel.orEmpty())
        views.setTextViewText(R.id.widget_schedule_count, snapshot?.courseCountLabel.orEmpty())

        // 这里**只**决定列表挂不挂数据源，不再管空态：空态是 adapter 的一行
        // （见 ScheduleWidgetService 的类注释）。头部与列表各画各的空态，
        // 迟早会画出一边有、一边没有的自相矛盾画面。

        // 列表内容由 ScheduleWidgetService 提供。data 里带 widgetId 是必须的：
        // 两个课表卡片的 adapter intent 若完全相等，桌面会把它们当成同一个数据源。
        val adapter = Intent(context, ScheduleWidgetService::class.java).apply {
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
            data = Uri.parse("miulist://widget/schedule/list/$widgetId")
        }
        views.setRemoteAdapter(R.id.widget_schedule_list, adapter)

        // 整张卡片（含头部日期）点了打开应用落总览页。列表区域的行点击由
        // 上面的模板 + 行内 fill-in intent 合成，缺席任意一半都点不动。
        val openApp = openAppPendingIntent(context)
        views.setOnClickPendingIntent(R.id.widget_schedule_root, openApp)
        views.setOnClickPendingIntent(R.id.widget_schedule_header, openApp)
        views.setPendingIntentTemplate(R.id.widget_schedule_list, openApp)
        return views
    }

    /**
     * 点卡片打开应用并落到总览页。
     *
     * requestCode 与 data 都和待办小组件不同 —— 这是**必须**的，不是保险：
     * [PendingIntent] 的等价性只看 requestCode 和 Intent 的 action/data/type/class，
     * **不看 extras**。两个小组件如果都用 `getActivity(context, 0, 同 action 同 class)`，
     * 系统会认为它们是同一个对象，`FLAG_UPDATE_CURRENT` 让后刷新的那个把
     * `EXTRA_DESTINATION` 覆盖掉 —— 结果点课程表也跳到待办的页面。
     */
    private fun openAppPendingIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            REQUEST_CODE_OPEN,
            Intent(context, MainActivity::class.java).apply {
                action = NotificationNavigation.ACTION_OPEN
                data = Uri.parse("miulist://widget/schedule")
                putExtra(
                    NotificationNavigation.EXTRA_DESTINATION,
                    NotificationNavigation.DEST_DASHBOARD
                )
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    companion object {
        /** 与 [TodoWidgetProvider] 的 requestCode 区分开，见 [openAppPendingIntent]。 */
        private const val REQUEST_CODE_OPEN = 1
    }
}
