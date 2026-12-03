package com.example.ui.components

import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.ui.theme.TextSecondary
import com.example.widget.WidgetJobScheduler
import com.example.widget.WidgetRefresher
import kotlinx.coroutines.launch

/**
 * 「小组件刷新」——一张诊断 + 修复的小弹层。
 *
 * ## 为什么需要它
 *
 * 桌面小组件的内容靠两条通路自己更新（见 [com.example.widget.WidgetRefreshScheduler]
 * 与 [com.example.widget.WidgetJobScheduler]），但这两条都是**系统调度**：
 *
 * - 精确闹钟要用户去系统设置里授权，没授权时窗口能拖到 20 分钟以上；
 * - 周期作业会被「深度清理」「省电策略」清掉，清掉了应用内看不出来。
 *
 * 用户看到的却是同一个现象：**卡片没跟上**。以前他只能猜（重启手机、重加组件、
 * 等半天），现在这里能一眼看出是哪一条断了，并且当场重排 + 重绘一次。
 *
 * ## 为什么状态用「每次进页面重算」而不是订阅
 *
 * 权限只在系统设置里改，作业只在系统清理时消失 —— 两者都不会发广播给我们。
 * 所以在 ON_RESUME 时重算一遍就够了（用户去授权完返回、或从最近任务切回来）。
 * 订阅权限变化需要额外的 ContentObserver + JobScheduler 无对应回调，代价不成比例。
 */
@Composable
fun WidgetRefreshDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 每次进弹层都现算：权限与作业状态都可能在弹层之外被改变。
    var exactAllowed by remember { mutableStateOf(canScheduleExactAlarms(context)) }
    var jobScheduled by remember { mutableStateOf(WidgetJobScheduler.isScheduled(context)) }
    var refreshed by remember { mutableStateOf(false) }

    // 从系统「闹钟和提醒」设置页返回时，状态往往已经变了 —— 不重算就会显示成
    // 「未授权」，用户刚点完授权回来看到这个，会以为授权没生效。
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                exactAllowed = canScheduleExactAlarms(context)
                jobScheduled = WidgetJobScheduler.isScheduled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    GlassOverlayHost(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "小组件刷新",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface
            )
        },
        text = {
            // 整块文字压在一个浅底上，而不是直接铺在玻璃面上。
            //
            // 玻璃面板是半透明的（与「使用引导」「应用图标」那些短弹层同一个观感）：
            // 这层说明背后恰好是设置页那几行**粗体**标题，直接铺上去会读出
            // 「两层字叠在一起」。所以这一块单独压一层接近实色的浅底 ——
            // 透明度取 0.82 而不是更高：再高就会在玻璃面板里出现一块「白补丁」，
            // 和这个 App 的玻璃语言对不上；0.82 已经足够把背后的标题压成雾。
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.82f))
                    .padding(horizontal = 12.dp, vertical = 12.dp)
                    .testTag("widget_refresh_dialog_content"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "桌面卡片靠两条通路自己更新。断了一条，卡片就会停在旧内容上。",
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = TextSecondary
                )

                StatusLine(
                    label = "精确闹钟",
                    value = if (exactAllowed) "已授权 · 下课时准时切换" else "未授权 · 最多晚约 20 分钟",
                    ok = exactAllowed
                )
                StatusLine(
                    label = "周期作业",
                    value = if (jobScheduled) "已排上 · 每 15 分钟补一次" else "未排上 · 睡醒后可能停在旧内容",
                    ok = jobScheduled
                )

                Text(
                    text = if (refreshed) "已重新绘制，并把两条通路都重排了一次。" else
                        "「立即刷新」会马上重绘卡片，并重新排上闹钟与作业。",
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = if (refreshed) MaterialTheme.colorScheme.primary else TextSecondary
                )
            }
        },
        confirmButton = {
            TextButton(
                modifier = Modifier.testTag("widget_refresh_now_button"),
                onClick = {
                    // 广播本身很轻，但读库发生在 Receiver 的协程里，这里不阻塞 UI。
                    // 整个身体包 runCatching：发广播在个别 ROM / 测试环境里会抛
                    // （桌面被冻结、AppWidgetManager 不可用），而这是用户主动点的
                    // 「修一下」按钮 —— 它自己崩掉比没修好更糟。
                    scope.launch {
                        runCatching {
                            WidgetRefresher.refreshAll(context)
                            // Provider 收到 update 后会顺手重排闹钟，这里只补作业 ——
                            // 作业最容易被「深度清理」干掉，也最容易被用户忽略。
                            WidgetJobScheduler.ensure(context)
                        }.onFailure { error ->
                            android.util.Log.w("MiuWidgetDbg", "手动刷新小组件失败", error)
                        }
                        jobScheduled = WidgetJobScheduler.isScheduled(context)
                        refreshed = true
                    }
                    Toast.makeText(context, "已重排小组件刷新", Toast.LENGTH_SHORT).show()
                }
            ) {
                Text(if (refreshed) "再刷新一次" else "立即刷新")
            }
        },
        dismissButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!exactAllowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    TextButton(
                        modifier = Modifier.testTag("widget_refresh_grant_button"),
                        onClick = { openExactAlarmSettings(context) }
                    ) {
                        Text("去授权")
                    }
                }
                TextButton(modifier = Modifier.testTag("widget_refresh_close_button"), onClick = onDismiss) {
                    Text("关闭")
                }
            }
        }
    )
}

/**
 * 一行状态：左边是名目，右边是**结论**。
 *
 * 结论不是打勾/打叉的图标 —— 这张弹层要回答的是「现在到底行不行、差多少」，
 * 一句话比一个图标更能说清（「最多晚约 20 分钟」这种话，图标表达不了）。
 */
@Composable
private fun StatusLine(label: String, value: String, ok: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = value,
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            color = if (ok) TextSecondary else MaterialTheme.colorScheme.error,
            modifier = Modifier.weight(1f)
        )
    }
}
