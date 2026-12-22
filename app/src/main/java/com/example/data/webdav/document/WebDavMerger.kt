package com.example.data.webdav.document

import com.example.data.codec.CalendarDto

/**
 * 两份 WebDAV 文档的合并规则。
 *
 * ## 为什么是「合并」而不是「谁覆盖谁」
 *
 * 每台设备都持有一份完整数据。如果最后一次写入直接覆盖云端文件，另一台设备
 * 之前新增的待办、改过的课程、别的工具写进去的内容就全没了。
 * 所以一次提交 = **把本机这一版与云端那一版按条合并，再把并集写回两边**。
 *
 * ## 三份输入，不是一个
 *
 * - [local]：本机此刻的状态（由数据库导出）；
 * - [remote]：云端此刻的文件；
 * - [base]：**上一次成功同步时云端的那一份**（本机缓存）。可以没有（首次 / 升级后）。
 *
 * `base` 只用于「**没有时间戳的记录**」（课程、配置块）的冲突判断：
 * 哪边相对 base 变了，就取哪边；两边都变了才由本机优先。没有它时只能二选一，
 * 分歧以本机为准。
 *
 * 待办 / 考试自带 `updatedAt`，墓碑自带 `deletedAt`，直接比时间（平手本机优先）。
 *
 * ## 各块的语义
 *
 * | 块 | 合并 | 删除 |
 * |---|---|---|
 * | 待办 | 按 id 取并集，`updatedAt` 大者胜 | 墓碑 `deletedAt` 大者胜。较晚的墓碑删掉较旧的待办；较晚的待办压过墓碑（删了又建/又改） |
 * | 课程 | 按 id 取并集 | **不传播删除**（课程以教务网为准；避免一台设备的清理清掉另一台的课） |
 * | 考试 | 按 id 取并集，`updatedAt` 大者胜 | 不传播删除（同课程的理由） |
 * | 配置（校历） | 整块三路合并，平手本机优先 | 空块不会覆盖非空块 |
 * | 分类 / 规则 | 按键取并集，冲突三路判断 | 两边都没有才丢；不传播删除 |
 */
object WebDavMerger {

    /** 墓碑保留 90 天：够覆盖「很久没开机的设备」，又不至于让文件无限变大。 */
    const val TOMBSTONE_TTL_MILLIS = 90L * 24 * 60 * 60 * 1000

    /**
     * 合并。返回的文档内容已规范化，`savedAt` / `device` 以 [local] 为准（写盘时再由调用方盖时间）。
     *
     * @param now 当前时刻，用于清理过期墓碑（测试可注入固定值）。
     */
    fun merge(
        base: WebDavDocumentDto?,
        local: WebDavDocumentDto,
        remote: WebDavDocumentDto,
        now: Long,
    ): WebDavDocumentDto {
        val b = base?.let { WebDavDocs.normalize(it) }
        val l = WebDavDocs.normalize(local)
        val r = WebDavDocs.normalize(remote)

        val (todos, tombstones) = mergeTodosAndTombstones(
            localTodos = l.data?.todos.orEmpty(),
            localDeleted = l.sync?.deletedTodos.orEmpty(),
            remoteTodos = r.data?.todos.orEmpty(),
            remoteDeleted = r.sync?.deletedTodos.orEmpty(),
        )
        val cutoff = now - TOMBSTONE_TTL_MILLIS
        val keptTombstones = tombstones.filter { WebDavDocs.eventTime(it.deletedAt) >= cutoff }

        val mergedConfig = WebDavConfigDto(
            calendar = mergeCalendar(b?.config?.calendar, l.config?.calendar, r.config?.calendar),
            categoryRules = mergeKeyed(
                base = b?.config?.categoryRules,
                local = l.config?.categoryRules.orEmpty(),
                remote = r.config?.categoryRules.orEmpty(),
                key = { it.category },
            ),
            taskTypes = mergeKeyed(
                base = b?.config?.taskTypes,
                local = l.config?.taskTypes.orEmpty(),
                remote = r.config?.taskTypes.orEmpty(),
                key = { it.id },
            ),
            taskRules = mergeKeyed(
                base = b?.config?.taskRules,
                local = l.config?.taskRules.orEmpty(),
                remote = r.config?.taskRules.orEmpty(),
                key = { row ->
                    val ck = row.courseKey?.takeIf { it.isNotBlank() } ?: return@mergeKeyed null
                    val tt = row.taskType?.takeIf { it.isNotBlank() } ?: return@mergeKeyed null
                    "$ck|$tt"
                },
            ),
        )

        val mergedData = WebDavDataDto(
            courses = mergeCourses(b?.data?.courses, l.data?.courses.orEmpty(), r.data?.courses.orEmpty()),
            todos = todos,
            exams = mergeExams(l.data?.exams.orEmpty(), r.data?.exams.orEmpty()),
        )

        return WebDavDocs.normalize(
            WebDavDocumentDto(
                format = WebDavDocs.FORMAT,
                schemaVersion = WebDavDocs.SCHEMA_VERSION,
                savedAt = WebDavTime.toIso(now),
                device = l.device,
                appVersion = l.appVersion,
                config = mergedConfig,
                data = mergedData,
                sync = WebDavSyncDto(deletedTodos = keptTombstones),
            )
        )
    }

