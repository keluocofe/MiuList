package com.example

import android.app.Application
import android.content.Intent
import android.content.IntentFilter
import com.example.data.di.AppContainer
import com.example.data.webdav.WebDavSyncJobScheduler
import com.example.widget.WidgetJobScheduler
import com.example.widget.WidgetRefreshScheduler
import com.example.widget.WidgetWakeReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 持有全应用唯一的 [AppContainer]。
 *
 * 改造前依赖在 `MainActivity` 的 `by viewModels {}` 里现场拼装，
 * 换界面/写测试都要把同一段装配代码抄一遍。放进 Application 后，
 * 生命周期跟着进程走，测试也能从 `InstrumentationRegistry` 或
 * `ApplicationProvider` 拿到同一份配置。
 */
class MiuListApplication : Application() {

    lateinit var container: AppContainer
        private set

    /**
     * 亮屏 / 解锁的监听器。
     *
     * `ACTION_SCREEN_ON` 只能动态注册（清单里声明收不到），所以它挂在 Application 上，
     * 有效期跟着进程。理由与取舍见 [WidgetWakeReceiver] 的注释。
     */
    private val wakeReceiver = WidgetWakeReceiver()

    /**
     * 进程级作用域。自动保存的那条观察链挂在它上面 —— **必须活得比界面久**：
     * 用户在设置页改完待办、退出 App，改动仍然要落进文件。
     */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // 渠道要在第一条通知之前建好。放在 Application 而不是 Receiver 里兜底：
        // 用户可能在设置里先关掉某一类，渠道不存在时系统设置里连开关都看不到。
        container.reminderNotifier.ensureChannels()

        // 亮屏/解锁 → 立刻刷新小组件。注册放在这里而不是界面里：用户可能一整周
        // 都没打开过 App，但小组件每天都要在桌面上是新的。
        runCatching {
            registerReceiver(
                wakeReceiver,
                IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_USER_PRESENT)
                }
            )
        }.onFailure { android.util.Log.w("MiuWidgetDbg", "注册亮屏刷新失败", it) }

        // WebDAV：本机一改就自动上传（3 秒防抖），挂在进程级作用域上。
        container.webDavSync.bindToProcess(appScope)

        appScope.launch {
            // 图标切换可能被系统中途回滚，进程启动时按用户选择校正一次。
            AppIconSwitcher.reconcile(this@MiuListApplication)
            // 排一次「课程切换」闹钟：没有 App 界面时，小组件刷新全靠它准时触发。
            WidgetRefreshScheduler.rescheduleNext(this@MiuListApplication, this@MiuListApplication)
            // 再挂一条 15 分钟的周期作业：闹钟在深度睡眠里会被 ROM 清掉，
            // 作业不会 —— 错过的那次会在设备退出 Doze 后补跑。
            WidgetJobScheduler.ensure(this@MiuListApplication)
            // 通知闹钟的兜底排期。正常情况下 ViewModel 的数据流首次 emit 与
            // Activity 的 ON_RESUME 都会重排，但这两条都挂在界面生命周期上：
            // 装完应用没打开界面、或界面还没起来时进程被系统回收，闹钟就一次都没排过。
            // 这里补一次，让「提醒」不依赖用户有没有看见界面。
            container.notificationScheduler.reschedule()

            // WebDAV 的两件启动事务：
            // 1. 后台拉取作业 —— 只在这一项真的开着时才挂，否则等于每 15 分钟
            //    醒一次什么都不做，白白耗电。
            // 2. 进程起来立刻拉一次 —— 作业最多晚 15 分钟，而用户刚打开 App
            //    就想看到另一台设备上的改动。
            if (container.webDavPreferences.autoSync && container.webDavPreferences.isConfigured()) {
                WebDavSyncJobScheduler.ensure(this@MiuListApplication)
                runCatching { container.webDavSync.pullIfConfigured() }
            }
        }
    }
}