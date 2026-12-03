package com.example.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.example.MiuListApplication
import com.example.data.calendar.AppZone
import java.util.Calendar

/**
 * 课程表小组件的「下一次唤醒」闹钟调度。
 *
 * 只维护一只闹钟（固定 requestCode 的 PendingIntent），到点由 [WidgetRefreshReceiver]
 * 重绘组件并再排下一次。两个必须覆盖的时刻：
 *
 *   1. **下一节课的边界** —— 让「进行中」高亮在下课那一刻准时挪走；
 *   2. **下一个零点** —— 日期、星期、以及「相对今天几天」这个偏移语义都在零点变化。
 *
 * ## 为什么零点必须单独排（血的教训）
 *
 * 原实现只排课程边界，并且在没有边界时先 `cancel` 再 `return`：
 *
 * ```
 * manager.cancel(pi)
 * val boundaryMinute = ... ?: return   // ← 取消完就什么都不排
 * ```
 *
 * 于是「今天的课上完」或「今天没课」的那一刻，闹钟被取消且永不重设，之后**没有任何
 * 触发器**。实测后果：11/25 晚上最后一节课结束后闹钟消失，11/26 白天卡片上仍然写着
 * 「11/25 周三」，而列表被桌面重新绑定时按当下取数，于是出现「1 节课 + 整片空白」这种
 * 自相矛盾的画面。
 *
 * 且别指望系统兜底：`updatePeriodMillis`（30 分钟）在 MIUI/HyperOS 上并不兑现，
 * manifest 里声明的 `DATE_CHANGED` 也受 Android 12+ 隐式广播限制 —— 同一天里两者
 * 一次都没到。零点只能靠自己的闹钟守。
 */
object WidgetRefreshScheduler {

    /**
     * 唤醒间隔上限：最近的真实触发点再远，也压到 30 分钟后醒一次。
     *
     * 这是拿自家闹钟替代不可靠的 `updatePeriodMillis`，顺便兜住「某次闹钟被系统丢掉」
     * 的情况 —— 最坏情况半小时自愈，而不是等到下一个零点。代价是闲时每天约 48 次唤醒，
     * 每次只读一次本地库（毫秒级），在 Doze 的白名单频率（每 9 分钟一次）之内。
     */
    private const val HEARTBEAT_MILLIS = 30 * 60 * 1000L

    /** 零点后再等 5 秒，避开「恰好 00:00:00 时算出来的仍是昨天」的边界抖动。 */
    private const val MIDNIGHT_GRACE_SECONDS = 5

    suspend fun rescheduleNext(context: Context, app: MiuListApplication) {
        // 读库失败也要排——失败时按「无边界」处理，只靠零点与心跳，绝不停更。
        // 原实现把 null 直接当成「不排」，一次读库抖动就能让组件永久停在旧画面。
        val boundaryMinute = try {
            WidgetSnapshotLoader(app.container).load().nextBoundaryMinute
        } catch (e: Exception) {
            Log.w(TAG, "读小组件快照失败，本次只按零点与心跳排闹钟", e)
            null
        }
        apply(context, boundaryMinute, System.currentTimeMillis())
    }

    /**
     * 真正设闹钟的那一步，与读库解耦，便于单测直接喂时刻。
     *
     * 这里**不再先 cancel**：同 requestCode 的 PendingIntent 再 `set` 一次就是替换旧闹钟，
     * 显式 cancel 只会在后面的分支提前返回时留下「取消了却没重设」的空档。
     */
    internal fun apply(context: Context, boundaryMinute: Int?, nowMillis: Long) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        val triggerAt = nextTriggerMillis(nowMillis, boundaryMinute)
        val pi = refreshPendingIntent(context)

        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()
        try {
            if (canExact) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            } else {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            }
        } catch (e: SecurityException) {
            // Android 12 起精确闹钟要在设置里授权，权限被撤时退化成非精确——仍然会醒。
            Log.w(TAG, "精确闹钟不可用，退化为 setAndAllowWhileIdle", e)
            runCatching { manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi) }
        }
        Log.d(TAG, "小组件下次唤醒：${AppZone.format("MM-dd HH:mm:ss", triggerAt)}（边界=$boundaryMinute）")
    }

    /**
     * 下一次唤醒的绝对时刻 = min(课程边界, 次日零点) 再被心跳上限截断。
     *
     * @param boundaryMinute 「距零点的分钟数」，即课程的切换时刻；null 表示今天已无边界。
     */
    internal fun nextTriggerMillis(nowMillis: Long, boundaryMinute: Int?): Long {
        val candidates = ArrayList<Long>(2)
        if (boundaryMinute != null) candidates.add(boundaryMillisAfter(nowMillis, boundaryMinute))
        candidates.add(nextMidnightMillis(nowMillis))
        return minOf(candidates.min(), nowMillis + HEARTBEAT_MILLIS)
    }

    /** 今天该分钟若已过去，则算明天同一时刻（时钟被手动调过时的兜底）。 */
    private fun boundaryMillisAfter(nowMillis: Long, boundaryMinute: Int): Long {
        val cal = AppZone.calendar(nowMillis).apply {
            set(Calendar.HOUR_OF_DAY, boundaryMinute / 60)
            set(Calendar.MINUTE, boundaryMinute % 60)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= nowMillis) cal.add(Calendar.DAY_OF_MONTH, 1)
        return cal.timeInMillis
    }

    /** 次日零点（留 5 秒余量）。跨零点必须醒一次，否则日期与「今天/明天」全部错位。 */
    private fun nextMidnightMillis(nowMillis: Long): Long {
        val cal = AppZone.calendar(nowMillis).apply {
            add(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, MIDNIGHT_GRACE_SECONDS)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    private fun refreshPendingIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            REQUEST_REFRESH,
            Intent(context, WidgetRefreshReceiver::class.java).apply {
                action = WidgetRefreshReceiver.ACTION_REFRESH
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private const val REQUEST_REFRESH = 7310
    private const val TAG = "MiuListWidgetRefresh"
}
