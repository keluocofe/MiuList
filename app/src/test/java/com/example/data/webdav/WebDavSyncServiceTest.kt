package com.example.data.webdav

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.di.AppContainer
import com.example.data.local.CourseEntity
import com.example.data.local.CourseSlotEntity
import com.example.data.local.ExamEntity
import com.example.data.local.SemesterEntity
import com.example.data.local.TaskEntity
import com.example.data.local.TimetablePeriodEntity
import com.example.data.model.SlotWithWeeks
import com.example.data.timetable.PeriodTable
import com.example.data.webdav.document.WebDavCourseDto
import com.example.data.webdav.document.WebDavDataDto
import com.example.data.webdav.document.WebDavDeletedTodoDto
import com.example.data.webdav.document.WebDavDocumentCodec
import com.example.data.webdav.document.WebDavDocumentDto
import com.example.data.webdav.document.WebDavDocs
import com.example.data.webdav.document.WebDavExamDto
import com.example.data.webdav.document.WebDavSlotDto
import com.example.data.webdav.document.WebDavSyncDto
import com.example.data.webdav.document.WebDavTodoDto
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDate

/**
 * WebDAV 同步的整条编排（拉 → 合并 → 推）用**内存里的假服务器**验证。
 *
 * 重点是「本地一份 + 云端一份，提交时自动合并两版」的几条承诺：
 * - 本机改动写进云端，文件是「配置 / 日程与待办」分块的新格式；
 * - 云端新增的被合并进来，本机已有的不丢（两边并集，待办与课程都如此）；
 * - 本机删除写墓碑、墓碑删掉别处的待办、旧副本不复活；
 * - 云端文件读不懂时绝不覆盖；
 * - **上传失败时本地副本已落盘**，网络恢复后下一次提交补上；
 * - 412 冲突时重新拉取合并后再写；
 * - 旧版 v4 快照文件仍能读入合并。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WebDavSyncServiceTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val codec = WebDavDocumentCodec()

    private fun container(): AppContainer = AppContainer(context)

    @Before
    fun setUp() = runBlocking { reset(container()) }

    @After
    fun tearDown() = runBlocking { reset(container()) }

    private suspend fun reset(c: AppContainer) {
        c.database.taskTombstoneDao().clear()
        c.database.taskDao().clearTasks()
        c.database.customTaskTypeDao().clear()
        c.database.taskGenerationRuleDao().clear()
        c.database.examDao().clearExams()
        c.courseRepository.clearAllCourses()
        c.settingsRepository.replaceAll(emptyList())
        c.calendarRepository.saveCalendar(
            semester = null,
            periods = emptyList(),
            noClass = emptyList(),
            makeup = emptyList(),
            replacePeriods = false,
            replaceNoClass = true,
            replaceMakeup = true,
        )
        File(context.filesDir, "webdav").deleteRecursively()
    }

    // ------------------------------------------------------------------ 假服务器

    /**
     * 一台最小可用的 WebDAV 服务器。
     *
     * - [text] 为 null = 文件不存在；
     * - 每次 PUT 换一枚新 ETag（真实平台都这样）；
     * - `If-Match` 不匹配回 412；[conflictOnce] 模拟「读完之后别人又写了一份」；
     * - [offline] = 网络不通。
     */
    private class FakeServer : WebDavClient {
        var text: String? = null
        var etag: String? = null
        var puts = 0
        var gets = 0
        var offline = false

        /** 非 null：下一次 PUT 时先把这份写进云端并回 412（模拟并发写）。 */
        var conflictOnce: String? = null
        private var rev = 0

        override suspend fun fetch(
            url: String,
            username: String,
            password: String,
            etag: String?,
        ): WebDavFetch {
            if (offline) throw WebDavException(WebDavFailureKind.NETWORK, "网络不可用")
            gets++
            val body = text ?: return WebDavFetch.Missing
            if (etag != null && etag == this.etag) return WebDavFetch.NotModified
            return WebDavFetch.Body(body, this.etag)
        }

        override suspend fun upload(
            url: String,
            username: String,
            password: String,
            text: String,
            ifMatch: String?,
        ): String? {
            if (offline) throw WebDavException(WebDavFailureKind.NETWORK, "网络不可用")
            val concurrent = conflictOnce
            if (concurrent != null) {
                conflictOnce = null
                this.text = concurrent
                etag = "c${++rev}"
                throw WebDavException(WebDavFailureKind.SERVER, "文件已被其他设备更新（HTTP 412）", code = 412)
            }
            if (ifMatch != null && ifMatch != etag) {
                throw WebDavException(WebDavFailureKind.SERVER, "文件已被其他设备更新（HTTP 412）", code = 412)
            }
            puts++
            this.text = text
            etag = "e${++rev}"
            return etag
        }

        override suspend fun verify(url: String, username: String, password: String) {
            fetch(url, username, password, null)
        }

        /** 模拟另一台设备写入。 */
        fun writeFromAnotherDevice(newText: String) {
            text = newText
            etag = "x${++rev}"
        }
    }

    private fun newService(server: FakeServer, c: AppContainer = container()): WebDavSyncService {
        val prefs = WebDavPreferences(context)
        prefs.clear()
        prefs.url = "https://dav.example.test/dav/MiuList"
        prefs.fileName = "miulist.json"
        prefs.autoSync = true
        return WebDavSyncService(
            context = context,
            prefs = prefs,
            client = server,
            exportService = c.exportService,
            importService = c.importService,
            taskRepository = c.taskRepository,
            dataChanges = emptyFlow(),
        )
    }

    // ------------------------------------------------------------------ 数据种子

    private suspend fun seedTask(c: AppContainer, uid: String, title: String, updatedAt: Long = 1_000L) {
        c.database.taskDao().insertTask(
            TaskEntity(
                courseId = TaskEntity.UNLINKED_COURSE_ID,
                courseName = TaskEntity.UNLINKED_COURSE_NAME,
                courseCategory = "",
                courseColorHex = TaskEntity.UNLINKED_COLOR_HEX,
                title = title,
                taskType = "POST_CLASS",
                dueDateTimestamp = TaskEntity.NO_DUE_TIMESTAMP,
                syncUid = uid,
                updatedAt = updatedAt,
                createdAt = 500L,
            )
        )
    }

    private suspend fun seedCourse(c: AppContainer) {
        c.courseRepository.saveCourseWithSlots(
            CourseEntity(
                name = "高等数学",
                code = "CS101",
                category = "公共基础",
                teacher = "王教授",
                classroom = "教二-301",
                colorHex = "#93C5FD",
            ),
            listOf(
                SlotWithWeeks(
                    slot = CourseSlotEntity(
                        courseId = 0, dayOfWeek = 1, startPeriod = 1, endPeriod = 2, classroom = "教二-301"
                    ),
                    weeks = setOf(1, 2, 3, 4),
                )
            ),
        )
    }

    private suspend fun seedSemester(c: AppContainer) {
        c.calendarRepository.saveCalendar(
            semester = SemesterEntity(
                name = "2026-2027学年第一学期",
                yearSpan = "2026-2027",
                term = "秋冬",
                startEpochDay = LocalDate.of(2026, 9, 7).toEpochDay(),
                firstMondayEpochDay = LocalDate.of(2026, 9, 7).toEpochDay(),
                endEpochDay = LocalDate.of(2027, 1, 17).toEpochDay(),
                totalWeeks = 16,
                periodsPerDay = PeriodTable.DEFAULT_PERIODS.size,
            ),
            periods = PeriodTable.DEFAULT_PERIODS.map {
                TimetablePeriodEntity(it.period, it.startMinute, it.endMinute, it.section)
            },
            noClass = emptyList(),
            makeup = emptyList(),
            replacePeriods = true,
            replaceNoClass = true,
            replaceMakeup = true,
        )
    }

    private suspend fun localTodoIds(c: AppContainer): List<String> =
        c.database.taskDao().getAllTasksOnce().map { it.syncUid }.sorted()

    // ------------------------------------------------------------------ 构造远端文档

    private fun encodeDoc(doc: WebDavDocumentDto): String = codec.encode(
        WebDavDocumentDto(
            format = WebDavDocs.FORMAT,
            schemaVersion = WebDavDocs.SCHEMA_VERSION,
            savedAt = "2026-12-17T09:00:00+08:00",
            device = "other-device",
            appVersion = "1.2.1",
            config = doc.config,
            data = doc.data,
            sync = doc.sync,
        )
    )

    private fun remoteTodo(uid: String, title: String, updatedAt: String = "2026-12-17T08:00:00+08:00") =
        WebDavTodoDto(id = uid, title = title, type = "POST_CLASS", updatedAt = updatedAt)

    private fun remoteDeleted(uid: String, deletedAt: String, title: String = "删掉的") =
        WebDavDeletedTodoDto(id = uid, deletedAt = deletedAt, title = title)

    // ------------------------------------------------------------------ 自动保存与文件格式

    @Test
    fun `本机改动写进云端且文件是配置与日程分块的新格式`() = runBlocking {
        val c = container()
        val server = FakeServer()
        val sync = newService(server, c)
        seedTask(c, "u1", "第 6 周作业")
        seedCourse(c)
        seedSemester(c)

        val outcome = sync.pushIfChanged()

        assertTrue("本该上传成功：${outcome.message}", outcome.ok && outcome.uploaded)
        val raw = server.text.orEmpty()
        assertTrue("顶层应是 format + config + data：$raw", raw.contains("\"format\": \"miulist-webdav\""))
        assertTrue("应有配置块", raw.contains("\"config\""))
        assertTrue("应有日程/待办块", raw.contains("\"data\""))
        assertTrue("配置里应有校历", raw.contains("\"calendar\""))

        val doc = codec.decode(raw)
        assertEquals("u1", doc.data?.todos?.single()?.id)
        assertEquals("第 6 周作业", doc.data?.todos?.single()?.title)
        assertEquals("高等数学", doc.data?.courses?.single()?.name)
        assertEquals(1, doc.data?.courses?.single()?.slots?.single()?.weekday)
        val updatedAt = doc.data?.todos?.single()?.updatedAt.orEmpty()
        assertTrue(
            "待办时间应是人类可读的 ISO-8601（带时区）：$updatedAt",
            Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}.*\+08:00""").matches(updatedAt)
        )
        assertNotNull("配置里的校历要带上", doc.config?.calendar)
        // 本地副本也写出来了（「本地一份」）
        assertTrue(File(File(context.filesDir, "webdav"), "miulist.json").isFile)
    }

    @Test
    fun `内容没变时不再重复上传`() = runBlocking {
        val c = container()
        val server = FakeServer()
        val sync = newService(server, c)
        seedTask(c, "u1", "作业")

        sync.pushIfChanged()
        val puts = server.puts
        sync.pushIfChanged()

        assertEquals("内容没变不该再写一次", puts, server.puts)
    }

    // ------------------------------------------------------------------ 两版合并

    @Test
    fun `云端新增与本机新增在一次提交后两边并集都不丢`() = runBlocking {
        val c = container()
        val server = FakeServer()
        val sync = newService(server, c)
        seedTask(c, "u1", "本机写的")

        // 另一台设备已经往云端放了 u2（它还没有 u1）
        server.writeFromAnotherDevice(
            encodeDoc(WebDavDocumentDto(data = WebDavDataDto(todos = listOf(remoteTodo("u2", "平板上写的")))))
        )

        val outcome = sync.syncNow()

        assertTrue("本该成功：${outcome.message}", outcome.ok)
        assertEquals("本机要有两边全部", listOf("u1", "u2"), localTodoIds(c))
        val remote = codec.decode(server.text!!).data?.todos.orEmpty().mapNotNull { it.id }.sorted()
        assertEquals("云端写回的也必须是并集", listOf("u1", "u2"), remote)
        assertTrue("云端原来只有 u2，必须 PUT 合并结果", outcome.uploaded)
    }

    @Test
    fun `云端新增的课程会被合并进来而本机课程不丢`() = runBlocking {
        val c = container()
        val server = FakeServer()
        val sync = newService(server, c)
        seedCourse(c)

        val otherCourse = WebDavCourseDto(
            id = "PHYS101|大学物理|李教授",
            name = "大学物理",
            code = "PHYS101",
            teacher = "李教授",
            category = "公共基础",
            slots = listOf(WebDavSlotDto(weekday = 2, startPeriod = 3, endPeriod = 4, classroom = "理一-101", weeks = listOf(1, 2))),
        )
        server.writeFromAnotherDevice(
            encodeDoc(WebDavDocumentDto(data = WebDavDataDto(courses = listOf(otherCourse))))
        )

        val outcome = sync.syncNow()

        assertTrue("本该成功：${outcome.message}", outcome.ok)
        val localNames = c.courseRepository.getAllCoursesOnce().map { it.name }.sorted()
        assertEquals("两边的课都要在", listOf("大学物理", "高等数学"), localNames)
        val remoteNames = codec.decode(server.text!!).data?.courses.orEmpty().mapNotNull { it.name }.sorted()
        assertEquals("云端也合并成两门", listOf("大学物理", "高等数学"), remoteNames)
    }

    // ------------------------------------------------------------------ 删除

    @Test
    fun `本机删除之后文件里是墓碑而不是那条待办`() = runBlocking {
        val c = container()
        val server = FakeServer()
        val sync = newService(server, c)
        seedTask(c, "u1", "要删掉的作业")
        sync.pushIfChanged()

        c.taskRepository.deleteTask(c.database.taskDao().getBySyncUid("u1")!!)
        val outcome = sync.pushIfChanged()

        assertTrue("本该上传成功：${outcome.message}", outcome.uploaded)
        val doc = codec.decode(server.text!!)
        assertTrue("待办列表里不该再有它", doc.data?.todos.orEmpty().none { it.id == "u1" })
        val tomb = doc.sync?.deletedTodos.orEmpty().firstOrNull { it.id == "u1" }
        assertNotNull("删除要写进 sync.deletedTodos", tomb)
        assertEquals("要删掉的作业", tomb?.title)
    }

    @Test
    fun `远端旧副本不会把本机删掉的待办复活`() = runBlocking {
        val c = container()
        val server = FakeServer()
        val sync = newService(server, c)
        seedTask(c, "u1", "作业")
        sync.pushIfChanged()
        c.taskRepository.deleteTask(c.database.taskDao().getBySyncUid("u1")!!)

        // 另一台设备还没收到删除，把带那条待办的旧副本又写了一遍
        server.writeFromAnotherDevice(
            encodeDoc(WebDavDocumentDto(data = WebDavDataDto(todos = listOf(remoteTodo("u1", "作业", "2026-12-17T07:00:00+08:00")))))
        )

        val outcome = sync.syncNow()

        assertTrue(outcome.ok)
        assertNull("删掉的待办被旧副本复活了", c.database.taskDao().getBySyncUid("u1"))
        val doc = codec.decode(server.text!!)
        assertTrue(doc.data?.todos.orEmpty().none { it.id == "u1" })
        assertNotNull("云端要保留墓碑", doc.sync?.deletedTodos.orEmpty().firstOrNull { it.id == "u1" })
    }

    @Test
    fun `远端墓碑会把本机待办删掉`() = runBlocking {
        val c = container()
        val server = FakeServer()
        val sync = newService(server, c)
        seedTask(c, "u1", "作业", updatedAt = 1_000L)
        sync.pushIfChanged()

        server.writeFromAnotherDevice(
            encodeDoc(
                WebDavDocumentDto(
                    data = WebDavDataDto(todos = emptyList()),
                    sync = WebDavSyncDto(deletedTodos = listOf(remoteDeleted("u1", "2099-01-01T00:00:00+08:00"))),
                )
            )
        )

        val outcome = sync.syncNow()

        assertTrue(outcome.ok)
        assertNull("远端墓碑比本机记录新，要删掉", c.database.taskDao().getBySyncUid("u1"))
    }

    // ------------------------------------------------------------------ 故障与重试

    @Test
    fun `远端文件读不懂时绝不覆盖它`() = runBlocking {
        val c = container()
        val server = FakeServer()
        val sync = newService(server, c)
        seedTask(c, "u1", "作业")

        server.writeFromAnotherDevice("{ 这不是一份快照 }")
        val outcome = sync.pushIfChanged()

        assertFalse("读不懂必须失败", outcome.ok)
        assertEquals("远端内容必须原样保留", "{ 这不是一份快照 }", server.text)
        assertEquals("不能写上去", 0, server.puts)
    }

    @Test
    fun `上传失败时本地副本已经落盘恢复后下一次提交补上`() = runBlocking {
        val c = container()
        val server = FakeServer()
        val sync = newService(server, c)
        seedTask(c, "u1", "离线时写的作业")
        server.offline = true

        val failed = sync.pushIfChanged()

        assertFalse("离线时同步必须失败而不是假装成功", failed.ok)
        val localFile = File(File(context.filesDir, "webdav"), "miulist.json")
        assertTrue("本地副本必须在失败时也已写出：${localFile.absolutePath}", localFile.isFile)
        val localDoc = codec.decode(localFile.readText())
        assertEquals("u1", localDoc.data?.todos?.single()?.id)

        server.offline = false
        val recovered = sync.pushIfChanged()
        assertTrue("网络恢复后应补传成功：${recovered.message}", recovered.ok && recovered.uploaded)
        assertTrue("云端此时应拿到那一条", server.text.orEmpty().contains("\"u1\""))
    }

    @Test
    fun `412冲突会重新拉取合并后再写且两边都不丢`() = runBlocking {
        val c = container()
        val server = FakeServer()
        val sync = newService(server, c)
        seedTask(c, "u1", "作业")
        sync.pushIfChanged()

        // 本机再新增一条 u3
        seedTask(c, "u3", "本机新加", updatedAt = 2_000L)
        // 云端在读到之后被另一台设备写了 u2（带 u1 与 u2）
        server.conflictOnce = encodeDoc(
            WebDavDocumentDto(
                data = WebDavDataDto(
                    todos = listOf(
                        remoteTodo("u1", "作业", "2026-12-17T07:00:00+08:00"),
                        remoteTodo("u2", "平板上加的", "2026-12-17T09:30:00+08:00"),
                    )
                )
            )
        )

        val outcome = sync.syncNow()

        assertTrue("冲突后重试应成功：${outcome.message}", outcome.ok)
        assertEquals("本机要有三条", listOf("u1", "u2", "u3"), localTodoIds(c))
        val remote = codec.decode(server.text!!).data?.todos.orEmpty().mapNotNull { it.id }.sorted()
        assertEquals("云端也要有三条", listOf("u1", "u2", "u3"), remote)
    }

    // ------------------------------------------------------------------ 旧格式与规范化

    @Test
    fun `旧版v4快照格式的云端文件仍能被读入并合并`() = runBlocking {
        val c = container()
        val server = FakeServer()
        val sync = newService(server, c)

        val legacyJson = """
            {
              "schemaVersion": 4,
              "provenance": {"source": "snapshot", "generator": "MiuList", "generatedAt": "2026-12-02T21:00:00"},
              "tasks": [
                {
                  "syncUid": "legacy-1",
                  "title": "上一版写上去的待办",
                  "taskType": "POST_CLASS",
                  "updatedAt": 1000
                }
              ]
            }
        """.trimIndent()
        server.writeFromAnotherDevice(legacyJson)
        seedTask(c, "u1", "本机待办")

        val outcome = sync.syncNow()

        assertTrue("旧格式要能读：${outcome.message}", outcome.ok)
        assertNotNull("旧文件里的待办要并进来", c.database.taskDao().getBySyncUid("legacy-1"))
        assertNotNull("本机待办不丢", c.database.taskDao().getBySyncUid("u1"))
    }

    @Test
    fun `同一文档里重复的待办与墓碑只留胜者`() {
        // 云端是外部工具拼出来的：同一 id 既有待办又有更晚的墓碑 —— 只能留墓碑。
        val raw = encodeDoc(
            WebDavDocumentDto(
                data = WebDavDataDto(todos = listOf(remoteTodo("ghost", "本来要删的", "2026-12-17T08:00:00+08:00"))),
                sync = WebDavSyncDto(deletedTodos = listOf(remoteDeleted("ghost", "2026-12-17T09:00:00+08:00"))),
            )
        )
        val doc = codec.decode(raw)
        assertTrue("幽灵待办不能留在 data.todos", doc.data?.todos.orEmpty().none { it.id == "ghost" })
        assertEquals("ghost", doc.sync?.deletedTodos?.single()?.id)
    }

    @Test
    fun `云端残留已删待办的旧副本时提交会把规范化结果写回云端`() = runBlocking {
        val c = container()
        val server = FakeServer()
        val sync = newService(server, c)

        // 云端被外部工具写成「同一条待办既有旧的活记录，又有更晚的墓碑」。
        // 规范化解码只留墓碑，所以合并结果与本机指纹相同；但原文仍把已删的待办
        // 摆在 data.todos 里，只读 data 的工具会看到它 —— 提交时必须写回清理掉。
        // 注意不能用 codec.encode 构造：它自己就会规范化，写出来的已经干净了。
        val dirty = """
            {
              "format": "miulist-webdav",
              "schemaVersion": 1,
              "savedAt": "2026-12-17T09:00:00+08:00",
              "data": {
                "todos": [
                  { "id": "ghost", "title": "本来要删的", "updatedAt": "2026-12-17T08:00:00+08:00" }
                ]
              },
              "sync": {
                "deletedTodos": [
                  { "id": "ghost", "title": "删掉的", "deletedAt": "2026-12-17T09:00:00+08:00" }
                ]
              }
            }
        """.trimIndent()
        assertTrue("原文应被识别为有待清理的冲突", codec.hasResolvableConflict(dirty))
        server.writeFromAnotherDevice(dirty)

        val outcome = sync.syncNow()

        assertTrue("同步应成功：${outcome.message}", outcome.ok)
        assertTrue("规范化后指纹相同，但原文有冲突 → 仍要写回一次", outcome.uploaded)
        assertEquals("云端应被写入一次", 1, server.puts)
        assertFalse("清理后的云端原文不应再有冲突", codec.hasResolvableConflict(server.text.orEmpty()))

        // 直接看原文（不走会规范化的 decode）：data.todos 里不能再有幽灵待办
        val rawParsed = com.example.data.codec.ScheduleMoshi.instance
            .adapter(WebDavDocumentDto::class.java)
            .fromJson(server.text!!)!!
        assertTrue("data.todos 不能留着已删待办", rawParsed.data?.todos.orEmpty().none { it.id == "ghost" })
        assertEquals("墓碑要保留", "ghost", rawParsed.sync?.deletedTodos?.single()?.id)

        // 干净之后不再重复写：第二次提交不应再 PUT
        val again = sync.syncNow()
        assertTrue(again.ok)
        assertEquals("已干净就不该再写", 1, server.puts)
    }

    @Test
    fun `后台拉取到云端脏文件后下一次提交仍会把规范化结果写回`() = runBlocking {
        val c = container()
        val server = FakeServer()
        val sync = newService(server, c)
        seedTask(c, "u1", "作业")
        sync.pushIfChanged() // 建立基线：本机与云端一致，prefs 记下 ETag
        assertEquals(1, server.puts)

        // 外部工具把「已删待办 ghost 的旧副本 + 更晚的墓碑」连同 u1 一起写进云端
        val dirty = """
            {
              "format": "miulist-webdav",
              "schemaVersion": 1,
              "savedAt": "2026-12-17T10:00:00+08:00",
              "data": {
                "todos": [
                  { "id": "u1", "title": "作业", "type": "POST_CLASS", "updatedAt": "2026-12-17T09:00:00+08:00" },
                  { "id": "ghost", "title": "本来要删的", "updatedAt": "2026-12-17T08:00:00+08:00" }
                ]
              },
              "sync": {
                "deletedTodos": [
                  { "id": "ghost", "title": "删掉的", "deletedAt": "2026-12-17T09:30:00+08:00" }
                ]
              }
            }
        """.trimIndent()
        server.writeFromAnotherDevice(dirty)

        // 后台只拉：合并（留下 u1 + 墓碑）但不写云端；此时绝不能把脏文件的 ETag 当成已同步。
        val pull = sync.pullIfConfigured()
        assertTrue("后台拉取应成功：${pull.message}", pull.ok && !pull.uploaded)
        assertEquals("只拉不推", 1, server.puts)
        assertTrue("脏文件还在云端", codec.hasResolvableConflict(server.text.orEmpty()))

        // 下一次提交（即便本机没改任何东西）必须重新拿到 200 并把规范结果写回
        val push = sync.pushIfChanged()
        assertTrue("提交应成功：${push.message}", push.ok)
        assertTrue("应写回规范化结果清理云端", push.uploaded)
        assertEquals(2, server.puts)
        assertFalse("云端应已干净", codec.hasResolvableConflict(server.text.orEmpty()))
        val rawParsed = com.example.data.codec.ScheduleMoshi.instance
            .adapter(WebDavDocumentDto::class.java)
            .fromJson(server.text!!)!!
        assertTrue("data.todos 不能留着已删待办", rawParsed.data?.todos.orEmpty().none { it.id == "ghost" })
        assertTrue("正常待办 u1 不丢", rawParsed.data?.todos.orEmpty().any { it.id == "u1" })
        assertEquals("墓碑要保留", "ghost", rawParsed.sync?.deletedTodos?.single()?.id)
    }

    @Test
    fun `考试按更新时间合并且不丢`() = runBlocking {
        val c = container()
        val server = FakeServer()
        val sync = newService(server, c)
        c.database.examDao().insertExams(
            listOf(
                ExamEntity(
                    xkkh = "(2026-2027-1)-MATH101-001",
                    courseCode = "MATH101",
                    courseName = "高等数学",
                    kind = "FINAL",
                    startAt = 1_800_000_000_000L,
                    classroom = "教一-101",
                    updatedAt = 5_000L,
                )
            )
        )

        server.writeFromAnotherDevice(
            encodeDoc(
                WebDavDocumentDto(
                    data = WebDavDataDto(
                        exams = listOf(
                            WebDavExamDto(
                                id = "(2026-2027-1)-PHYS101-001",
                                courseCode = "PHYS101",
                                courseName = "大学物理",
                                kind = "MIDTERM",
                                startMinute = 540,
                                endMinute = 600,
                                updatedAt = "2026-12-17T08:00:00+08:00",
                            )
                        )
                    )
                )
            )
        )

        val outcome = sync.syncNow()
        assertTrue(outcome.ok)
        val exams = c.database.examDao().getAllExamsOnce().map { it.xkkh }.sorted()
        assertEquals(2, exams.size)
    }
}
