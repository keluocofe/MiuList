package com.example.ui.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.transfer.ImportPreview
import com.example.data.transfer.ImportReport
import com.example.data.transfer.ImportStrategy
import com.example.data.validate.ImportIssue
import com.example.ui.theme.LimeGreenTileFaint
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TextTertiary

/**
 * 「添加课程表」弹层：选一份课表 PDF / 截图 → 识别 → 预览 → 写入。
 *
 * ## 为什么从「数据导入 / 导出」里拆出来
 *
 * 原来这条链路是那个弹层里的第三个按钮。那个弹层的正经职责是**搬整机备份**
 * （课表 + 待办 + 分类 + 生成规则），审核一眼看过去全是「备份 / 恢复」的字眼，
 * 而一个刚装好 App 的学生要找的是「把我的课表弄进去」—— 这件事被迫藏在
 * 「导出 / 导入 / 整机同步」三个按钮中间，找不到是必然的。
 *
 * 拆出来之后两个入口各自说自己的话：
 * - 更多 → 添加课程表：只认课表，识别完直接给预览。
 * - 更多 → 设置 → 数据导入 / 导出：整机备份的搬运。
 *
 * ## 识别失败要把过程说清楚
 *
 * [recognitionNote] 是识别过程的摘要（几页 / 几段字 / 几门课），[errorMessage]
 * 是失败原因。两者一起出现时，用户能自己判断是「文件不对」还是「App 认不出」，
 * 而不是拿到一句「无法读取这份文件」就只能换个文件乱试。
 *
 * ## 文件选择器会把 PDF 藏在哪
 *
 * 这里按「PDF + 图片」两个 mime 过滤，系统只会把这两类列为可选。
 * 但 DocumentsUI 会**记住上次浏览的位置**：如果你上次在「图片」分类里挑过截图，
 * 下次打开还停在那儿，列表里自然看不到 PDF。实测小米 HyperOS 上
 * 点左上角的「显示根目录」回到分类页，再切到「文档」，PDF 就在里面。
 * 这条坑写进了 `docs/使用说明.md`，别误判成「过滤条件写窄了」而改回通配类型 ——
 * 通配类型会连音频、视频一起列出来，反而更容易选错。
 *
 * 类型校验在 [com.example.data.source.local.LocalDocumentImporter] 里另做一层：
 * provider 返回的 mime 偶尔为空，靠扩展名兜底；真选到别的文件时给一句明确的话。
 */
@Composable
fun AddTimetableDialog(
    strategy: ImportStrategy,
    preview: ImportPreview?,
    issues: List<ImportIssue>,
    recognitionNote: String?,
    errorMessage: String?,
    isBusy: Boolean,
    report: ImportReport?,
    onStrategyChange: (ImportStrategy) -> Unit,
    onPickDocument: (android.net.Uri) -> Unit,
    onCommit: () -> Unit,
    onDismissReport: () -> Unit,
    onDismiss: () -> Unit
) {
    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let(onPickDocument) }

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
                        Icons.Outlined.CalendarMonth,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(19.dp)
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "添加课程表",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        },
        text = {
            CompositionLocalProvider(LocalContentColor provides TextSecondary) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .testTag("add_timetable_content"),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "选教务系统导出的课表 PDF，或一张课表截图。识别后先给你看" +
                            "「新增几门、更新几门」，确认了才写入。",
                        fontSize = 12.sp,
                        color = TextSecondary
                    )

                    OutlinedButton(
                        onClick = { picker.launch(arrayOf("application/pdf", "image/*")) },
                        enabled = !isBusy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("add_timetable_pick"),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                        ),
                        border = BorderStroke(
                            width = 1.dp,
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                        )
                    ) {
                        Icon(
                            Icons.Outlined.Image,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("选择 PDF / 图片", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }

                    if (isBusy) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("正在识别…", fontSize = 12.sp)
                        }
                    }

                    // 识别摘要：成功时是「2 页 · 68 段文字 · 9 门课」，
                    // 失败时也留着 —— 它和下面的错误原因一起说明卡在哪一步。
                    recognitionNote?.let {
                        Text(
                            text = "识别到 $it",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("add_timetable_note")
                        )
                    }

                    errorMessage?.let {
                        Text(
                            text = it,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("add_timetable_error")
                        )
                    }

                    report?.let { RenderReport(it) }

                    if (report == null && preview != null) {
                        RenderPreview(
                            preview = preview,
                            issues = issues,
                            strategy = strategy,
                            enabled = !isBusy,
                            onStrategyChange = onStrategyChange
                        )
                    }

                    if (preview == null && report == null && !isBusy) {
                        Text(
                            text = "支持的课表：周一到周日为列、节次为行的表格（PDF 在「文档」分类里）。" +
                                "如果识别不出，可先用截图工具截成 PNG 再试 —— 扫描件往往比 PDF 更好认。",
                            fontSize = 11.sp,
                            color = TextTertiary
                        )
                    }
                }
            }
        },
        confirmButton = {
            when {
                report != null -> Button(
                    onClick = onDismissReport,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                ) { Text("完成", color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold) }

                preview != null -> Button(
                    onClick = onCommit,
                    enabled = !isBusy,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                    modifier = Modifier.testTag("add_timetable_commit")
                ) { Text("导入这些课", color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold) }

                else -> TextButton(onClick = onDismiss) { Text("关闭") }
            }
        },
        dismissButton = {
            if (preview != null && report == null) {
                TextButton(onClick = onDismissReport) { Text("取消") }
            }
        }
    )
}

