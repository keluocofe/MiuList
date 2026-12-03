package com.example.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import com.example.MiuListApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 「屏幕亮了 / 解锁了」→ 立刻把小组件拉回当下。
 *
 * ## 为什么这条只能用运行时注册
 *
 * [Intent.ACTION_SCREEN_ON] 是**只能动态注册**的广播：清单里声明了也收不到
 * （系统只发给活着的进程）。所以在 [MiuListApplication.onCreate] 里注册一次，
 * 有效期跟着进程走。
 *
 * 它补的正是用户描述的那个空档：**深度睡眠期间闹钟被 ROM 清掉，第二天亮屏时
 * 没有任何东西把卡片拉回来**。亮屏是「用户马上就会看到桌面」的那一刻，
 * 在这里刷新，比任何后台调度都更贴近「他需要它是新的」这个时刻。
 *
 * 进程被回收时这条通道自然不存在 —— 那种情况下靠 [WidgetRefreshJobService]
 * 恢复作业来补（作业在设备退出 Doze 后会跑），两条通道的覆盖范围不重叠。
 */
class WidgetWakeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_SCREEN_ON && action != Intent.ACTION_USER_PRESENT) return

        // 亮屏和紧接着的解锁是两次广播，间隔通常不到两秒。一次就够，
        // 两次都刷等于把同一份数据读两遍、往桌面推两遍。
        val now = SystemClock.elapsedRealtime()
        if (now - lastRefreshAt < THROTTLE_MS) return
        lastRefreshAt = now

        val app = context.applicationContext as? MiuListApplication ?: return
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                WidgetRefresher.refreshAll(context)
                // 闹钟很可能已经被睡眠清掉了，这里重新排一次；顺带确认周期作业还在。
                WidgetRefreshScheduler.rescheduleNext(context, app)
                WidgetJobScheduler.ensure(context)
            } catch (error: Throwable) {
                Log.e("MiuWidgetDbg", "亮屏刷新小组件失败", error)
            } finally {
                runCatching { pendingResult.finish() }
            }
        }
    }

    private companion object {
        /** 两次亮屏刷新的最小间隔，挡住「亮屏 + 解锁」这一对广播的第二下。 */
        const val THROTTLE_MS = 5_000L

        /** 进程内的上次刷新时刻，用 elapsedRealtime：不受用户改表影响。 */
        @Volatile
        var lastRefreshAt = 0L
    }
}
