package com.example.data.webdav.document

import com.example.data.codec.CalendarDto
import com.example.data.codec.CategoryRuleDto
import com.example.data.codec.DecodeResult
import com.example.data.codec.JsonScheduleCodec
import com.example.data.codec.ScheduleMoshi
import com.example.data.codec.TaskRuleDto
import com.example.data.codec.TaskTypeDto
import java.security.MessageDigest

/** 远端 / 本地文件不是一份可读的文档。**遇到它绝不能拿本机内容去覆盖远端。** */
class WebDavInvalidDocumentException(message: String) : Exception(message)

/**
 * WebDAV 文档的规范化、指纹与编解码。
 *
 * ## 规范化不是「顺手格式化」
 *
 * 所有进入合并的文档先过 [retainValid] / [WebDavDocs.normalize]：
 * - 丢弃无 id 的待办、无名课程、无 id 的考试 —— 它们没有合并身份，
 *   留着只会在下一轮被当成新记录再插一遍；
 * - 时间统一成 +08:00 的 ISO 字符串；空列表/空对象归一；
 * - 同一 id 出现两次时按「较晚者胜」只留一条（外部工具可能拼接过文件）。
 *
 * 这样「本地导出的文档」和「远端读回的文档」在同一份数据上是**逐字段相等**的，
 * 合并判定与内容指纹才不会因为写法差异（null vs ""、+08:00 vs Z）而误报为改动。
 */
object WebDavDocs {

    const val FORMAT = "miulist-webdav"
    const val SCHEMA_VERSION = 1

    /** 文档是否实际上没有任何内容（新配置 / 远端空文件）。 */
    fun isEmpty(doc: WebDavDocumentDto?): Boolean {
        if (doc == null) return true
        val n = normalize(doc)
        val d = n.data
        val c = n.config
        return d?.courses.orEmpty().isEmpty() &&
            d?.todos.orEmpty().isEmpty() &&
            d?.exams.orEmpty().isEmpty() &&
            n.sync?.deletedTodos.orEmpty().isEmpty() &&
            c?.taskTypes.orEmpty().isEmpty() &&
            c?.categoryRules.orEmpty().isEmpty() &&
            c?.taskRules.orEmpty().isEmpty() &&
            (c?.calendar == null)
    }

    fun isCalendarEmpty(c: CalendarDto?): Boolean {
        if (c == null) return true
        return c.termConfigs.orEmpty().isEmpty() &&
            c.tweaks.orEmpty().isEmpty() &&
            c.periods.orEmpty().isEmpty() &&
            c.classTerms.orEmpty().isEmpty() &&
            c.examTerms.orEmpty().isEmpty() &&
            c.noClassRanges.orEmpty().isEmpty() &&
            c.makeupDays.orEmpty().isEmpty()
    }

    /**
     * 规范化。缺失/空列表统一成空列表（或 null 表示没有），非法条目丢弃。
     *
     * 规范化后的结果对同一份内容应当是**确定**的（同样输入必得同样输出），
     * 它是合并、比较与指纹的共同基础。
     */
    fun normalize(raw: WebDavDocumentDto): WebDavDocumentDto {
        val config = normalizeConfig(raw.config)

        val rawTodos = normalizeTodos(raw.data?.todos)
        val rawDeleted = normalizeDeleted(raw.sync?.deletedTodos)

        // 同一 id 既有待办又有墓碑（外部工具手改 / 拼接）：按时间决出唯一胜者，
        // 与合并规则同一套 —— 较晚者胜，平手保留待办。
        val liveById = rawTodos.associateBy { it.id!! }
        val deadById = rawDeleted.associateBy { it.id!! }

        val todos = rawTodos.filter { t ->
            val dead = deadById[t.id]
            dead == null || eventTime(t.updatedAt) >= eventTime(dead.deletedAt)
        }
        val deleted = rawDeleted.filter { d ->
            val live = liveById[d.id]
            live == null || eventTime(live.updatedAt) < eventTime(d.deletedAt)
        }

        val data = WebDavDataDto(
            courses = normalizeCourses(raw.data?.courses),
            todos = todos,
            exams = normalizeExams(raw.data?.exams),
        )
        return WebDavDocumentDto(
            format = raw.format ?: FORMAT,
            schemaVersion = raw.schemaVersion ?: SCHEMA_VERSION,
            savedAt = WebDavTime.normalize(raw.savedAt),
            device = raw.device.orEmpty(),
            appVersion = raw.appVersion.orEmpty(),
            config = config,
            data = data,
            sync = WebDavSyncDto(deletedTodos = deleted),
        )
    }