    // ------------------------------------------------------------------ 待办

    /**
     * 待办合并：并集 + 每 id 唯一胜者。
     *
     * 对同一个 id 收集 4 种证据：本机/云端的存活版本与墓碑。存活版本之间取
     * `updatedAt` 较晚者（平手本机）；墓碑取 `deletedAt` 较晚者；最后比
     * 存活时间与删除时间 —— **严格晚于**才允许删除，**平手保留待办**
     * （与旧版 `fileWinsTask` 的「较晚者胜」口径一致：同一毫秒内保存的改动
     * 不该被一次删除吃掉）。
     */
    private fun mergeTodosAndTombstones(
        localTodos: List<WebDavTodoDto>,
        localDeleted: List<WebDavDeletedTodoDto>,
        remoteTodos: List<WebDavTodoDto>,
        remoteDeleted: List<WebDavDeletedTodoDto>,
    ): Pair<List<WebDavTodoDto>, List<WebDavDeletedTodoDto>> {
        val live = LinkedHashMap<String, WebDavTodoDto>()
        val dead = LinkedHashMap<String, WebDavDeletedTodoDto>()

        fun takeLive(row: WebDavTodoDto) {
            val id = row.id ?: return
            val cur = live[id]
            // 平手（同一毫秒）：本机先放进来的胜出，只接受严格更新的。
            if (cur == null || WebDavDocs.eventTime(row.updatedAt) > WebDavDocs.eventTime(cur.updatedAt)) {
                live[id] = row
            }
        }

        fun takeDead(row: WebDavDeletedTodoDto) {
            val id = row.id ?: return
            val cur = dead[id]
            if (cur == null) {
                dead[id] = row
                return
            }
            val curAt = WebDavDocs.eventTime(cur.deletedAt)
            val newAt = WebDavDocs.eventTime(row.deletedAt)
            if (newAt > curAt) {
                dead[id] = if (row.title.isNullOrBlank()) row.copy(title = cur.title) else row
            } else if (newAt == curAt && cur.title.isNullOrBlank() && !row.title.isNullOrBlank()) {
                dead[id] = cur.copy(title = row.title)
            }
        }

        // 先本机、后云端 → 平手时本机优先。
        for (row in localTodos) takeLive(row)
        for (row in remoteTodos) takeLive(row)
        for (row in localDeleted) takeDead(row)
        for (row in remoteDeleted) takeDead(row)

        val todos = mutableListOf<WebDavTodoDto>()
        val tombstones = mutableListOf<WebDavDeletedTodoDto>()
        val ids = (live.keys + dead.keys).distinct().sorted()
        for (id in ids) {
            val t = live[id]
            val d = dead[id]
            when {
                t != null && d != null -> {
                    if (WebDavDocs.eventTime(d.deletedAt) > WebDavDocs.eventTime(t.updatedAt)) {
                        tombstones += if (d.title.isNullOrBlank()) d.copy(title = t.title) else d
                    } else {
                        todos += t
                    }
                }
                t != null -> todos += t
                d != null -> tombstones += d
            }
        }
        return todos to tombstones
    }

