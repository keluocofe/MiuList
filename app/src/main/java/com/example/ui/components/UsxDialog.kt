package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.outlined.School
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.calendar.EpochDays
import com.example.data.source.usx.UsxCalendar
import com.example.data.source.usx.UsxTerm
import com.example.ui.theme.LimeGreenTileFaint
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TextTertiary

/**
 * 「学在绍大」弹层：填学校校历网页链接 → 读取 → 选一个学期导入。
 *
 * 与「学在浙大」并列的校内数据源入口，但**不需要登录**：学校把校历以公开静态表格
 * 挂在官网上，这一层直接读网页、解析学期起止与作息，用户选一期导入即可。
 * 读到的两个学期摆成卡片，每期各自导入 —— 和新学期一开始就能切过去。
 */
@Composable
fun UsxDialog(
    url: String,
    isLoading: Boolean,
    error: String?,
    calendar: UsxCalendar?,
    onUrlChange: (String) -> Unit,
    onFetch: () -> Unit,
    onImport: (UsxTerm) -> Unit,
    onDismiss: () -> Unit
) {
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
                        Icons.Outlined.School,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(19.dp)
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "学在绍大",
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
                    .testTag("usx_dialog_content")
            ) {
                Text(
                    text = "填写学校校历网页链接，读取后可选一个学期导入。默认已填好绍兴大学 2026 校历。",
                    fontSize = 12.sp,
                    color = TextSecondary
                )
                Spacer(modifier = Modifier.height(10.dp))

                OutlinedTextField(
                    value = url,
                    onValueChange = onUrlChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("usx_url_field"),
                    label = { Text("校历链接") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )
                Spacer(modifier = Modifier.height(10.dp))

                Button(
                    onClick = onFetch,
                    enabled = !isLoading && url.isNotBlank(),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("usx_fetch_button")
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text(if (isLoading) "正在读取…" else "读取校历", fontWeight = FontWeight.Bold)
                }

                if (error != null) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "读取失败：$error",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("usx_error")
                    )
                }

                if (calendar != null) {
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        // 弹层高度有限，读到两期时下面那张卡一定被折在视口外。
                        // 直接把「可以滑」写在标题行里，用户才不会以为只读到一期。
                        text = "读到了 ${calendar.terms.size} 个学期 · 作息 ${calendar.periods.size} 节" +
                            if (calendar.terms.size > 1) " · 上下滑动看全部" else "",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = TextSecondary
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    calendar.terms.forEach { term ->
                        TermCard(term = term, onImport = { onImport(term) })
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                    Text(
                        text = "导入会替换当前学期与作息表；已有的停课 / 补课日会保留。",
                        fontSize = 11.sp,
                        color = TextTertiary
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                modifier = Modifier.testTag("usx_done_button")
            ) {
                Text("完成", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimary)
            }
        }
    )
}

@Composable
private fun TermCard(term: UsxTerm, onImport: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .testTag("usx_term_${term.name}")
    ) {
        Text(
            text = term.name,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "开学 ${EpochDays.formatCn(term.startEpochDay)}  ·  结束 ${EpochDays.formatCn(term.endEpochDay)}",
            fontSize = 12.sp,
            color = TextSecondary
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = "共 ${term.totalWeeks} 周  ·  第 1 周周一 ${EpochDays.formatCn(term.firstMondayEpochDay)}",
            fontSize = 12.sp,
            color = TextSecondary
        )
        Spacer(modifier = Modifier.height(10.dp))
        // 「导入这个学期」是这张卡唯一的动作。默认的 OutlinedButton 用主题绿写字，
        // 落在浅灰卡片上几乎读不出来（实测截图里几乎看不见字）。这里把文字换成
        // 深墨色、边框留成一圈淡绿：可点与否靠边框认，字必须先是能读的。
        OutlinedButton(
            onClick = onImport,
            shape = RoundedCornerShape(9.dp),
            enabled = term.hasAnyDate,
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
            ),
            border = BorderStroke(
                width = 1.dp,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
            ),
            modifier = Modifier.testTag("usx_import_${term.name}")
        ) {
            Text("导入这个学期", fontWeight = FontWeight.Bold)
        }
    }
}
