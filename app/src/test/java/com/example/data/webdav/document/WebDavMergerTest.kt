package com.example.data.webdav.document

import com.example.data.codec.CalendarDto
import com.example.data.codec.PeriodDto
import com.example.data.codec.TermConfigDto
import com.example.data.codec.TaskTypeDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 合并规则单测（纯 JVM，不依赖 Android / Room）。
 *
 * 守住的是「一次提交自动合并两版，不丢数据」的语义：
 * 并集优先、较晚者胜、墓碑删旧不删新、课程/考试不传播删除、三路判断、指纹不受元数据影响。
 */
class WebDavMergerTest {

    private fun iso(ms: Long): String = WebDavTime.toIso(ms)!!

    private fun todo(id: String, title: String = "待办 $id", updatedAt: Long) =
        WebDavTodoDto(id = id, title = title, type = "POST_CLASS", updatedAt = iso(updatedAt))

    private fun tomb(id: String, at: Long, title: String = "已删 $id") =
        WebDavDeletedTodoDto(id = id, deletedAt = iso(at), title = title)

    private fun course(id: String, name: String = "课程 $id", note: String = "") =
        WebDavCourseDto(id = id, name = name, note = note)

    private fun doc(
        todos: List<WebDavTodoDto> = emptyList(),
        deleted: List<WebDavDeletedTodoDto> = emptyList(),
        courses: List<WebDavCourseDto> = emptyList(),
        calendar: CalendarDto? = null,
        taskTypes: List<TaskTypeDto> = emptyList(),
        savedAt: Long = 0L,
        device: String = "dev",
    ) = WebDavDocs.normalize(
        WebDavDocumentDto(
            format = WebDavDocs.FORMAT,
            schemaVersion = WebDavDocs.SCHEMA_VERSION,
            savedAt = WebDavTime.toIso(savedAt),
            device = device,
            config = WebDavConfigDto(calendar = calendar, taskTypes = taskTypes),
            data = WebDavDataDto(courses = courses, todos = todos, exams = emptyList()),
            sync = WebDavSyncDto(deletedTodos = deleted),
        )
    )

    private val NOW = 1_800_000_000_000L

    private fun merge(base: WebDavDocumentDto?, local: WebDavDocumentDto, remote: WebDavDocumentDto) =
        WebDavMerger.merge(base, local, remote, NOW)

    @Test
    fun `待办按 id 取并集，同一 id 较晚者胜`() {
        val local = doc(todos = listOf(todo("a", updatedAt = NOW - 5_000), todo("b", "本机改的", updatedAt = NOW - 1_000)))
        val remote = doc(todos = listOf(todo("b", "云端旧的", updatedAt = NOW - 3_000), todo("c", updatedAt = NOW - 8_000)))

        val merged = merge(null, local, remote)

        val byId = merged.data!!.todos!!.associateBy { it.id }
        assertEquals(setOf("a", "b", "c"), byId.keys)
        assertEquals("本机那条更晚，保留本机的标题", "本机改的", byId["b"]!!.title)
        assertTrue(merged.sync!!.deletedTodos!!.isEmpty())
    }

    @Test
    fun `较晚的墓碑删掉较旧的待办，较晚的待办压过较旧的墓碑`() {
        // a：本机删了（3000），云端还留着更旧的版本（1000）→ 仍是删除
        // b：本机删过（1000），云端把它改回来了（3000）→ 保留待办（删了又改）
        val local = doc(
            todos = listOf(todo("a", updatedAt = NOW - 9_000), todo("b", "改回来了", updatedAt = NOW - 2_000)),
            deleted = listOf(tomb("b", NOW - 8_000)),
        )
        val remote = doc(
            todos = listOf(todo("a", updatedAt = NOW - 8_000)),
            deleted = listOf(tomb("a", NOW - 2_000)),
        )

        val merged = merge(null, local, remote)

        val liveIds = merged.data!!.todos!!.map { it.id }.toSet()
        val deadIds = merged.sync!!.deletedTodos!!.map { it.id }.toSet()
        assertEquals("b 应留在待办里", setOf("b"), liveIds)
        assertEquals("a 应是删除墓碑", setOf("a"), deadIds)
        assertEquals("删了又改的标题要保留", "改回来了", merged.data!!.todos!!.single().title)
        assertTrue("墓碑必须保留标题给读文件的人看", merged.sync!!.deletedTodos!!.single().title.orEmpty().isNotBlank())
    }

    @Test
    fun `双方同毫秒的待办改动与删除平手时保留待办`() {
        val local = doc(todos = listOf(todo("a", "活的", updatedAt = NOW - 1_000)))
        val remote = doc(deleted = listOf(tomb("a", NOW - 1_000)))

        val merged = merge(null, local, remote)

        assertEquals("a", merged.data!!.todos!!.single().id)
        assertTrue(merged.sync!!.deletedTodos!!.isEmpty())
    }

    @Test
    fun `课程并集且从不删除`() {
        val local = doc(courses = listOf(course("c1", "高等数学")))
        val remote = doc(courses = listOf(course("c2", "大学物理")))

        val merged = merge(null, local, remote)

        assertEquals(listOf("c1", "c2"), merged.data!!.courses!!.mapNotNull { it.id }.sorted())
    }