@Composable
private fun RenderPreview(
    preview: ImportPreview,
    issues: List<ImportIssue>,
    strategy: ImportStrategy,
    enabled: Boolean,
    onStrategyChange: (ImportStrategy) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            // 上一行已经说了「识别到 … 门课」，这里不要再复述一遍「识别到」。
            text = "${preview.fileCourseCount} 门课：新增 ${preview.newCourses.size} · " +
                "更新 ${preview.updatedCourses.size} · 不变 ${preview.unchangedCount}",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // 只列前几门：这一栏的作用是「让你认出这是不是我的课表」，
        // 全列出来会把「导入方式」和确认按钮顶出视口。
        val names = (preview.newCourses.map { it.name } +
            preview.updatedCourses.map { it.first }).distinct()
        if (names.isNotEmpty()) {
            Text(
                text = names.take(6).joinToString("、") +
                    if (names.size > 6) " 等 ${names.size} 门" else "",
                fontSize = 11.sp,
                color = TextSecondary
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(ImportStrategy.MERGE, ImportStrategy.REPLACE).forEach { s ->
                FilterChip(
                    selected = strategy == s,
                    onClick = { onStrategyChange(s) },
                    enabled = enabled,
                    label = { Text(s.label, fontSize = 11.sp) },
                    shape = RoundedCornerShape(10.dp),
                    colors = micaChipColors(),
                    border = micaChipBorder(strategy == s)
                )
            }
        }

        Text(
            text = if (strategy == ImportStrategy.REPLACE) {
                "替换：先清空现有 ${preview.existingCourseCount} 门课，再导入识别到的课。" +
                    "待办不会删除，会挪到对应课程或「未关联课程」。"
            } else {
                "合并：认得出的课程更新，新课程加入；文件里没有的课程和全部待办保持不动。"
            },
            fontSize = 11.sp,
            color = if (strategy == ImportStrategy.REPLACE) {
                MaterialTheme.colorScheme.error
            } else {
                TextSecondary
            }
        )

        if (issues.isNotEmpty()) {
            Text(
                text = "有 ${issues.size} 处需要注意：" + issues.take(3).joinToString("；") {
                    "${it.scope}：${it.detail}"
                },
                fontSize = 11.sp,
                // 用次要墨色而不是 error 红：这些条目是校验器**已经处理过**的
                // （合并相连课时、跳过越界节次），不是导入失败。真正阻断的失败
                // 走 errorMessage，那条才是红的。
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun RenderReport(report: ImportReport) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            text = "已写入课表",
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = "新增 ${report.inserted} 门 · 更新 ${report.updated} 门" +
                if (report.removed > 0) " · 清空 ${report.removed}" else "",
            fontSize = 12.sp
        )
        if (report.timetableUpdated) Text("作息表已同步", fontSize = 12.sp)
        if (report.semesterUpdated) Text("学期校历已更新", fontSize = 12.sp)
        if (report.tasksRelinked > 0 || report.tasksUnlinked > 0) {
            Text(
                "待办：${report.tasksRelinked} 条仍在原课程下，${report.tasksUnlinked} 条移入「未关联课程」",
                fontSize = 12.sp
            )
        }
    }
}
