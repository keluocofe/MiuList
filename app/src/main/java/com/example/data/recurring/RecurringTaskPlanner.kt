package com.example.data.recurring

import com.example.data.calendar.AppZone
import com.example.data.local.RecurringRuleEntity
import com.example.data.local.TaskEntity
import java.time.LocalDate
import java.util.Calendar

/**
 * 循环规则的命中判定与截止时刻换算。
 *
 * 全是纯函数：只要喂「今天是第几周、周几」，就能算出该不该生成、截止落在哪一刻。
 * 循环任务最容易错的就是这几步（单双周反了、周范围差一周、次日截止算成当天），
 * 抽出来才能用单测把它们钉死，而不是靠"手动改系统日期看看"。
 */
object RecurringTaskPlanner {

    /** 每周都生成。 */
    const val PARITY_ALL = 0

    /** 只在单周（第 1、3、5… 教学周）生成。 */
    const val PARITY_ODD = 1

    /** 只在双周（第 2、4、6… 教学周）生成。 */
    const val PARITY_EVEN = 2

    /** 当天截止。 */
    const val DUE_SAME_DAY = 0

    /** 次日截止（"今晚的作业明天早上交"这类）。 */
    const val DUE_NEXT_DAY = 1

    const val DEFAULT_DUE_HOUR = 23
    const val DEFAULT_DUE_MINUTE = 59

    /** 周几的中文，索引 0 对应 ISO 的 1（周一）。 */
    private val WEEKDAY_NAMES = listOf("一", "二", "三", "四", "五", "六", "日")

    /** `"1,3,5"` → `[1, 3, 5]`。脏数据（空串、越界、非数字）一律丢掉，不抛异常。 */
    fun parseWeekdays(raw: String): List<Int> = raw.split(',')
        .mapNotNull { it.trim().toIntOrNull() }
        .filter { it in 1..7 }
        .distinct()
        .sorted()

    fun formatWeekdays(days: Collection<Int>): String =
        days.filter { it in 1..7 }.distinct().sorted().joinToString(",")

    /**
     * 今天该不该按这条规则生成。
     *
     * [teachingWeek] 为 null（没配校历）时**忽略周范围与单双周**，只看星期几 ——
     * 与 `ScheduleResolver.slotsOn` 对未配学期课的处理保持一致：不能因为用户还没填
     * 学期设置，就让循环任务一条都不生成。
     *
     * [dayOfWeek] 传的是**生效星期几**（补课日按被补的那天算），与课表同口径：
     * 周六补周一的课时，配「周一」的任务也应该在那天出现。
     */
    fun occursOn(
        rule: RecurringRuleEntity,
        teachingWeek: Int?,
        dayOfWeek: Int
    ): Boolean {
        if (dayOfWeek !in parseWeekdays(rule.weekdays)) return false
        if (teachingWeek == null) return true
        // 周范围是闭区间；anti-swap（起 > 止）时按无效处理，宁可不生成也不乱生成。
        if (teachingWeek < rule.startWeek || teachingWeek > rule.endWeek) return false
        return when (rule.weekParity) {
            PARITY_ODD -> teachingWeek % 2 == 1
            PARITY_EVEN -> teachingWeek % 2 == 0
            else -> true
        }
    }

    /**
     * [epochDay] 那一天生成的待办，截止落在哪个绝对时刻。
     *
     * [DUE_NEXT_DAY] 是「次日同一钟点」，不是「次日 23:59」—— 用户设的是 08:00，
     * 第二天就该 08:00 交，否则「次日」这个选项跟「当天」没区别。
     */
    fun dueMillis(rule: RecurringRuleEntity, epochDay: Long): Long {
        val dueDay = LocalDate.ofEpochDay(
            epochDay + if (rule.dueDayMode == DUE_NEXT_DAY) 1L else 0L
        )
        return AppZone.calendar().apply {
            set(
                dueDay.year,
                dueDay.monthValue - 1,
                dueDay.dayOfMonth,
                rule.dueHour.coerceIn(0, 23),
                rule.dueMinute.coerceIn(0, 59),
                0
            )
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    /**
     * 编辑弹层左下角那颗按钮上的摘要。
     *
     * 说清「哪些天 + 到什么时候」就够了：周范围在弹层里看，按钮上再堆一串
     * 「第3-16周」会把整行撑开，反而看不出重点。
     */
    fun summary(rule: RecurringRuleEntity): String {
        val days = parseWeekdays(rule.weekdays)
        val dayPart = if (days.isEmpty()) {
            "未选星期"
        } else {
            days.joinToString("、") { "周${WEEKDAY_NAMES[it - 1]}" }
        }
        val parityPart = when (rule.weekParity) {
            PARITY_ODD -> "单周 "
            PARITY_EVEN -> "双周 "
            else -> ""
        }
        val duePart = when (rule.dueDayMode) {
            DUE_NEXT_DAY -> "次日"
            else -> "当天"
        }
        return "$parityPart$dayPart · $duePart %02d:%02d".format(rule.dueHour, rule.dueMinute)
    }

    /**
     * 刚保存的那条待办，能不能顶替「今天的实例」。
     *
     * 只有在它**本身就到期于今天**时才算数。编辑弹层新建待办时的默认截止是几天后
     * （见 `defaultDueTimestamp`），把那条当成今天的实例会导致今天的循环实例被跳过 ——
     * 用户设了「每周日」却看不到今天的这一条。
     */
    fun countsAsTodaysInstance(dueMillis: Long, todayEpochDay: Long): Boolean =
        dueMillis != TaskEntity.NO_DUE_TIMESTAMP && AppZone.epochDayOf(dueMillis) == todayEpochDay

    /** 规则是否已经填得能用了：至少选了一个星期几。 */
    fun isUsable(rule: RecurringRuleEntity): Boolean = parseWeekdays(rule.weekdays).isNotEmpty()
}
