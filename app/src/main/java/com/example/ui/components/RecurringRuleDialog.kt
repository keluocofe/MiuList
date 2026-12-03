package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.data.calendar.AppZone
import com.example.data.local.RecurringRuleEntity
import com.example.data.model.STAR_UNMARKED
import com.example.data.recurring.RecurringTaskPlanner
import com.example.ui.theme.glassSurface
import java.time.LocalDate

/**
 * 循环任务的设置面板。
 *
 * 四件事，都是「这条待办多久重复一次、每次什么时候交」：
 * 生效的**教学周范围**、**单双周**、**星期几（可多选）**、**每次的截止时刻（当天/次日 + 钟点）**。
 *
 * ## 为什么默认选中「今天这个星期几」
 *
 * 用户点开循环，最常见的意图是「像这条一样，每周这个日子再来一次」。默认把今天
 * 勾上，多数情况下不用动就能保存；想每天就再勾几天。反过来默认全不选、要用户
 * 自己从零挑，等于每一步都要多点两下。
 *
 * ## 未配置校历时为什么要明说
 *
 * 「第几周到第几周」依赖教学周。没有学期设置时这两个数字不参与判断（见
 * [RecurringTaskPlanner.occursOn]），面板上仍显示着「第 1 - 16 周」会让人以为
 * 它生效了。所以这里直接把话说清楚，而不是把两个控件藏掉 —— 藏掉之后用户
 * 配好校历再回来，会以为自己之前设的周范围丢了。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RecurringRuleDialog(
    initial: RecurringRuleEntity?,
    totalWeeks: Int,
    hasSemester: Boolean,
    onDismiss: () -> Unit,
    onClear: (() -> Unit)? = null,
    onConfirm: (RecurringRuleEntity) -> Unit
) {
    val maxWeek = totalWeeks.coerceAtLeast(1)
    val todayDow = remember {
        LocalDate.now(AppZone.TIME_ZONE.toZoneId()).dayOfWeek.value
    }
    var draft by remember {
        mutableStateOf(
            initial ?: RecurringRuleEntity(
                title = "",
                startWeek = 1,
                endWeek = maxWeek,
                weekParity = RecurringTaskPlanner.PARITY_ALL,
                weekdays = todayDow.toString(),
                dueDayMode = RecurringTaskPlanner.DUE_SAME_DAY,
                dueHour = RecurringTaskPlanner.DEFAULT_DUE_HOUR,
                dueMinute = RecurringTaskPlanner.DEFAULT_DUE_MINUTE
            )
        )
    }
    val selectedDays = remember(draft.weekdays) { RecurringTaskPlanner.parseWeekdays(draft.weekdays) }
    var showTimePicker by remember { mutableStateOf(false) }

    GlassOverlayHost(
        onDismissRequest = onDismiss,
        panelModifier = Modifier.testTag("recurring_rule_dialog"),
        title = {
            Text(
                text = "循环任务",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface
            )
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (!hasSemester) {
                    Text(
                        // 不藏着控件，只把「现在不生效」说清楚，见文件头注释。
                        text = "还没有配置校历，「第几周到第几周」暂时不生效，只按星期几重复。",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                }

                SectionLabel("生效周次")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    WeekStepper(
                        value = draft.startWeek.coerceIn(1, maxWeek),
                        max = maxWeek,
                        enabled = hasSemester,
                        tag = "recurring_start_week",
                        onChange = { draft = draft.copy(startWeek = it) }
                    )
                    Text("到", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    WeekStepper(
                        value = draft.endWeek.coerceIn(1, maxWeek),
                        max = maxWeek,
                        enabled = hasSemester,
                        tag = "recurring_end_week",
                        onChange = { draft = draft.copy(endWeek = it) }
                    )
                }
                if (draft.endWeek < draft.startWeek) {
                    Text(
                        text = "结束周早于开始周，这样一条都不会生成",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                Spacer(Modifier.height(12.dp))
                SectionLabel("重复")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        RecurringTaskPlanner.PARITY_ALL to "每周",
                        RecurringTaskPlanner.PARITY_ODD to "单周",
                        RecurringTaskPlanner.PARITY_EVEN to "双周"
                    ).forEach { (value, label) ->
                        FilterChip(
                            selected = draft.weekParity == value,
                            onClick = { draft = draft.copy(weekParity = value) },
                            label = { Text(label, fontSize = 11.sp) },
                            shape = RoundedCornerShape(10.dp),
                            colors = micaChipColors(),
                            border = micaChipBorder(draft.weekParity == value),
                            enabled = hasSemester
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                SectionLabel("星期（可多选）")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    (1..7).forEach { day ->
                        val selected = day in selectedDays
                        FilterChip(
                            selected = selected,
                            onClick = {
                                val next = if (selected) selectedDays - day else selectedDays + day
                                draft = draft.copy(
                                    weekdays = RecurringTaskPlanner.formatWeekdays(next)
                                )
                            },
                            label = { Text("周${"一二三四五六日"[day - 1]}", fontSize = 11.sp) },
                            shape = RoundedCornerShape(10.dp),
                            colors = micaChipColors(),
                            border = micaChipBorder(selected),
                            modifier = Modifier.testTag("recurring_day_$day")
                        )
                    }
                }
                if (selectedDays.isEmpty()) {
                    Text(
                        text = "至少选一个星期几",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                Spacer(Modifier.height(12.dp))
                SectionLabel("每次的截止时间")
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        RecurringTaskPlanner.DUE_SAME_DAY to "当天",
                        RecurringTaskPlanner.DUE_NEXT_DAY to "次日"
                    ).forEach { (value, label) ->
                        FilterChip(
                            selected = draft.dueDayMode == value,
                            onClick = { draft = draft.copy(dueDayMode = value) },
                            label = { Text(label, fontSize = 11.sp) },
                            shape = RoundedCornerShape(10.dp),
                            colors = micaChipColors(),
                            border = micaChipBorder(draft.dueDayMode == value)
                        )
                    }
                    TextButton(
                        onClick = { showTimePicker = true },
                        modifier = Modifier.testTag("recurring_due_time")
                    ) {
                        Text(
                            text = "%02d:%02d".format(draft.dueHour, draft.dueMinute),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(draft) },
                enabled = selectedDays.isNotEmpty(),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                modifier = Modifier.testTag("recurring_rule_confirm")
            ) {
                Text("确定", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimary)
            }
        },
        dismissButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onClear != null) {
                    TextButton(onClick = onClear, modifier = Modifier.testTag("recurring_rule_clear")) {
                        Text("取消循环", color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                    }
                }
                Spacer(Modifier.width(4.dp))
                TextButton(onClick = onDismiss, shape = RoundedCornerShape(10.dp)) {
                    Text("关闭", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    )

    if (showTimePicker) {
        val state = rememberTimePickerState(
            initialHour = draft.dueHour,
            initialMinute = draft.dueMinute,
            is24Hour = true
        )
        Dialog(onDismissRequest = { showTimePicker = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .glassSurface()
                    .padding(20.dp)
            ) {
                Text(
                    text = "截止时刻",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(12.dp))
                TimePicker(state = state)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = { showTimePicker = false }) { Text("取消") }
                    Spacer(Modifier.width(4.dp))
                    TextButton(onClick = {
                        draft = draft.copy(dueHour = state.hour, dueMinute = state.minute)
                        showTimePicker = false
                    }) {
                        Text("确定", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 6.dp)
    )
}

/**
 * 「第 N 周」的加减器。
 *
 * 不用输入框：周的取值范围很窄（1..20 上下），键盘输入一个越界值还得再拦，
 * 而加减按钮连点几下就到了，且天然不会越界。
 */
@Composable
private fun WeekStepper(
    value: Int,
    max: Int,
    enabled: Boolean,
    tag: String,
    onChange: (Int) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.testTag(tag)
    ) {
        Text("第", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        IconButton(
            onClick = { onChange((value - 1).coerceAtLeast(1)) },
            enabled = enabled && value > 1,
            modifier = Modifier.size(28.dp)
        ) {
            Icon(Icons.Outlined.Remove, contentDescription = "减一周", modifier = Modifier.size(15.dp))
        }
        Text(
            text = value.toString(),
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        IconButton(
            onClick = { onChange((value + 1).coerceAtMost(max)) },
            enabled = enabled && value < max,
            modifier = Modifier.size(28.dp)
        ) {
            Icon(Icons.Outlined.Add, contentDescription = "加一周", modifier = Modifier.size(15.dp))
        }
        Text("周", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(6.dp))
    }
}
