package com.example.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.MiuListApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 桌面小组件的「时间驱动刷新」接收器。
 *
 * 系统默认的 updatePeriodMillis（30 分钟）只能兜底，无法在「一节课结束、下一节开始」
 * 的那一刻准时把进行中高亮挪过去。这里补两条触发：
 *   1. 系统时间/时区变化、开机、App 升级 —— 立刻重绘并重排闹钟；
 *   2. 一只闹钟，落在「当前课结束 / 下一节课开始」的最小切换时刻，到点重绘、再排下一次。
 *
 * 每次都只排**一只**闹钟（用固定 requestCode 的 PendingIntent），到点重算，
 * 因此改课、改校历、勾掉待办后不需要追着一批旧闹钟清理。
 *
 * 每条触发都顺手 [WidgetJobScheduler.ensure] 一次：这条闹钟链路断过一次
 * （ROM 在深度睡眠里清掉待发闹钟），而周期作业是**不依赖这条链**的另一条命。
 */
class WidgetRefreshReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? MiuListApplication ?: return
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                // 无论哪种触发，都先用当下时间重绘一次。
                WidgetRefresher.refreshAll(context)
                // 再排下一次课程边界闹钟；刷新器内部会读快照算出切换时刻。
                WidgetRefreshScheduler.rescheduleNext(context, app)
                // 闹钟每次醒来都确认一下周期作业还挂着 —— 用户清过数据或用系统工具
                // 「深度清理」时它会被一起干掉，那样就只剩一条随时会断的命。
                WidgetJobScheduler.ensure(context)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_REFRESH = "com.example.widget.action.REFRESH"
    }
}
