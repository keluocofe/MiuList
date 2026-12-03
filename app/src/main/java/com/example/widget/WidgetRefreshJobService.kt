package com.example.widget

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import com.example.MiuListApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 小组件的「醒后补齐」通道：一条 15 分钟的周期作业。
 *
 * ## 为什么闹钟不够，非要再加一条作业
 *
 * [WidgetRefreshScheduler] 用的 `setExactAndAllowWhileIdle` 在 Doze 里**名义上能响**，
 * 但它有两个在这台机器上反复被证伪的前提：ROM（HyperOS/MIUI）会在深度睡眠时把待发的
 * 闹钟一起清掉；而 `setExactAndAllowWhileIdle` 在 Doze 中还有「每 9 分钟一次」的配额，
 * 配额耗尽后只能等维护窗口 —— 用户第二天中午看到卡片还写着昨天，就是这条链路断了
 * 而没有任何人补上。
 *
 * JobScheduler 的语义与此不同，正好补上缺的那块：
 *
 * - 作业**不丢**：错过的时间点在设备退出 Doze 后会补跑，而不是像闹钟那样需要一个
 *   新的触发源；
 * - 作业**跨进程/跨重启**：`setPersisted(true)` 之后连重启都不用重新注册；
 * - 作业**不在乎被延迟多久**：它只要求「最终跑一次」，这与「小组件内容最终要和
 *   当下一致」是同一种要求，而闹钟要求的是「在某一刻跑」。
 *
 * 两条通道各自负责一件事，谁也替代不了谁：
 *
 * | 通道 | 负责 |
 * |---|---|
 * | 闹钟（exact） | 下课那一刻准时把「进行中」高亮挪走 —— 差一分钟都看得出来 |
 * | 作业（15 min） | 睡醒之后把卡片拉回今天 —— 迟到十分钟没人会发现 |
 *
 * 15 分钟是 `JobInfo.setPeriodic` 允许的下限，也是系统的心跳粒度；再密只是空转。
 */
class WidgetRefreshJobService : JobService() {

    override fun onStartJob(params: JobParameters?): Boolean {
        val app = applicationContext as? MiuListApplication ?: return false
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                WidgetRefresher.refreshAll(this@WidgetRefreshJobService)
                // 作业跑完顺手把闹钟也接上：这条路径本来就是「别人都失败了」时才走的，
                // 更不能假设闹钟还活着。
                WidgetRefreshScheduler.rescheduleNext(this@WidgetRefreshJobService, app)
            } catch (error: Throwable) {
                Log.e(TAG, "小组件作业刷新失败", error)
            } finally {
                params?.let { jobFinished(it, false) }
            }
        }
        // true = 还有活没干完，别在这一刻就回收
        return true
    }

    /** 被系统打断（切飞行模式、省电模式收紧）时返回 true，让系统稍后重跑。 */
    override fun onStopJob(params: JobParameters?): Boolean = true

    private companion object {
        const val TAG = "MiuWidgetDbg"
    }
}

/** 只负责把上面那条作业挂上去，重复调用无副作用。 */
object WidgetJobScheduler {

    /** 固定 id：一个应用只留一条小组件作业，重排就是替换。 */
    private const val JOB_ID = 7411

    /** 周期下限（JobInfo 的要求）。 */
    private const val INTERVAL_MS = 15 * 60 * 1000L

    /** 弹性窗口：让系统把唤醒集中到已经有别的东西在醒的时刻，少一次独立唤醒。 */
    private const val FLEX_MS = 5 * 60 * 1000L

    fun ensure(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        // 已经挂着就不动它。反复 schedule 同 id 会重置周期计时，
        // 而 onUpdate 在一天里会被调很多次 —— 每次都重置等于把周期无限推后。
        if (scheduler.getPendingJob(JOB_ID) != null) return
        val info = JobInfo.Builder(JOB_ID, ComponentName(context, WidgetRefreshJobService::class.java))
            .setPeriodic(INTERVAL_MS, FLEX_MS)
            // setPersisted 需要 RECEIVE_BOOT_COMPLETED（清单里已有）；
            // 没有这条权限时它会抛 SecurityException，所以整体包一层。
            .setPersisted(true)
            .build()
        runCatching { scheduler.schedule(info) }
            .onFailure { Log.w(TAG, "小组件周期作业排不上", it) }
    }

    /** 作业是否还挂着。设置页要如实显示 —— 被「深度清理」干掉后用户得看得见。 */
    fun isScheduled(context: Context): Boolean =
        context.getSystemService(JobScheduler::class.java)?.getPendingJob(JOB_ID) != null

    fun cancel(context: Context) {
        context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
    }

    private const val TAG = "MiuWidgetDbg"
}