    /**
     * 原文里是否存在 [normalize] 会丢掉某一侧的**待办/墓碑冲突**：
     * - 同一 id 既有活待办又有更晚的墓碑（被删待办的旧副本还在 `data.todos` 里）；
     * - 或墓碑时间早于/等于活待办（过期墓碑还在 `sync.deletedTodos` 里）；
     * - 以及重复条目、缺标题待办、零值墓碑等会被规范化清掉的脏数据。
     *
     * 为什么单独要这个判断：`decode` 返回的是规范化之后的文档，所以这种原文
     * 与合并结果「内容相同」，`contentHash` 比不出来，提交时不会触发 PUT。
     * 但云端文件本身仍把一条已删除的待办摆在 `data.todos` 里 —— 只读 `data`
     * 的协同软件会把它当成活待办；「本机与云端内容相同」也不再成立。
     * 因此提交时一旦发现原文有这类冲突，哪怕指纹相同也要把规范化结果写回云端。
     *
     * 只看 id 集合是否被规范化改变（纯时间写法 / 字段顺序 / 未知字段这类
     * 不改语义的差异不算），免得把别的工具的正常写法反复覆盖掉。
     */
    fun hasResolvableConflict(raw: WebDavDocumentDto): Boolean {
        fun ids(list: Iterable<String?>): List<String> =
            list.mapNotNull { it?.trim()?.takeIf { s -> s.isNotEmpty() } }.sorted()

        val rawTodoIds = ids(raw.data?.todos.orEmpty().map { it.id })
        val rawDeadIds = ids(raw.sync?.deletedTodos.orEmpty().map { it.id })
        val canonical = normalize(raw)
        val canonTodoIds = ids(canonical.data?.todos.orEmpty().map { it.id })
        val canonDeadIds = ids(canonical.sync?.deletedTodos.orEmpty().map { it.id })
        return rawTodoIds != canonTodoIds || rawDeadIds != canonDeadIds
    }

    // ------------------------------------------------------------------ 配置

