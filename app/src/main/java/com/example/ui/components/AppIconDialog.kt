package com.example.ui.components

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.AppIconStyle
import com.example.AppIconSwitcher
import com.example.ui.theme.LimeGreenTileFaint
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TextTertiary

/**
 * 「应用图标」弹层：两套图标点一下即换。
 *
 * 切换走 [AppIconSwitcher]，本质是启用一个 activity-alias、禁用另一个。
 * 不做「保存 / 取消」两步式：图标切换是系统级动作、没有可回滚的事务，
 * 点中即生效，弹层留着只为让人看见选中态、以及能立刻改回去。
 *
 * 两个实现上必须踩对的位置：
 * 1. **调用点必须在页面内容之后声明**：GlassOverlayHost 是同窗口 overlay，
 *    先声明的兄弟节点画在下层。放前面的话弹层会被压在设置页底下，
 *    表现为「弹窗半透明、点哪儿都穿透」。
 * 2. **卡片用 Material 的 `Card(onClick)`** 而不是 `Modifier.clickable`：
 *    实测在 GlassOverlayHost 里 Modifier.clickable 的自定义卡片收不到触摸
 *    （同弹层的 TextButton 正常），Card(onClick) 才稳定触发。
 */
@Composable
fun AppIconDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var selected by remember { mutableStateOf(AppIconSwitcher.current(context)) }

    GlassOverlayHost(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "应用图标",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("app_icon_dialog_content"),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "选一个桌面图标，点一下就换。",
                    fontSize = 12.sp,
                    color = TextSecondary
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    AppIconStyle.entries.forEach { style ->
                        IconChoiceCard(
                            style = style,
                            selected = style == selected,
                            onClick = {
                                if (style == selected) return@IconChoiceCard
                                val failure = AppIconSwitcher.apply(context, style)
                                // 选中态以系统实际生效的组件为准：部分失败（新图标已启用、
                                // 旧图标没隐藏掉）时也能如实反映，不会显示成「完全没切」。
                                selected = AppIconSwitcher.current(context)
                                if (failure == null) {
                                    Toast.makeText(
                                        context,
                                        "已切换到「${style.label}」",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                } else {
                                    Toast.makeText(context, failure, Toast.LENGTH_LONG).show()
                                }
                            }
                        )
                    }
                }

                Text(
                    text = "桌面图标由系统刷新，可能要等几秒；没变化就重进一次桌面。" +
                        "旧的桌面快捷方式失效时，从应用列表重新拖一个出来即可。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = TextTertiary
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("完成") }
        }
    )
}

@Composable
private fun RowScope.IconChoiceCard(
    style: AppIconStyle,
    selected: Boolean,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(16.dp)
    val outline = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        TextTertiary.copy(alpha = 0.45f)
    }
    Card(
        onClick = onClick,
        shape = shape,
        colors = CardDefaults.cardColors(
            containerColor = if (selected) LimeGreenTileFaint else Color.Transparent
        ),
        border = BorderStroke(if (selected) 2.dp else 1.dp, outline),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier
            .weight(1f)
            .testTag("app_icon_choice_${style.alias}")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Image(
                painter = painterResource(style.preview),
                contentDescription = style.label,
                modifier = Modifier
                    .size(76.dp)
                    .clip(RoundedCornerShape(16.dp))
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = style.label,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(4.dp))
            if (selected) {
                Icon(
                    imageVector = Icons.Outlined.CheckCircle,
                    contentDescription = "当前使用",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
            } else {
                Text(
                    text = "点击使用",
                    fontSize = 11.sp,
                    color = TextTertiary
                )
            }
        }
    }
}
