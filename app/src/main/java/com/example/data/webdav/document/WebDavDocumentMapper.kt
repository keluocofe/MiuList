package com.example.data.webdav.document

import com.example.data.codec.AutomationDto
import com.example.data.codec.CourseDto
import com.example.data.codec.ExamDto
import com.example.data.codec.JsonScheduleCodec
import com.example.data.codec.ProvenanceDto
import com.example.data.codec.ScheduleBundle
import com.example.data.codec.ScheduleDocumentDto
import com.example.data.codec.ScheduleMoshi
import com.example.data.codec.SlotDto
import com.example.data.codec.TaskDto
import com.example.data.codec.TermRefDto
import com.example.data.codec.TimetableBlockDto
import com.example.data.codec.toDto
import com.example.data.local.TaskEntity
import com.example.data.model.CategoryRule
import com.example.data.model.CourseKeys
import com.example.data.model.TaskStar
import com.example.data.timetable.WeekSet

/**
 * 数据库导出的 [ScheduleBundle] ↔ WebDAV 文档 DTO。
 *
 * ## 两个方向各走一条路，但只维护一份映射
 *
 * - **出（Bundle → 文档）**：把库里的数据翻成对外可读的 `config` / `data` / `sync` 三块。
 * - **回（文档 → v4 快照 JSON）**：**不自己写落库代码**，而是把文档拼回一份
 *   schemaVersion=4 的 [ScheduleDocumentDto]，交给已有的 `ScheduleImportService`
 *   （SNAPSHOT 策略）去校验与落库 —— 「哪条待办更晚」「怎么挂回课程」这些判定
 *   只有那一份实现，这里再写一份迟早会跟它不一样。
 */
object WebDavDocumentMapper {

    // ------------------------------------------------------------------ Bundle → 文档

