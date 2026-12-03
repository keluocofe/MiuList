package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.example.data.model.STAR_UNMARKED

/**
 * 循环待办的规则。一条规则按「教学周范围 + 单双周 + 星期几」命中的每一天，
 * 生成一条真实待办（[TaskEntity]），截止时间由 [dueDayMode] / [dueHour] / [dueMinute] 决定。
 *
 * ## 为什么规则单独一张表，而不是在 tasks 里塞一段 JSON
 *
 * 规则要被反复扫描（每天打开 App 都要判断今天该不该生成），塞进 tasks 就得把所有
 * 待办捞出来解析一遍，还会和「待办」这个概念混在一起。单独成表之后扫描只读这张小表。
 *
 * ## 为什么记 [lastGeneratedEpochDay]
 *
 * 生成是**幂等**的：一天之内反复冷启动、切回前台都会触发，没有这个标记就会一天生成
 * 一堆重复待办。记「上次生成的日期」而不是去 tasks 里按标题查重 —— 用户随时能改标题，
 * 按内容查重迟早在改完标题的那一刻失效。
 *
 * 注意它同时承担了「用户手工删掉今天的实例后不再自动补一条」这个语义：删了就删了，
 * 明天照常生成。对每日任务来说，这是对的行为 —— 强行补回来等于跟用户对着干。
 *
 * ## 内容字段是快照而不是引用
 *
 * [title] / [description] / [taskType] / [priority] 是生成时的模板内容，直接抄一份。
 * 不引用原待办：原待办完成之后可能被清理，规则不该跟着消失。
 */
@Entity(tableName = "recurring_rules")
data class RecurringRuleEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    /** 生成出来的待办标题。 */
    val title: String,
    val description: String = "",
    /** 类型 key，语义同 [TaskEntity.taskType]。 */
    val taskType: String = "",
    /** 星标，语义同 [TaskEntity.priority]。 */
    val priority: String = STAR_UNMARKED,
    val courseId: Long = 0,
    val courseName: String = "",
    val courseCategory: String = "",
    val courseColorHex: String = "",
    /** 生效的教学周范围（1 起，闭区间）。校历未配置时这两个值不参与判断。 */
    val startWeek: Int = 1,
    val endWeek: Int = 16,
    /** 0 = 每周，1 = 仅单周，2 = 仅双周。 */
    val weekParity: Int = 0,
    /** 星期几，ISO 1..7 逗号分隔，如 `1,3,5`。周期里至少要有一个。 */
    val weekdays: String = "",
    /** 0 = 当天截止，1 = 次日截止。 */
    val dueDayMode: Int = 0,
    val dueHour: Int = 23,
    val dueMinute: Int = 59,
    val enabled: Boolean = true,
    /** 上次生成实例的纪元日；-1 = 从未生成。用于同日去重，见类注释。 */
    val lastGeneratedEpochDay: Long = -1,
    val createdAt: Long = 0L
)
