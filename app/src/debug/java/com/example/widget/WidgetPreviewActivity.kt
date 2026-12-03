package com.example.widget

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RemoteViews
import android.widget.TextView

/**
 * 仅 debug 构建存在：用 Provider 真正的 buildViews 造出 RemoteViews，
 * 本地 apply 后并排展示，方便在没有桌面小组件入口的模拟器上核对最终样式。
 *
 * 支持 intent extra "atMinute" 指定一个时刻（自 00:00 起的分钟），
 * 用来验证课程进行中高亮 / 上过置灰随时间的自动刷新效果。
 */
class WidgetPreviewActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val atMinute = intent.getIntExtra("atMinute", -1)
        val label = if (atMinute >= 0) {
            "%02d:%02d".format(atMinute / 60, atMinute % 60)
        } else {
            "真实当前时间"
        }

        val snapshot = snapshotAt(atMinute)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#EDEFE8"))
            setPadding(24, 20, 24, 20)
        }

        root.addView(TextView(this).apply {
            text = "课表 / 待办小组件样式预览 · 模拟时刻 $label"
            setTextColor(Color.parseColor("#374151"))
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 16)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        row.addView(
            card("课表小组件 · 2×3", render(ScheduleWidgetProvider(), snapshot, 440, 620)),
            LinearLayout.LayoutParams(470, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                setMargins(0, 0, 16, 0)
            }
        )
        row.addView(
            card("待办小组件 · 2×2 可拉伸", render(TodoWidgetProvider(), snapshot, 440, 300)),
            LinearLayout.LayoutParams(470, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        root.addView(row)
        setContentView(root)
    }

    /** 造一份固定课程的快照，按 [atMinute] 决定每节课的状态。 */
    private fun snapshotAt(atMinute: Int): WidgetSnapshot {
        data class Course(val name: String, val start: Int, val end: Int, val room: String)
        val courses = listOf(
            Course("设计中的设计", 8 * 60 + 30, 10 * 60, "南实验楼D311"),
            Course("大学英语", 10 * 60 + 30, 12 * 60, "D-608"),
            Course("毛泽东思想及概念课", 14 * 60, 15 * 60 + 30, "9-001汇报厅"),
            Course("程序设计基础", 16 * 60, 17 * 60 + 30, "东1-203")
        )
        val now = if (atMinute >= 0) atMinute else {
            val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Shanghai"))
            cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
        }
        val lines = courses.map { c ->
            val state = when {
                c.end <= now -> CourseTimeState.DONE
                c.start <= now && now < c.end -> CourseTimeState.ACTIVE
                else -> CourseTimeState.UPCOMING
            }
            WidgetCourseLine(c.name, "${hm(c.start)}-${hm(c.end)}", c.room, state)
        }
        return WidgetSnapshot(
            dateLabel = "7/24",
            weekdayLabel = "周一",
            courseCountLabel = "${lines.size}节课",
            todoCount = 7,
            nextBoundaryMinute = null,
            courses = lines,
            todos = listOf(
                WidgetTodoLine(1L, "晚上去户外跑步", "今天 20:00", starred = false, alarm = true, tone = 0),
                WidgetTodoLine(2L, "记得快速退货", "今天 22:00", starred = true, alarm = false, tone = 1),
                WidgetTodoLine(3L, "健身私教课", "明天 09:00", starred = false, alarm = true, tone = 2),
                WidgetTodoLine(4L, "下午4点半在407会议室头脑风暴", "", starred = false, alarm = false, tone = 3)
            )
        )
    }

    private fun hm(minute: Int) = "${minute / 60}:${"%02d".format(minute % 60)}"

    private fun card(label: String, content: View): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(this@WidgetPreviewActivity).apply {
            text = label
            setTextColor(Color.parseColor("#374151"))
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 8)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        addView(content)
    }

    /**
     * 反射调 Provider 的 `buildViews` 并就地 apply。
     *
     * 列表那部分是集合控件，数据由 RemoteViewsService 提供；`apply()` 在 **Activity**
     * 上下文里会真的去绑本应用的服务（同进程不受 `exported=false` 限制），
     * 所以预览页能看到真实的行，而不是一张空卡片。
     * widgetId 传一个固定的假值即可 —— 预览页不读真实数据。
     */
    private fun render(provider: Any, snapshot: WidgetSnapshot, width: Int, height: Int): View {
        val method = provider.javaClass.getDeclaredMethod(
            "buildViews",
            Context::class.java,
            WidgetSnapshot::class.java,
            Int::class.javaPrimitiveType
        ).apply { isAccessible = true }
        val views = method.invoke(provider, this, snapshot, PREVIEW_WIDGET_ID) as RemoteViews

        val frame = FrameLayout(this)
        val inflated = views.apply(this, frame)
        frame.addView(inflated, FrameLayout.LayoutParams(width, height))
        return frame
    }

    companion object {
        /** 假的小组件 id：预览页不读真实数据，只要不是 INVALID_APPWIDGET_ID 即可。 */
        private const val PREVIEW_WIDGET_ID = 9001
    }
}