    fun fromBundle(
        bundle: ScheduleBundle,
        savedAt: Long,
        device: String,
        appVersion: String,
    ): WebDavDocumentDto {
        val courses = bundle.timetable?.courses.orEmpty().mapNotNull { c ->
            val name = c.name?.trim().orEmpty()
            if (name.isEmpty()) return@mapNotNull null
            val key = c.key?.takeIf { it.isNotBlank() }
                ?: CourseKeys.compute(c.code.orEmpty(), name, c.teacher.orEmpty())
            WebDavCourseDto(
                id = key,
                name = name,
                code = c.code.orEmpty(),
                teacher = c.teacher.orEmpty(),
                category = c.category.orEmpty(),
                classroom = c.classroom.orEmpty(),
                color = c.colorHex.orEmpty(),
                note = c.note.orEmpty(),
                automation = c.automation?.let { a ->
                    WebDavAutomationDto(
                        preStudy = a.preStudy,
                        postHomework = a.postHomework,
                        labReport = a.labReport,
                        review = a.review,
                        defaultPostDueDays = a.defaultPostDueDays,
                        preStudyMinutes = a.preStudyMinutes,
                        postHomeworkMinutes = a.postHomeworkMinutes,
                        labReportMinutes = a.labReportMinutes,
                    )
                },
                slots = c.slots.mapNotNull { s ->
                    val wd = s.dayOfWeek ?: return@mapNotNull null
                    val sp = s.startPeriod ?: return@mapNotNull null
                    val ep = s.endPeriod ?: return@mapNotNull null
                    if (wd !in 1..7 || sp < 1 || ep < 1) return@mapNotNull null
                    WebDavSlotDto(
                        weekday = wd,
                        startPeriod = sp,
                        endPeriod = maxOf(sp, ep),
                        classroom = s.classroom.orEmpty(),
                        weeks = weeksOf(s.weeks),
                    )
                }.sortedWith(
                    compareBy<WebDavSlotDto>(
                        { it.weekday ?: 0 },
                        { it.startPeriod ?: 0 },
                        { it.endPeriod ?: 0 },
                        { it.classroom.orEmpty() },
                    )
                ).distinct(),
            )
        }

        val todos = mutableListOf<WebDavTodoDto>()
        val deleted = mutableListOf<WebDavDeletedTodoDto>()
        for (t in bundle.tasks) {
            val uid = t.syncUid?.takeIf { it.isNotBlank() } ?: continue
            val tombstoneAt = t.deletedAt ?: 0L
            if (tombstoneAt > 0L) {
                deleted += WebDavDeletedTodoDto(
                    id = uid,
                    deletedAt = WebDavTime.toIso(tombstoneAt),
                    title = t.title.orEmpty(),
                )
                continue
            }
            todos += WebDavTodoDto(
                id = uid,
                title = t.title.orEmpty(),
                notes = t.description.orEmpty(),
                courseId = t.courseKey?.takeIf { it.isNotBlank() },
                type = t.taskType.orEmpty(),
                dueAt = WebDavTime.toIso(t.dueDateTimestamp?.takeIf { it != TaskEntity.NO_DUE_TIMESTAMP && it > 0L }),
                dueText = t.dueDateString.orEmpty(),
                startsAt = WebDavTime.toIso(t.startTimeTimestamp?.takeIf { it > 0L }),
                startText = t.startTimeString.orEmpty(),
                done = t.isCompleted ?: false,
                completedAt = WebDavTime.toIso(t.completedAt?.takeIf { it > 0L }),
                starred = TaskStar.isMarked(t.priority.orEmpty()),
                autoGenerated = t.isAutoGenerated ?: false,
                generatedFor = t.generatedDate?.takeIf { it.isNotBlank() },
                week = t.week ?: 0,
                weekday = t.dayOfWeek ?: 0,
                createdAt = WebDavTime.toIso(t.createdAt?.takeIf { it > 0L }),
                updatedAt = WebDavTime.toIso(t.updatedAt?.takeIf { it > 0L }),
            )
        }

        val exams = bundle.exams.map { e ->
            WebDavExamDto(
                id = e.naturalKey,
                courseCode = e.courseCode.orEmpty(),
                courseName = e.courseName.orEmpty(),
                kind = e.kind.orEmpty(),
                startsAt = WebDavTime.toIso(e.startAt?.takeIf { it > 0L }),
                endsAt = WebDavTime.toIso(e.endAt?.takeIf { it > 0L }),
                startMinute = e.startMinute ?: 0,
                endMinute = e.endMinute ?: 0,
                dateText = e.dateLabel.orEmpty(),
                classroom = e.classroom.orEmpty(),
                seat = e.seat.orEmpty(),
                credit = e.credit ?: 0.0,
                term = e.termLabel.orEmpty(),
                updatedAt = WebDavTime.toIso(e.updatedAt?.takeIf { it > 0L }),
            )
        }

        val config = WebDavConfigDto(
            calendar = bundle.calendar?.toDto(),
            categoryRules = bundle.categoryRules.map { it.toCategoryRuleDto() },
            taskTypes = bundle.taskTypes.map { it.toDto() },
            taskRules = bundle.taskRules.map { it.toDto() },
        )

        return WebDavDocs.normalize(
            WebDavDocumentDto(
                format = WebDavDocs.FORMAT,
                schemaVersion = WebDavDocs.SCHEMA_VERSION,
                savedAt = WebDavTime.toIso(savedAt),
                device = device,
                appVersion = appVersion,
                config = config,
                data = WebDavDataDto(courses = courses, todos = todos, exams = exams),
                sync = WebDavSyncDto(deletedTodos = deleted),
            )
        )
    }

    /** `SlotBundle.weeks` 可能是整数数组、紧凑字符串或 null（= 每周）。统一成升序整数列表。 */
    private fun weeksOf(raw: Any?): List<Int> {
        if (raw == null) return WeekSet.all(WeekSet.FALLBACK_TOTAL_WEEKS).sorted()
        if (raw is Collection<*>) {
            val nums = raw.mapNotNull { (it as? Number)?.toInt() ?: it?.toString()?.trim()?.toIntOrNull() }
            return nums.filter { it > 0 }.distinct().sorted()
        }
        return WeekSet.parse(raw, WeekSet.FALLBACK_TOTAL_WEEKS).weeks.sorted()
    }

    private fun CategoryRule.toCategoryRuleDto() = com.example.data.codec.CategoryRuleDto(
        category = category,
        preStudy = autoPreStudy,
        postHomework = autoPostHomework,
        labReport = autoLabReport,
        defaultPostDays = defaultPostDays,
        defaultMinutes = defaultMinutes,
        preDueBeforeMinutes = preDueBeforeMinutes,
    )

    // ------------------------------------------------------------------ 文档 → v4 快照 JSON

