package com.example.widget

import com.example.data.calendar.AppZone
import com.example.data.calendar.ScheduleResolver
import com.example.data.di.AppContainer
import com.example.data.local.CourseSlotEntity
import com.example.data.local.TaskEntity
import com.example.data.model.TaskStar
import com.example.data.timetable.formatMinute
import com.example.notification.ReminderSnapshotLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate

/** 一节课在时间轴上的状态，决定小组件里圆点与文字的呈现。 */
enum class CourseTimeState { DONE, ACTIVE, UPCOMING }

/**
 * 课程表小组件里的一行。
 *
 * - [label]：课程名（渲染时套中文引号，贴近 MIUI 课表卡样式）。
 * - [timeRange]：「8:30-10:00」这样的钟点区间。
 * - [location]：教室。
 * - [state]：进行中 / 已上过 / 未开始。
 */
data class WidgetCourseLine(
    val label: String,
    val timeRange: String,
    val location: String,
    val state: CourseTimeState
)

/**
 * 待办小组件里的一行。
 *
 * [id] 是数据库主键：列表项点击要靠它把用户带到具体那一条，
 * 而不是笼统打开清单页。[tone] 是 Material You 柔和色块的序号（0..3 循环）。
 */
data class WidgetTodoLine(
    val id: Long,
    val title: String,
    val due: String,
    val starred: Boolean,
    val alarm: Boolean,
    val tone: Int
)

/** 两个小组件共用的一份只读快照。Provider 在后台线程读完后一次渲染。 */
data class WidgetSnapshot(
    /** 大号日期，短格式「7/24」。 */
    val dateLabel: String,
    /** 星期短格式「周一」。 */
    val weekdayLabel: String,
    /** 右上角的课程数，如「3节课」。 */
    val courseCountLabel: String,
    /** 未完成待办总数，展示在待办组件右侧的大数字。 */
    val todoCount: Int,
    /** 下一个课程状态切换时刻（自 00:00 起的分钟），用于闹钟精确刷新；没有则为 null。 */
    val nextBoundaryMinute: Int?,
    val courses: List<WidgetCourseLine>,
    val todos: List<WidgetTodoLine>
)

/**
 * 把库里某一天的课与未完成待办读成小组件快照。
 *
 * 读法与提醒快照同口径（[ReminderSnapshotLoader]）：开课周次 / 停课 / 补课都交给
 * [ScheduleResolver] 判定，不在 Provider 里再抄一遍排课规则。
 *
 * [nowMillis] 显式传入是为了能在调试页里渲染「某个时刻」的组件样式，验证
 * 进行中高亮 / 上过置灰随时间变化；正常运行用当前系统时间。
 *
 * 只读**今天**。卡片上没有翻到别的日期的入口了（见 [ScheduleWidgetProvider]），
 * 所以这里不需要 dayOffset：渲染那一刻是哪天，卡片就画哪天的课。
 */
class WidgetSnapshotLoader(private val container: AppContainer) {

    private val reminderLoader = ReminderSnapshotLoader(container)

    suspend fun load(nowMillis: Long = System.currentTimeMillis()): WidgetSnapshot =
        withContext(Dispatchers.IO) {
            val snapshot = reminderLoader.load()
            val today = AppZone.epochDayOf(nowMillis)
            val resolver = ScheduleResolver(snapshot.calendar)
            val cal = AppZone.calendar(nowMillis)
            val nowMinute = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)

            val todaySlots = resolver.slotsOn(today, snapshot.slots, snapshot.weeksBySlotId)

            val courses = todaySlots.mapNotNull { slot ->
                val course = snapshot.coursesById[slot.courseId] ?: return@mapNotNull null
                val startMinute = snapshot.periodTable.startMinuteOf(slot.startPeriod)
                val endMinute = snapshot.periodTable.endMinuteOf(slot.endPeriod)
                val room = slot.classroom.ifBlank { course.classroom }.trim()
                val state = when {
                    endMinute != null && endMinute <= nowMinute -> CourseTimeState.DONE
                    startMinute != null && startMinute <= nowMinute &&
                        (endMinute == null || nowMinute < endMinute) -> CourseTimeState.ACTIVE
                    else -> CourseTimeState.UPCOMING
                }
                WidgetCourseLine(
                    label = course.name,
                    timeRange = timeLabel(startMinute, endMinute),
                    location = room,
                    state = state
                )
            }

            val allPending = snapshot.tasks
                .filter { !it.isCompleted }
                .sortedBy { it.dueDateTimestamp }
            // 列表可滚动后不再只取前几条，但仍留上限：几百条待办全塞进
            // RemoteViews 没有意义（没人会在桌面滑到第 200 条），反而拖慢绑定。
            val todos = allPending.take(MAX_TODO_LINES).mapIndexed { index, task ->
                WidgetTodoLine(
                    id = task.id,
                    title = task.title,
                    due = task.dueDateString,
                    starred = TaskStar.isMarked(task.priority),
                    alarm = TaskEntity.hasDue(task),
                    tone = index % TONE_COUNT
                )
            }

            val date = LocalDate.ofEpochDay(today)
            val weekday = WEEKDAYS[date.dayOfWeek.value - 1]
            WidgetSnapshot(
                dateLabel = "${date.monthValue}/${date.dayOfMonth}",
                weekdayLabel = weekday,
                courseCountLabel = "${courses.size}节课",
                todoCount = allPending.size,
                nextBoundaryMinute = nextBoundary(nowMinute, snapshot, todaySlots),
                courses = courses,
                todos = todos
            )
        }

    /**
     * 找出下一次课程状态变化的钟点：
     * 正在上的课 → 它的结束时间；下一节未开始的课 → 它的开始时间。
     * 这是闹钟该醒来的时刻，到点重绘一次，「进行中」高亮就能准时从前一节课挪到后一节。
     */
    private fun nextBoundary(
        nowMinute: Int,
        snap: com.example.notification.ReminderSnapshot,
        slots: List<CourseSlotEntity>
    ): Int? {
        val ordered = slots.mapNotNull { slot ->
            val s = snap.periodTable.startMinuteOf(slot.startPeriod)
            val e = snap.periodTable.endMinuteOf(slot.endPeriod)
            if (s == null || e == null) null else s to e
        }.sortedBy { it.first }
        // 正在上的课：结束时刻就是下一次切换。
        ordered.firstOrNull { nowMinute >= it.first && nowMinute < it.second }
            ?.let { return it.second }
        // 否则下一次切换是接下来最近一节课的开始。
        return ordered.firstOrNull { it.first > nowMinute }?.first
    }

    /** 去掉前导零的钟点：「08:30」→「8:30」。 */
    private fun timeLabel(start: Int?, end: Int?): String {
        if (start == null) return ""
        val s = formatMinute(start).removeLeadingZero()
        return if (end == null) s else "$s-${formatMinute(end).removeLeadingZero()}"
    }

    private fun String.removeLeadingZero(): String =
        if (length >= 5 && startsWith('0')) drop(1) else this

    companion object {
        /**
         * 列表最多渲染多少条。
         *
         * 以前这里是 4，因为静态布局塞不下更多；改成可滚动的 ListView 后限制的
         * 理由变了 —— 不再是「放不下」，而是避免几百条待办都走一遍 RemoteViews
         * 绑定。40 条已经远超桌面上会翻到的量。
         */
        private const val MAX_TODO_LINES = 40
        private const val TONE_COUNT = 4
        private val WEEKDAYS = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
    }
}
