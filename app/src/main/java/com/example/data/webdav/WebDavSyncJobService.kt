package com.example.data.webdav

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
import kotlinx.coroutines.withTimeoutOrNull

/**
 * WebDAV 的**后台拉取**通道：一条 15 分钟的周期作业，只拉不推。
 *
 * ## 为什么不能只靠"回到前台再拉"
 *
 * 另一台设备上改的东西，用户是**在手机上看到它之前不会知道**的。手机放在桌上
 * 一整天不开屏，前一天晚上平板上的改动就一直进不来；而用户第二天打开 App 的
 * 第一眼看到的是旧数据，会以为同步坏了。作业让它在后台自己跟上。
 *
 * ## 为什么和小组件那条作业分开
 *
 * 看上去都是"15 分钟跑一次"，但它们的**成败后果不同**：小组件刷新失败只是卡片旧一会儿，
 * 而这里失败意味着数据没合上。混在一条作业里，一边抛异常就会把另一边一起中断，
 * 日志里也分不清是谁慢了。两条作业、两个 id，互不影响。
 *
 * ## 只拉不推
 *
 * 后台是最不该写文件的地方：设备可能正在被别的 App 挤内存、网络可能是刚连上的
 * 不稳定 Wi-Fi。拉取是幂等的（合并不成就下次再合），推送不是 —— 一次半途失败
 * 的 PUT 有可能让远端只剩半份内容（服务端实现差异）。推送统一交给前台那条
 * 自动保存，它跑在用户正在用手机的时候。
 */
class WebDavSyncJobService : JobService() {

    override fun onStartJob(params: JobParameters?): Boolean {
        val app = applicationContext as? MiuListApplication ?: return false
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                // 20 秒：一次条件 GET + 一次合并绰绰有余，而作业不该无限占着唤醒锁。
                withTimeoutOrNull(TIMEOUT_MS) {
                    app.container.webDavSync.pullIfConfigured()
                }
            } catch (error: Throwable) {
                Log.w(TAG, "WebDAV 后台拉取失败", error)
            } finally {
                params?.let { jobFinished(it, false) }
            }
        }
        // true = 还有活没干完
        return true
    }

    /** 被系统打断时重排：这一条本来就不要求"准时"，要求的是"最终跑过"。 */
    override fun onStopJob(params: JobParameters?): Boolean = true

    private companion object {
        const val TAG = "MiuWebDavDbg"
        const val TIMEOUT_MS = 20_000L
    }
}

/** 只负责把上面那条作业挂上去 / 摘下来。重复调用无副作用。 */
object WebDavSyncJobScheduler {

    /** 与小组件的 7411 分开，理由见 [WebDavSyncJobService] 的类头注释。 */
    private const val JOB_ID = 7412

    /** JobInfo 允许的周期下限。 */
    private const val INTERVAL_MS = 15 * 60 * 1000L

    /** 弹性窗口：让系统把这次唤醒并到已有唤醒上，少一次独立亮机。 */
    private const val FLEX_MS = 5 * 60 * 1000L

    private const val TAG = "MiuWebDavDbg"

    fun ensure(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        // 已经挂着就不动：反复 schedule 同 id 会重置周期计时，
        // 而这里会在每次保存配置、每次回到前台被调到。
        if (scheduler.getPendingJob(JOB_ID) != null) return
        val info = JobInfo.Builder(JOB_ID, ComponentName(context, WebDavSyncJobService::class.java))
            .setPeriodic(INTERVAL_MS, FLEX_MS)
            // 跨重启存活，需要 RECEIVE_BOOT_COMPLETED（清单里已有）；
            // 缺这条权限会抛 SecurityException，所以整体包一层。
            .setPersisted(true)
            // 断网时不跑：拉取本来就只能靠网络，让系统等有网再唤醒，
            // 比醒了发现没网再失败一次省电。
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .build()
        runCatching { scheduler.schedule(info) }
            .onFailure { Log.w(TAG, "WebDAV 周期作业排不上", it) }
    }

    fun isScheduled(context: Context): Boolean =
        context.getSystemService(JobScheduler::class.java)?.getPendingJob(JOB_ID) != null

    fun cancel(context: Context) {
        context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
    }
}