    /**
     * 把 WebDAV 文档拼成一份标准的 v4 快照 JSON。
     *
     * 拼好之后直接交给 `ScheduleImportService.preview/commit(SNAPSHOT)`：
     * 校验、待办 LWW + 墓碑、课程按自然键合并、规则/类型/考试落库全部复用既有管线。
     *
     * 文档里的 `config.calendar` 原样放回 `calendar` 块，`data` 三块翻回 v4 的
     * `timetable` / `tasks` / `exams`，`sync.deletedTodos` 变成 `deletedAt > 0` 的
     * 墓碑记录 —— 和本地导出时写进文件里的形状一致。
     */
    fun toScheduleDocumentJson(doc: WebDavDocumentDto): String {
        val n = WebDavDocs.normalize(doc)
        val cfg = n.config
        val data = n.data

        val courses = data?.courses.orEmpty().map { c ->
            CourseDto(
                key = c.id,
                name = c.name,
                code = c.code,
                teacher = c.teacher,
                category = c.category,
                classroom = c.classroom,
                colorHex = c.color,
                note = c.note,
                automation = c.automation?.let { a ->
                    AutomationDto(
                        preStudy = a.preStudy,
                        postHomework = a.postHomework,
                        labReport = a.labReport,
                        review = a.review,
                        defaultPostDueDays = a.defaultPostDueDays,
                        preStudyMinutes = a.preStudyMinutes,
                        postHomeworkMinutes = a.postHomeworkMinutes,
                        labReportMinutes = a.labReportMinutes,
                    )
                },
                slots = c.slots.orEmpty().map { s ->
                    SlotDto(
                        dayOfWeek = s.weekday,
                        startPeriod = s.startPeriod,
                        endPeriod = s.endPeriod,
                        classroom = s.classroom,
                        weeks = s.weeks,
                    )
                },
            )
        }

        val liveTasks = data?.todos.orEmpty().map { t ->
            TaskDto(
                syncUid = t.id,
                courseKey = t.courseId,
                title = t.title,
                description = t.notes,
                taskType = t.type,
                startTimeTimestamp = WebDavTime.parse(t.startsAt) ?: 0L,
                dueDateTimestamp = WebDavTime.parse(t.dueAt),
                startTimeString = t.startText,
                dueDateString = t.dueText,
                priority = TaskStar.encode(t.starred == true),
                isCompleted = t.done == true,
                completedAt = WebDavTime.parse(t.completedAt),
                isAutoGenerated = t.autoGenerated == true,
                generatedDate = t.generatedFor,
                week = t.week ?: 0,
                dayOfWeek = t.weekday ?: 0,
                createdAt = WebDavTime.parse(t.createdAt),
                updatedAt = WebDavTime.parse(t.updatedAt) ?: 0L,
            )
        }
        val tombstoneTasks = n.sync?.deletedTodos.orEmpty().mapNotNull { d ->
            val at = WebDavTime.parse(d.deletedAt) ?: return@mapNotNull null
            if (at <= 0L) return@mapNotNull null
            TaskDto(
                syncUid = d.id,
                title = d.title,
                updatedAt = at,
                deletedAt = at,
            )
        }

        val exams = data?.exams.orEmpty().map { e ->
            ExamDto(
                xkkh = e.id,
                courseCode = e.courseCode,
                courseName = e.courseName,
                kind = e.kind,
                startAt = WebDavTime.parse(e.startsAt) ?: 0L,
                endAt = WebDavTime.parse(e.endsAt) ?: 0L,
                startMinute = e.startMinute ?: 0,
                endMinute = e.endMinute ?: 0,
                dateLabel = e.dateText,
                classroom = e.classroom,
                seat = e.seat,
                credit = e.credit,
                termLabel = e.term,
                updatedAt = WebDavTime.parse(e.updatedAt) ?: 0L,
            )
        }

        val calendar = cfg?.calendar
        val v4 = ScheduleDocumentDto(
            schemaVersion = JsonScheduleCodec.SCHEMA_VERSION,
            provenance = ProvenanceDto(source = "webdav", generator = "MiuList", generatedAt = n.savedAt),
            calendar = calendar,
            timetable = TimetableBlockDto(
                // 与导出同一口径：termRef 指向第一期（秋冬 / 春夏前半）。
                // 校验器要求多期学期时必须能给课表落到其中一期。
                termRef = calendar?.termConfigs?.firstOrNull()?.let { TermRefDto(it.year, it.term) },
                courses = courses,
            ),
            categoryRules = cfg?.categoryRules,
            tasks = liveTasks + tombstoneTasks,
            taskTypes = cfg?.taskTypes,
            taskRules = cfg?.taskRules,
            exams = exams,
            weekPlan = null,
        )
        return ScheduleMoshi.instance.adapter(ScheduleDocumentDto::class.java).toJson(v4)
    }
}
