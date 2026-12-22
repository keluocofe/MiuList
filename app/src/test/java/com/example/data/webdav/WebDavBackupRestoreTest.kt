package com.example.data.webdav

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.di.AppContainer
import com.example.data.local.CourseEntity
import com.example.data.local.CourseSlotEntity
import com.example.data.local.CustomTaskTypeEntity
import com.example.data.local.SemesterEntity
import com.example.data.local.TaskEntity
import com.example.data.local.TimetablePeriodEntity
import com.example.data.model.SlotWithWeeks
import com.example.data.transfer.ImportStrategy
import com.example.data.transfer.PreviewResult
import com.example.data.timetable.PeriodTable
import com.example.data.webdav.document.WebDavDocumentCodec
import com.example.data.webdav.document.WebDavDocumentMapper
import com.example.data.webdav.document.WebDavDocs
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/**
 * 「WebDAV 文件同时作为备份使用」的整链验证：
 *
 * 源库（有课程、待办、学期、自定义分类）→ 导出成 WebDAV 文档 → 文档 JSON 里
 * 配置 / 日程分块可读 → 清库模拟换机 → 文档再变回 v4 快照 JSON 走 SNAPSHOT 导入 →
 * 课程、待办、学期、自定义分类全部回来。
 *
 * 这条链同时钉住一件事：**校历（学期 / 作息）在 SNAPSHOT 导入里也要落库**。
 * 早先 SNAPSHOT 只写 MERGE 的校历分支，新设备同步完校历是空的 —— 备份不完整。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WebDavBackupRestoreTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val codec = WebDavDocumentCodec()

    @Before
    fun setUp() = runBlocking { reset(container()) }

    @After
    fun tearDown() = runBlocking { reset(container()) }

    private fun container(): AppContainer = AppContainer(context)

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
    }

    @Test
    fun `导出文档清库后再导入课程待办学期分类全部恢复`() = runBlocking {
        val c = container()

        // ---- 源设备的数据 ----
        c.calendarRepository.saveCalendar(
            semester = SemesterEntity(
                name = "2026-2027学年第一学期",
                yearSpan = "2026-2027",
                term = "秋冬",
                startEpochDay = LocalDate.of(2026, 9, 7).toEpochDay(),
                firstMondayEpochDay = LocalDate.of(2026, 9, 7).toEpochDay(),
                // 16 周的学期应当恰好到第 16 周周日（首周一 + 16×7 − 1 天）；
                // 校历格式只存 Begin/End，导入时总周数由日期区间反推，日期与周数必须自洽。
                endEpochDay = LocalDate.of(2026, 9, 7).toEpochDay() + 16L * 7L - 1L,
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
        val courseId = c.courseRepository.saveCourseWithSlots(
            CourseEntity(
                name = "高等数学",
                code = "CS101",
                category = "公共基础",
                teacher = "王教授",
                classroom = "教二-301",
                colorHex = "#93C5FD",
                note = "开卷考试",
            ),
            listOf(
                SlotWithWeeks(
                    slot = CourseSlotEntity(id = 0, courseId = 0, dayOfWeek = 1, startPeriod = 1, endPeriod = 2, classroom = "教二-301"),
                    weeks = setOf(1, 2, 3, 4),
                )
            ),
        )
        c.database.customTaskTypeDao().insert(
            CustomTaskTypeEntity(
                id = "custom-1",
                label = "大作业",
                colorHex = "#112233",
                inkHex = "#FFFFFF",
                sortOrder = 9,
            )
        )
        c.database.taskDao().insertTask(
            TaskEntity(
                courseId = courseId,
                courseName = "高等数学",
                courseCategory = "公共基础",
                courseColorHex = "#93C5FD",
                title = "第 6 周作业",
                description = "第三章习题",
                taskType = "CUSTOM:custom-1",
                dueDateTimestamp = 1_800_000_000_000L,
                dueDateString = "2027-01-15 23:59",
                isCompleted = false,
                priority = "",
                syncUid = "u1",
                updatedAt = 2_000L,
                createdAt = 1_000L,
            )
        )

        // ---- 导出成 WebDAV 文档（本地 / 云端那份 JSON） ----
        val bundle = c.exportService.exportBundle()
        val doc = WebDavDocumentMapper.fromBundle(bundle, savedAt = 3_000L, device = "phone", appVersion = "1.2.1")
        val json = codec.encode(doc)

        // 配置与日程/待办是分开的两块：外部工具只读 data 就能拿到待办与课程
        assertTrue("应含配置块", json.contains("\"config\""))
        assertTrue("应含日程/待办块", json.contains("\"data\""))
        assertTrue("待办标题对外可读", json.contains("\"title\": \"第 6 周作业\""))
        assertTrue("课程名对外可读", json.contains("\"name\": \"高等数学\""))
        assertTrue("课程时段里有 weekday", json.contains("\"weekday\": 1"))
        assertTrue("截止时间是 ISO-8601", json.contains("\"dueAt\": \""))

        // 解码回来仍是同一份内容
        val decoded = codec.decode(json)
        assertEquals(WebDavDocs.contentHash(doc), WebDavDocs.contentHash(decoded))

        // ---- 清库模拟换机 ----
        reset(c)
        assertTrue(c.courseRepository.getAllCoursesOnce().isEmpty())
        assertTrue(c.database.taskDao().getAllTasksOnce().isEmpty())

        // ---- 把文档变回 v4 快照 JSON，走 SNAPSHOT 导入（与 WebDavSyncService 内部同一条路） ----
        val v4 = WebDavDocumentMapper.toScheduleDocumentJson(decoded)
        val preview = c.importService.preview(v4, ImportStrategy.SNAPSHOT)
        assertTrue("导入应能通过校验：$preview", preview is PreviewResult.Ready)
        c.importService.commit(preview as PreviewResult.Ready)

        // ---- 全部恢复 ----
        val restoredCourse = c.courseRepository.getAllCoursesOnce().single()
        assertEquals("高等数学", restoredCourse.name)
        assertEquals("开卷考试", restoredCourse.note)
        val slots = c.courseRepository.getAllSlotsOnce()
        assertEquals(1, slots.size)
        assertEquals(1, slots.single().dayOfWeek)
        assertEquals(setOf(1, 2, 3, 4), c.courseRepository.getWeeksBySlotIdOnce()[slots.single().id])

        val restoredTask = c.database.taskDao().getBySyncUid("u1")
        assertNotNull("待办要恢复", restoredTask)
        assertEquals("第 6 周作业", restoredTask!!.title)
        assertEquals("第三章习题", restoredTask.description)
        assertEquals(1_800_000_000_000L, restoredTask.dueDateTimestamp)
        assertEquals(restoredCourse.id, restoredTask.courseId)

        val semester = c.calendarRepository.semesterOnce()
        assertNotNull("学期（配置）也要恢复：SNAPSHOT 导入必须应用校历", semester)
        // 学期名经校历格式往返后会变成标准写法（年段 + 学期派生的名字），断言语义字段。
        assertEquals("2026-2027", semester!!.yearSpan)
        assertTrue("term 应含秋冬：${semester.term}", semester.term.contains("秋冬"))
        assertEquals(16, semester.totalWeeks)
        assertTrue("作息也要恢复", c.calendarRepository.periodsOnce().isNotEmpty())

        val types = c.database.customTaskTypeDao().getAllOnce()
        assertTrue("自定义分类也要恢复", types.any { it.id == "custom-1" && it.label == "大作业" })
    }
}