    private fun normalizeConfig(c: WebDavConfigDto?): WebDavConfigDto = WebDavConfigDto(
        calendar = normalizeCalendar(c?.calendar),
        categoryRules = dedupeBy(c?.categoryRules.orEmpty(), { it.category?.trim() }) { row, key ->
            row.copy(category = key)
        },
        taskTypes = dedupeBy(c?.taskTypes.orEmpty(), { it.id?.trim() }) { row, key ->
            row.copy(id = key)
        },
        taskRules = dedupeBy(
            c?.taskRules.orEmpty(),
            { row -> ruleKey(row) }
        ) { row, key ->
            val (ck, tt) = key.split("|", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            row.copy(courseKey = ck, taskType = tt)
        },
    )

    private fun ruleKey(row: TaskRuleDto): String? {
        val ck = row.courseKey?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val tt = row.taskType?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return "$ck|$tt"
    }

    private fun normalizeCalendar(c: CalendarDto?): CalendarDto? {
        if (c == null) return null
        val n = CalendarDto(
            lastUpdated = c.lastUpdated,
            termConfigs = c.termConfigs.orEmpty(),
            classTerms = c.classTerms.orEmpty(),
            examTerms = c.examTerms.orEmpty(),
            tweaks = c.tweaks.orEmpty(),
            periods = c.periods.orEmpty(),
            noClassRanges = c.noClassRanges?.takeIf { it.isNotEmpty() },
            makeupDays = c.makeupDays?.takeIf { it.isNotEmpty() },
        )
        return if (isCalendarEmpty(n)) null else n
    }

    private fun <T> dedupeBy(
        rows: List<T>,
        keyOf: (T) -> String?,
        rebuild: (T, String) -> T,
    ): List<T> {
        val out = LinkedHashMap<String, T>()
        for (row in rows) {
            val k = keyOf(row)?.takeIf { it.isNotEmpty() } ?: continue
            if (k !in out) out[k] = rebuild(row, k)
        }
        return out.values.toList()
    }

    // ------------------------------------------------------------------ 课程

    private fun normalizeCourses(rows: List<WebDavCourseDto>?): List<WebDavCourseDto> {
        val out = LinkedHashMap<String, WebDavCourseDto>()
        for (row in rows.orEmpty()) {
            val id = row.id?.trim().orEmpty()
            val name = row.name?.trim().orEmpty()
            if (id.isEmpty() || name.isEmpty()) continue
            if (id in out) continue
            val slots = row.slots.orEmpty().mapNotNull { s ->
                val wd = s.weekday ?: return@mapNotNull null
                val sp = s.startPeriod ?: return@mapNotNull null
                val ep = s.endPeriod ?: return@mapNotNull null
                if (wd !in 1..7 || sp < 1 || ep < 1) return@mapNotNull null
                val weeks = s.weeks.orEmpty().filter { it > 0 }.distinct().sorted()
                WebDavSlotDto(
                    weekday = wd,
                    startPeriod = sp,
                    endPeriod = maxOf(sp, ep),
                    classroom = s.classroom.orEmpty(),
                    weeks = weeks,
                )
            }.sortedWith(compareBy({ it.weekday }, { it.startPeriod }, { it.endPeriod }, { it.classroom }))
                .distinct()
            out[id] = row.copy(
                id = id,
                name = name,
                code = row.code.orEmpty(),
                teacher = row.teacher.orEmpty(),
                category = row.category.orEmpty(),
                classroom = row.classroom.orEmpty(),
                color = row.color.orEmpty(),
                note = row.note.orEmpty(),
                automation = row.automation?.let { a ->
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
                slots = slots,
            )
        }
        return out.values.toList()
    }

    // ------------------------------------------------------------------ 待办

    private fun normalizeTodos(rows: List<WebDavTodoDto>?): List<WebDavTodoDto> {
        val out = LinkedHashMap<String, WebDavTodoDto>()
        for (row in rows.orEmpty()) {
            val id = row.id?.trim().orEmpty()
            val title = row.title?.trim().orEmpty()
            // 没 id 没有合并身份，没标题在 App 里也没法显示：都丢弃。
            if (id.isEmpty() || title.isEmpty()) continue
            val n = row.copy(
                id = id,
                title = title,
                notes = row.notes.orEmpty(),
                courseId = row.courseId?.trim()?.takeIf { it.isNotEmpty() },
                type = row.type.orEmpty(),
                dueAt = WebDavTime.normalize(row.dueAt),
                dueText = row.dueText.orEmpty(),
                startsAt = WebDavTime.normalize(row.startsAt),
                startText = row.startText.orEmpty(),
                done = row.done ?: false,
                completedAt = WebDavTime.normalize(row.completedAt),
                starred = row.starred ?: false,
                autoGenerated = row.autoGenerated ?: false,
                generatedFor = row.generatedFor?.trim()?.takeIf { it.isNotEmpty() },
                week = row.week ?: 0,
                weekday = row.weekday ?: 0,
                createdAt = WebDavTime.normalize(row.createdAt),
                updatedAt = WebDavTime.normalize(row.updatedAt),
            )
            val prev = out[id]
            if (prev == null || eventTime(prev.updatedAt) <= eventTime(n.updatedAt)) {
                out[id] = n
            }
        }
        return out.values.toList()
    }

    private fun normalizeDeleted(rows: List<WebDavDeletedTodoDto>?): List<WebDavDeletedTodoDto> {
        val out = LinkedHashMap<String, WebDavDeletedTodoDto>()
        for (row in rows.orEmpty()) {
            val id = row.id?.trim().orEmpty()
            if (id.isEmpty()) continue
            val at = WebDavTime.normalize(row.deletedAt) ?: continue
            // 墓碑时间必须为正：0 / 1970 年之前的值不是一次真实删除（多半是外部工具
            // 写坏的字段），若当成墓碑会让后续合并把零值当成"比谁都新/旧"误判。
            if (WebDavDocs.eventTime(at) <= 0L) continue
            val n = row.copy(id = id, deletedAt = at, title = row.title.orEmpty())
            val prev = out[id]
            if (prev == null || eventTime(prev.deletedAt) <= eventTime(n.deletedAt)) {
                out[id] = if (n.title.orEmpty().isBlank() && prev != null) n.copy(title = prev.title) else n
            }
        }
        return out.values.toList()
    }

    // ------------------------------------------------------------------ 考试

    private fun normalizeExams(rows: List<WebDavExamDto>?): List<WebDavExamDto> {
        val out = LinkedHashMap<String, WebDavExamDto>()
        for (row in rows.orEmpty()) {
            val id = row.id?.trim().orEmpty()
            if (id.isEmpty()) continue
            if (id in out) continue
            out[id] = row.copy(
                id = id,
                courseCode = row.courseCode.orEmpty(),
                courseName = row.courseName.orEmpty(),
                kind = row.kind.orEmpty(),
                startsAt = WebDavTime.normalize(row.startsAt),
                endsAt = WebDavTime.normalize(row.endsAt),
                startMinute = row.startMinute ?: 0,
                endMinute = row.endMinute ?: 0,
                dateText = row.dateText.orEmpty(),
                classroom = row.classroom.orEmpty(),
                seat = row.seat.orEmpty(),
                credit = row.credit ?: 0.0,
                term = row.term.orEmpty(),
                updatedAt = WebDavTime.normalize(row.updatedAt),
            )
        }
        return out.values.toList()
    }

    // ------------------------------------------------------------------ 指纹

    /** 事件时间（待办编辑 / 考试更新 / 墓碑删除）。缺失按 0。 */
    fun eventTime(iso: String?): Long = WebDavTime.parse(iso) ?: 0L

    /**
     * 内容指纹：**忽略 `savedAt` / `device` / `appVersion` 与列表顺序**，
     * 只对规范化后的业务内容算 SHA-256。
     *
     * 为什么必须忽略：每写一次 `savedAt` 都会变，拿整份 JSON 的哈希当
     * 「内容变没变」的判据，等于每次都认为变了 —— 自动保存会陷入「写一次 →
     * 自己触发一次 → 再写一次」的回声循环。排序同理：不同设备合并出来的顺序
     * 可能不同，但内容一样，不该触发上传。
     */
    fun contentHash(doc: WebDavDocumentDto): String {
        val canonical = canonicalize(doc)
        val json = ScheduleMoshi.instance.adapter(WebDavDocumentDto::class.java).toJson(canonical)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(json.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun sameContent(a: WebDavDocumentDto, b: WebDavDocumentDto): Boolean =
        contentHash(a) == contentHash(b)

    private fun canonicalize(doc: WebDavDocumentDto): WebDavDocumentDto {
        val n = normalize(doc)
        return WebDavDocumentDto(
            format = FORMAT,
            schemaVersion = SCHEMA_VERSION,
            savedAt = null,
            device = null,
            appVersion = null,
            config = n.config?.let { c ->
                c.copy(
                    categoryRules = c.categoryRules?.sortedBy { it.category.orEmpty() },
                    taskTypes = c.taskTypes?.sortedBy { it.id.orEmpty() },
                    taskRules = c.taskRules?.sortedBy { "${it.courseKey.orEmpty()}|${it.taskType.orEmpty()}" },
                )
            },
            data = n.data?.let { d ->
                d.copy(
                    courses = d.courses?.sortedBy { it.id.orEmpty() },
                    todos = d.todos?.sortedBy { it.id.orEmpty() },
                    exams = d.exams?.sortedBy { it.id.orEmpty() },
                )
            },
            sync = n.sync?.let { s ->
                s.copy(deletedTodos = s.deletedTodos?.sortedBy { it.id.orEmpty() })
            },
        )
    }
}

/**
 * 文档的读写。
 *
 * 读：先按新格式解；不是新格式就按**旧版 v4 快照**（含网页端导出的带外壳快照）
 * 解，再映射成新文档 —— 上一版 WebDAV 已经写上去的文件必须还能合并，
 * 否则升级后第一次同步会把云端那份当成读不懂而报错。
 */
class WebDavDocumentCodec {

    private val adapter = ScheduleMoshi.instance.adapter(WebDavDocumentDto::class.java)
    private val prettyAdapter = adapter.indent("  ")

    /** 人类可读的缩进 JSON，写入本地副本与云端。 */
    fun encode(doc: WebDavDocumentDto): String = prettyAdapter.toJson(WebDavDocs.normalize(doc))

    fun decode(text: String): WebDavDocumentDto {
        if (text.isBlank()) throw WebDavInvalidDocumentException("文件内容为空")
        val parsed = try {
            adapter.fromJson(text)
        } catch (e: Exception) {
            throw WebDavInvalidDocumentException("文件不是有效的 JSON：${e.message ?: e.javaClass.simpleName}")
        }
        if (parsed != null && parsed.format == WebDavDocs.FORMAT) {
            val version = parsed.schemaVersion ?: WebDavDocs.SCHEMA_VERSION
            if (version > WebDavDocs.SCHEMA_VERSION) {
                throw WebDavInvalidDocumentException("文件版本 v$version 高于本应用支持的 v${WebDavDocs.SCHEMA_VERSION}")
            }
            return WebDavDocs.normalize(parsed)
        }
        return decodeLegacy(text)
    }

    /**
     * 旧格式（v4 整机快照）。血缘最老的文件从没带过 `format` 字段，
     * 所以只要不是新格式就都往这条路送 —— 真读不了时 [JsonScheduleCodec] 会给原因。
     */
    /**
     * 原文里是否存在 [WebDavDocs.hasResolvableConflict] 所说的待办/墓碑冲突。
     *
     * 只解析新格式；旧版 v4 快照或读不懂的内容返回 false（读不懂的由 [decode] 抛错，
     * 绝不覆盖）。`adapter.fromJson` 是宽松的未知字段策略，外部工具多写的字段不影响判断。
     */
    fun hasResolvableConflict(text: String): Boolean {
        val parsed = try {
            adapter.fromJson(text)
        } catch (e: Exception) {
            return false
        }
        if (parsed == null || parsed.format != WebDavDocs.FORMAT) return false
        return WebDavDocs.hasResolvableConflict(parsed)
    }

    private fun decodeLegacy(text: String): WebDavDocumentDto {
        return when (val decoded = JsonScheduleCodec().decode(text)) {
            is DecodeResult.Failure -> throw WebDavInvalidDocumentException(decoded.message)
            is DecodeResult.Success -> {
                val bundle = decoded.bundle
                val savedAt = WebDavTime.parse(bundle.provenance.generatedAt) ?: 0L
                WebDavDocs.normalize(
                    WebDavDocumentMapper.fromBundle(
                        bundle = bundle,
                        savedAt = savedAt,
                        device = "",
                        appVersion = "",
                    )
                )
            }
        }
    }
}