    // ------------------------------------------------------------------ 课程

    /**
     * 课程合并：按 id 并集，**从不删除**。
     *
     * 两边都有同一门课且内容不同时：有 base 就三路判断（只有一边相对 base 变了，
     * 取变了的那边；两边都变或都没变 → 本机）；没有 base（首同步）→ 本机。
     * 这样「云端被另一台设备改了课程名/备注」能同步过来，而本机对同一门课的
     * 修改也不会被一份旧云端覆盖。
     */
    private fun mergeCourses(
        base: List<WebDavCourseDto>?,
        local: List<WebDavCourseDto>,
        remote: List<WebDavCourseDto>,
    ): List<WebDavCourseDto> {
        val baseMap = base.orEmpty().mapNotNull { c -> c.id?.let { it to c } }.toMap()
        val remoteMap = remote.mapNotNull { c -> c.id?.let { it to c } }.toMap()
        val out = LinkedHashMap<String, WebDavCourseDto>()
        for (l in local) {
            val id = l.id ?: continue
            val r = remoteMap[id]
            val chosen = when {
                r == null -> l
                r == l -> l
                else -> {
                    val b = baseMap[id]
                    when {
                        b != null && b == l -> r
                        b != null && b == r -> l
                        else -> l
                    }
                }
            }
            out[id] = chosen
        }
        for (r in remote) {
            val id = r.id ?: continue
            if (id !in out) out[id] = r
        }
        return out.values.toList()
    }

    // ------------------------------------------------------------------ 考试

    /** 考试合并：并集，`updatedAt` 大者胜（平手本机）；不传播删除。 */
    private fun mergeExams(local: List<WebDavExamDto>, remote: List<WebDavExamDto>): List<WebDavExamDto> {
        val out = LinkedHashMap<String, WebDavExamDto>()
        for (e in local) e.id?.let { out[it] = e }
        for (e in remote) {
            val id = e.id ?: continue
            val cur = out[id]
            if (cur == null || WebDavDocs.eventTime(e.updatedAt) > WebDavDocs.eventTime(cur.updatedAt)) {
                out[id] = e
            }
        }
        return out.values.toList()
    }

    // ------------------------------------------------------------------ 配置

    /** 校历块：整块三路判断。空块不会把对方的非空块盖掉。 */
    private fun mergeCalendar(base: CalendarDto?, local: CalendarDto?, remote: CalendarDto?): CalendarDto? {
        val l = local?.takeIf { !WebDavDocs.isCalendarEmpty(it) }
        val r = remote?.takeIf { !WebDavDocs.isCalendarEmpty(it) }
        val b = base?.takeIf { !WebDavDocs.isCalendarEmpty(it) }
        return when {
            l == null -> r
            r == null -> l
            l == r -> l
            b != null && b == l -> r
            b != null && b == r -> l
            else -> l
        }
    }

    /**
     * 带键列表（分类 / 规则）的三路合并：并集 + 冲突判断。
     *
     * 两边都有的键：内容相同直接用；不同则有 base 走三路，没有 base 以本机为准。
     * 只出现在一边的键保留（不传播删除）。
     */
    private fun <T> mergeKeyed(
        base: List<T>?,
        local: List<T>,
        remote: List<T>,
        key: (T) -> String?,
    ): List<T> {
        val baseMap = LinkedHashMap<String, T>()
        for (it in base.orEmpty()) key(it)?.let { k -> if (k !in baseMap) baseMap[k] = it }
        val remoteMap = LinkedHashMap<String, T>()
        for (it in remote) key(it)?.let { k -> if (k !in remoteMap) remoteMap[k] = it }

        val out = LinkedHashMap<String, T>()
        for (l in local) {
            val k = key(l) ?: continue
            val r = remoteMap[k]
            val chosen = when {
                r == null -> l
                r == l -> l
                else -> {
                    val b = baseMap[k]
                    when {
                        b != null && b == l -> r
                        b != null && b == r -> l
                        else -> l
                    }
                }
            }
            out[k] = chosen
        }
        for (r in remote) {
            val k = key(r) ?: continue
            if (k !in out) out[k] = r
        }
        return out.values.toList()
    }
}