    @Test
    fun `课程冲突：只有一边相对 base 改了就用那一边，两边都改以本机为准`() {
        val base = doc(courses = listOf(course("c1", "高等数学", note = "旧备注")))

        // 只有云端改了备注 → 取云端
        val remoteChanged = doc(courses = listOf(course("c1", "高等数学", note = "云端新备注")))
        val merged1 = merge(base, base, remoteChanged)
        assertEquals("云端新备注", merged1.data!!.courses!!.single().note)

        // 只有本机改了备注 → 取本机（不会被 base 一样的云端改回去）
        val localChanged = doc(courses = listOf(course("c1", "高等数学", note = "本机新备注")))
        val merged2 = merge(base, localChanged, base)
        assertEquals("本机新备注", merged2.data!!.courses!!.single().note)

        // 两边都改了 → 本机优先
        val merged3 = merge(base, localChanged, remoteChanged)
        assertEquals("本机新备注", merged3.data!!.courses!!.single().note)
    }

    @Test
    fun `配置校历：空块不会覆盖非空，冲突时较晚改动方胜`() {
        val cal1 = CalendarDto(
            termConfigs = listOf(TermConfigDto(year = "2026-2027", term = 0, begin = 20260907, end = 20261101, firstWeekNo = 1)),
            periods = listOf(PeriodDto(period = 1, startTime = "08:00", endTime = "08:45", section = "上午")),
        )
        val cal2 = cal1.copy(periods = listOf(PeriodDto(period = 1, startTime = "08:30", endTime = "09:15", section = "上午")))

        // 规范化后 CalendarDto 的列表字段统一成非空列表（空 = 空 list），比较用同一个形状
        fun norm(c: CalendarDto) = WebDavDocs.normalize(doc(calendar = c)).config!!.calendar!!
        val n1 = norm(cal1)
        val n2 = norm(cal2)

        // base 没有校历，云端有一份 → 应取云端（新设备恢复备份）
        assertEquals(n1, merge(null, doc(), doc(calendar = cal1)).config!!.calendar)

        // base 为空、云端空 → 本机非空保留
        assertEquals(n1, merge(null, doc(calendar = cal1), doc()).config!!.calendar)

        // base=cal1，只有云端改成 cal2 → 取 cal2
        assertEquals(n2, merge(doc(calendar = cal1), doc(calendar = cal1), doc(calendar = cal2)).config!!.calendar)

        // base=cal1，只有本机改成 cal2 → 取 cal2
        assertEquals(n2, merge(doc(calendar = cal1), doc(calendar = cal2), doc(calendar = cal1)).config!!.calendar)
    }

    @Test
    fun `分类列表按 id 并集`() {
        val t1 = TaskTypeDto(id = "t1", label = "大作业", colorHex = "#112233", inkHex = "#FFFFFF", sortOrder = 1)
        val t2 = TaskTypeDto(id = "t2", label = "实验", colorHex = "#445566", inkHex = "#FFFFFF", sortOrder = 2)

        val merged = merge(null, doc(taskTypes = listOf(t1)), doc(taskTypes = listOf(t2)))

        assertEquals(listOf("t1", "t2"), merged.config!!.taskTypes!!.mapNotNull { it.id }.sorted())
    }

    @Test
    fun `指纹忽略保存时间、设备与列表顺序`() {
        val a = doc(todos = listOf(todo("a", updatedAt = 1_000L), todo("b", updatedAt = 2_000L)), savedAt = 100L, device = "phone")
        val b = doc(todos = listOf(todo("b", updatedAt = 2_000L), todo("a", updatedAt = 1_000L)), savedAt = 999L, device = "tablet")

        assertEquals(WebDavDocs.contentHash(a), WebDavDocs.contentHash(b))

        val changed = doc(todos = listOf(todo("a", "改过了", updatedAt = 1_000L), todo("b", updatedAt = 2_000L)))
        assertTrue(WebDavDocs.contentHash(a) != WebDavDocs.contentHash(changed))
    }

    @Test
    fun `病态条目在规范化时被丢弃，过期墓碑被清理`() {
        val dirty = WebDavDocumentDto(
            format = WebDavDocs.FORMAT,
            data = WebDavDataDto(
                todos = listOf(
                    WebDavTodoDto(id = "", title = "没 id", updatedAt = iso(1_000L)),
                    WebDavTodoDto(id = "no-title", title = " ", updatedAt = iso(1_000L)),
                    WebDavTodoDto(id = "ok", title = "正常", updatedAt = iso(1_000L)),
                ),
                courses = listOf(WebDavCourseDto(id = "x", name = "")),
            ),
            sync = WebDavSyncDto(
                deletedTodos = listOf(
                    tomb("old", 1_000L),
                    tomb("fresh", NOW - 1_000L),
                )
            ),
        )
        val normalized = WebDavDocs.normalize(dirty)
        assertEquals(listOf("ok"), normalized.data!!.todos!!.map { it.id })
        assertTrue("无名课程要丢弃", normalized.data!!.courses!!.isEmpty())

        val merged = WebDavMerger.merge(null, normalized, doc(), NOW)
        val deadIds = merged.sync!!.deletedTodos!!.map { it.id }
        assertTrue("超过 90 天的墓碑要清掉", "old" !in deadIds)
        assertTrue("新墓碑保留", "fresh" in deadIds)
    }

    @Test
    fun `规范化把时间统一成带时区的固定写法`() {
        val mixed = WebDavTodoDto(id = "a", title = "t", updatedAt = "2026-12-17T00:00:00Z")
        val n = WebDavDocs.normalize(WebDavDocumentDto(data = WebDavDataDto(todos = listOf(mixed))))
        val normalized = n.data!!.todos!!.single().updatedAt!!
        assertTrue("应统一成 +08:00 写法：$normalized", normalized.endsWith("+08:00"))
        assertEquals(WebDavTime.toIso(WebDavTime.parse("2026-12-17T00:00:00Z")), normalized)
        assertNotNull(WebDavTime.parse("2026-12-17"))
        assertNull(WebDavTime.parse("不是时间"))
    }
}
