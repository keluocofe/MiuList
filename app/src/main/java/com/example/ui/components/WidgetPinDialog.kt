package com.example.ui.components

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.theme.LimeGreenTileFaint
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TextTertiary
import com.example.widget.WidgetKind
import com.example.widget.WidgetPin
import kotlinx.coroutines.delay

/**
 * 「添加到桌面」弹层：应用内直接把小组件钉到桌面。
 *
 * 正常入口是桌面自己的小组件面板，但 HyperOS / MIUI 的面板会筛掉第三方应用
 * （实测这台机器上 MiuList 的搜索结果是「暂未找到相关内容」），所以这里备了第二条路：
 * 走 `requestPinAppWidget`，由桌面直接弹确认框。
 *
 * ## 小米 / 红米上还差一道开关
 *
 * 真机实测：桌面收到请求后跑了一遍
 * `Utilities.hasAddShortcutPermission()` → `noteOpNoThrow(MIUIOP(10017))`，
 * 只要这个 op 不是「允许」就**直接 return**，界面上什么都不会发生。
 * 它对应的是 MIUI 权限页里的「其他权限 → 桌面快捷方式」，
 * 而侧载安装的应用默认是**拒绝**。
 *
 * 所以这里不能只发一个请求就完事 —— 发完 2.5 秒回头看桌面到底绑上没有
 * （[WidgetPin.boundCount]），没绑上就把上面那条路径直接写出来，
 * 再给一个能跳到应用信息页的按钮。用户第一次用大概都会撞上这一步，
 * 「点了没反应」是最难自查的失败方式。
 *
 * 两块给的都是**真实的预览图**（和桌面面板里那张同一份资源），
 * 用户按之前就能看出加进去是什么样，而不是靠名字猜。
 */
@Composable
fun WidgetPinDialog(
    supported: Boolean,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current

    // 发出去之后要等一会儿才知道成没成：桌面是另一个进程，绑定时是异步的。
    var pending by remember { mutableStateOf<WidgetKind?>(null) }
    var baseline by remember { mutableStateOf(0) }
    var blocked by remember { mutableStateOf(false) }

    LaunchedEffect(pending) {
        val kind = pending ?: return@LaunchedEffect
        delay(PIN_VERIFY_DELAY_MS)
        if (WidgetPin.boundCount(context, kind) <= baseline) blocked = true
        pending = null
    }

    val addWidget: (WidgetKind) -> Unit = { kind ->
        blocked = false
        baseline = WidgetPin.boundCount(context, kind)
        if (WidgetPin.request(context, kind)) pending = kind else blocked = true
    }

    GlassOverlayHost(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(LimeGreenTileFaint),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Outlined.Widgets,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(19.dp)
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "添加到桌面",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .testTag("widget_pin_content"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "选一块直接钉到桌面，不用去桌面长按找面板。",
                    fontSize = 12.sp,
                    color = TextSecondary
                )

                WidgetPinCard(
                    previewRes = R.drawable.widget_preview_schedule,
                    title = "课程表",
                    detail = "今天的课与节次 · 2×3",
                    enabled = supported,
                    testTag = "widget_pin_schedule",
                    onAdd = { addWidget(WidgetKind.SCHEDULE) }
                )

                WidgetPinCard(
                    previewRes = R.drawable.widget_preview_todo,
                    title = "待办清单",
                    detail = "本周待办 · 2×2，可拉伸",
                    enabled = supported,
                    testTag = "widget_pin_todo",
                    onAdd = { addWidget(WidgetKind.TODO) }
                )

                if (!supported) {
                    Text(
                        text = "这台设备的桌面没有开放应用内添加。可以长按桌面空白处 →「添加小组件」，" +
                            "在里面找「MiuList 课程表」或「MiuList 待办清单」。",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                if (blocked) {
                    BlockedHint(
                        onOpenAppSettings = {
                            // 只跳到应用信息页：MIUI 的权限编辑页没有公开 action，
                            // 实测 `miui.intent.action.APP_PERM_EDITOR` 在这台机器上
                            // 直接被忽略（界面不动）。应用信息页是稳的那一层，
                            // 从这里往下点两步就到「其他权限」。
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.fromParts("package", context.packageName, null)
                                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}

/**
 * 「桌面没接受」的说明。只在真的失败之后出现 —— 没失败时把它摆在最上面，
 * 就是在教用户一件大概率用不到的事。
 *
 * 措辞按**这台设备上真实存在的那条路径**写：应用信息 → 权限管理 →
 * 其他权限 → 桌面快捷方式 → 始终允许。少写一层，用户就得多点进去试一遍。
 */
@Composable
private fun BlockedHint(onOpenAppSettings: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f))
            .padding(10.dp)
            .testTag("widget_pin_blocked")
    ) {
        Text(
            text = "桌面没有接受这次添加",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.error
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "小米 / 红米的桌面对「不是从应用商店装的应用」默认关掉「桌面快捷方式」权限，" +
                "要手动开一次：设置 → 应用信息 → MiuList → 权限管理 → 其他权限 → " +
                "桌面快捷方式 →「始终允许」。开完回来再点一次「添加」就好。",
            fontSize = 11.sp,
            color = TextSecondary
        )
        TextButton(
            onClick = onOpenAppSettings,
            contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp)
        ) {
            Text("打开应用信息", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

private const val PIN_VERIFY_DELAY_MS = 2500L

@Composable
private fun WidgetPinCard(
    previewRes: Int,
    title: String,
    detail: String,
    enabled: Boolean,
    testTag: String,
    onAdd: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 预览图按**原始比例**放：两张图一个是 2×3、一个是 2×2，
        // 统一裁成同尺寸会把「加进去多大一块」这件事说错。
        Image(
            painter = painterResource(previewRes),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .height(74.dp)
                .clip(RoundedCornerShape(8.dp))
        )
        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(text = detail, fontSize = 11.sp, color = TextTertiary)
        }

        Spacer(modifier = Modifier.width(8.dp))

        if (enabled) {
            Button(
                onClick = onAdd,
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(
                    horizontal = 12.dp,
                    vertical = 6.dp
                ),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary
                ),
                modifier = Modifier.testTag(testTag)
            ) {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(modifier = Modifier.width(3.dp))
                Text(
                    "添加",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimary
                )
            }
        } else {
            OutlinedButton(
                onClick = {},
                enabled = false,
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(
                    horizontal = 12.dp,
                    vertical = 6.dp
                ),
                border = BorderStroke(1.dp, TextTertiary.copy(alpha = 0.4f)),
                modifier = Modifier.testTag(testTag)
            ) {
                Text("添加", fontSize = 12.sp)
            }
        }
    }
}
