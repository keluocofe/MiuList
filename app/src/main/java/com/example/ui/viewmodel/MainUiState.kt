package com.example.ui.viewmodel

import com.example.data.calendar.AcademicCalendar
import com.example.data.generation.CourseRuleSpec
import com.example.data.local.CourseEntity
import com.example.data.local.CourseSlotEntity
import com.example.data.local.CourseWithSlots
import com.example.data.local.MakeupDayEntity
import com.example.data.local.NoClassDayEntity
import com.example.data.local.SemesterEntity
import com.example.data.local.RecurringRuleEntity
import com.example.data.local.TaskEntity
import com.example.data.model.CategoryRule
import com.example.data.model.CustomTaskType
import com.example.data.model.ExamEntry
import com.example.data.model.ExamKind
import com.example.data.model.TaskType
import com.example.data.model.WallpaperConfig
import com.example.data.source.zju.CoursesTodoDetail
import com.example.data.source.zju.CoursesTodoItem
import com.example.data.source.zju.ZjuFailureKind
import com.example.data.source.weather.AqiStandard
import com.example.data.source.weather.WeatherLocation
import com.example.data.source.weather.WeatherService
import com.example.data.repository.WeatherSourceKind
import com.example.data.sync.SyncFailure
import com.example.data.timetable.PeriodTable
import com.example.data.transfer.ImportPreview
import com.example.data.transfer.ImportReport
import com.example.data.transfer.ImportStrategy
import com.example.data.update.AppUpdateAvailable
import com.example.data.validate.ImportIssue
import com.example.notification.NotificationSettings

// 底部浮岛只有三个入口，标签一律两字：含义交给图标，文案不再抢位置。
// 设置**不在这个枚举的浮岛里**：它由顶栏展开出来的抽屉进入，
// 枚举值本身保留——抽屉点「设置」仍然要把 currentTab 切到这一项。
enum class NavigationTab(val title: String) {
    DASHBOARD("总览"),
    SCHEDULE("课表"),
    CHECKLIST("清单"),
    SETTINGS("设置")
}

// 「按类别」整条去掉了：课程类别本身已经是卡片上的一个标签，再做一遍分组等于把同一条
// 信息说两遍，而且分组标题里只有类别名，扫不出任何新东西。
//
// 待办这一轴统一叫「分类」（设置页的「待办分类管理」、清单页的「全部分类」
// 都是它）；「类型」是同一件东西的另一个叫法，App 里两套叫法混着出现，
// 用户会以为是两种不同的东西。
enum class TaskGroupingMode(val label: String) {
    BY_URGENCY("按截止"),
    BY_COURSE("按课程"),
    BY_TYPE("按分类"),
    // 从「按优先级」改名而来：优先级从三档收成了星标两态之后，
    // 「高/中/低优先级」这个组头名已经指代不了任何东西。
    // 这只是内存态的 UI 选择，没有落库，所以改名不需要迁移。
    BY_STAR("按星标")
}

enum class ScheduleViewMode(val label: String) {
    WEEK_GRID("周课表"),
    DAY_TIMELINE("列表")
}

enum class TaskStatusFilter(val label: String) {
    PENDING("待完成"),
    COMPLETED("已完成")
}

/**
 * 一次「勾成已完成」的信号：哪一条、什么时候。
 *
 * 带时间戳是因为观察者可能晚到：勾选发生在总览页时清单页并不在组合里，
 * 等用户切回来，这批信号已经过期，不该再演一遍离场。
 */
data class PendingCompletion(
    val taskId: Long,
    val atMillis: Long = System.currentTimeMillis()
)

/**
 * 浙大校历里的一个**学年学期**（秋冬 / 春夏，16 周）。
 *
 * [term] 是教务网查询用的那一半（秋冬 → 0 秋，春夏 → 4 春），
 * [season] 只影响显示：有它就写「2026-2027学年 秋冬学期」，
 * 短学期那类独立段没有季节，退回写半学期自己的名字。
 */
data class ZjuTermOption(val year: String, val term: Int, val season: String? = null) {
    val label: String
        get() = if (season != null) "${year}学年 $season 学期" else "$year ${ZjuTermLabels.of(term)}"

    val key: String get() = "$year:$term"
}

private object ZjuTermLabels {
    private val LABELS = listOf("秋学期", "冬学期", "短学期A", "小学期", "春学期", "夏学期", "短学期B")
    fun of(term: Int): String = LABELS.getOrElse(term) { "未知学期" }
}

/**
 * 待办编辑弹层要编辑什么。
 *
 * 「详情弹层」与「编辑弹窗」合成一层之后，打开弹层就等于进入编辑，
 * 所以这个类型要同时表达两种入口：**新建**一条（[task] 为 null），
 * 或者**编辑**已有的一条。
 *
 * 存 [task] 的**快照**而不是 id：弹层里那份草稿（标题、备注、分类…）
 * 就是从这条待办读出来初始化的，用 id 反而要再查一次库、多一份可能对不上的副本。
 */
data class TaskEditorTarget(
    /**
     * 要编辑的待办。
     *
     * null = 空白新建；**id == 0 的实体 = 带预填的新建草稿**
     * （例如从学在浙大搬一条作业过来：名称、截止、备注、关联课程都先填好，
     * 用户在弹层里过一眼、改一改再存）。
     */
    val task: TaskEntity?,
    /** 新建时预选的课程（从课程详情弹层「给这门课加待办」进来时带上）。 */
    val preselectedCourseId: Long? = null,
    /**
     * 这条待办挂的循环规则。null = 不是循环待办。
     *
     * 异步读：打开弹层时先给 null，读到之后补上。用户在那之前就点了「循环」按钮
     * 也不会丢东西 —— 面板里给的默认值照样能存成一条新规则。
     */
    val recurringRule: RecurringRuleEntity? = null,
    /**
     * 这条待办是从哪条学在浙大作业搬过来的（作业 id）。
     *
     * 存好之后记一笔「这条已经加过了」，弹层里的按钮就变成「已添加」——
     * 免得用户回学在浙大那边再点一次、加出两条一模一样的。
     */
    val sourceCoursesTodoId: String? = null
)

data class MainUiState(
    val currentTab: NavigationTab = NavigationTab.DASHBOARD,
    val currentWeek: Int = 6,
    /** 周课表当前浏览的周次。currentWeek 是「今天第几周」，这个是「在看第几周」。 */
    val selectedWeek: Int = 6,
    val courses: List<CourseEntity> = emptyList(),
    val courseSlots: List<CourseSlotEntity> = emptyList(),
    /** 时段 id → 开课周次。缺 key = 每周。 */
    val slotWeeks: Map<Long, Set<Int>> = emptyMap(),
    val coursesWithSlots: List<CourseWithSlots> = emptyList(),
    /**
     * 考试。**独立于课程**的一份数据（单独一张表、单独一次同步），
     * 但读出来时已经挂好了对应课程（见 `ExamRepository.getExamEntries`）：
     * [com.example.data.model.ExamEntry.courseId] 为 null 表示没对上，
     * 这时考试照常显示，只是没有课程颜色可继承、也不能点进课程详情。
     *
     * 按时间升序；日期未知的排在最后（教务网先公布考试周、后公布具体日期）。
     */
    val exams: List<ExamEntry> = emptyList(),
    val tasks: List<TaskEntity> = emptyList(),
    /**
     * 用户自己新建的待办类型（内置的三个在 [com.example.data.model.TaskType] 枚举里）。
     *
     * 类型变成「枚举 + 数据」之后，界面上的类型 chip 就不能再枚举出来了，
     * 必须由这里和枚举合并而成（`TaskTypes.options`）。
     */
    val customTaskTypes: List<CustomTaskType> = emptyList(),
    val categoryRules: List<CategoryRule> = emptyList(),
    /**
     * 课程 × 类型的生成规则（课程级，优先级高于 [categoryRules]）。
     * 缺 key = 用户没配过这一格，生成时回落到类别默认 / 内置默认。
     */
    val taskRules: Map<Long, Map<TaskType, CourseRuleSpec>> = emptyMap(),
    val isLoading: Boolean = false,

    // 校历
    val semester: SemesterEntity? = null,
    val periodTable: PeriodTable = PeriodTable.DEFAULT,
    val calendar: AcademicCalendar = AcademicCalendar.EMPTY,
    val totalWeeks: Int = 25,
    /**
     * 停课 / 补课必须是完整列表而不是计数：校历弹层要能把已存的条目列出来编辑。
     * 只传 count 的话弹层里永远是空的，用户改一次校历就会看不见自己存的停课。
     */
    val noClassDays: List<NoClassDayEntity> = emptyList(),
    val makeupDays: List<MakeupDayEntity> = emptyList(),
    val noClassDayCount: Int = 0,
    val makeupDayCount: Int = 0,

    /**
     * 官方校历，**只读**，仅供校历弹层单独显示。
     *
     * 与上面那份 [semester] / [noClassDays] / [makeupDays] 是两件事：
     * 那是用户自己的（可能改过、可能不是浙大），这是官方的（谁都没改过）。
     * 弹层里分两块摆，不混。
     *
     * 它自己带着 [com.example.data.source.zju.ZjuPresetSemester.origin]，
     * 界面上把来源显示出来 —— 用户凭什么相信这一块，唯一的依据就是这个。
     */
    val zjuPreset: com.example.data.source.zju.ZjuPresetSemester? = null,
    val isZjuPresetLoading: Boolean = false,

    /**
     * 这份官方配置里**所有**的学年学期，供弹层顶部切换。
     *
     * 加新学期之后用户要有个办法把它切过去 —— 只按当前学期自动选一的话，
     * 新加的那一期永远不会被摆出来，看着像「检查更新没生效」。
     */
    val zjuAvailableTerms: List<com.example.data.codec.AcademicTerm> = emptyList(),

    /** 「检查更新」在跑。与结果必须落在**同一次 update** 里（见 MainViewModel）。 */
    val isCheckingCalendarUpdate: Boolean = false,
    /**
     * 刚从远程拉到、**还没应用**的新版官方校历。
     *
     * 非 null 时弹层顶部出现「发现新版」+「查看差异」。
     * 它与 [zjuPreset] 分开存：拉到新版只更新缓存，**不碰用户正在用的校历**。
     */
    val pendingPreset: com.example.data.source.zju.ZjuPresetSemester? = null,
    /** 应用 [pendingPreset] 会造成的差异。null = 没在预览。 */
    val calendarDiff: com.example.data.calendar.CalendarDiff? = null,
    val isCalendarDiffOpen: Boolean = false,

    // Filter & Presentation options
    val searchQuery: String = "",
    /**
     * 类型筛选：null = 不按类型筛，`""` = 只看未分类（`TASK_TYPE_NONE`）。
     *
     * 用 key 而不是 [TaskType]：内置之外的类型存在数据库里，枚举表达不了，
     * 存枚举就等于把自定义类型永远关在筛选之外。
     */
    val selectedTaskTypeKey: String? = null,
    val groupingMode: TaskGroupingMode = TaskGroupingMode.BY_COURSE,
    /**
     * 默认落在「待完成」。
     *
     * 去掉「全部」入口；「已完成」「待完成」同时选中语义等同「全部」。
     */
    val statusFilters: Set<TaskStatusFilter> = setOf(TaskStatusFilter.PENDING),
    /**
     * 「刚被勾成已完成」的信号队列，只给清单页演离场动画用。
     *
     * 两条路都会记一笔：直接点圈、确认弹窗点「完成」。它们最后都落到同一个
     * `applyToggleTaskComplete`，所以信号记在那一层，而不是某个入口的回调里。
     * 队列而不是单个值：连勾两条时前一条不该被后一条顶掉。
     */
    val pendingCompletions: List<PendingCompletion> = emptyList(),
    val scheduleViewMode: ScheduleViewMode = ScheduleViewMode.WEEK_GRID,

    // Dialog & Sheet states
    /**
     * 待办编辑弹层：卡片上点一下待办进来的就是它，**弹层本身就是编辑面**。
     *
     * 原来是「详情弹层（只读）+ 编辑弹窗（表单）」两层，现在合成一层，
     * 所以这里只有一个目标：编辑哪一条（或者新建一条）。
     */
    val taskEditor: TaskEditorTarget? = null,
    /** 「新建待办类型」弹层。清单页的类型 chip 行和编辑待办弹层都能打开它。 */
    val isNewTaskTypeDialogOpen: Boolean = false,
    /** 删除自定义类型前的二次确认对象；null = 没在确认。 */
    val deletingTaskType: CustomTaskType? = null,

    val isAddCourseDialogOpen: Boolean = false,
    val editingCourseWithSlots: CourseWithSlots? = null,

    /**
     * 课程分类弹层（给所有课程逐门定类别）。
     *
     * 与 [isAddCourseDialogOpen] 分开：**「改类别」不必打开整张课程编辑表单**，
     * 那一屏里还有教师、教室、主题色、时段、周次 —— 为一件轻活开一张重表单。
     */
    val isCourseCategoryDialogOpen: Boolean = false,

    val inspectingCourse: CourseWithSlots? = null, // for detailed course + slots + linked tasks sheet

    /**
     * 正在编辑的考试。
     *
     * 非 null 时弹层打开。考试**可以本地编辑**（考场 / 座位 / 时刻），
     * 但教务网同步会整表覆盖回去 —— 所以它是临时补丁，不是对学校数据的修改。
     */
    val editingExam: ExamEntry? = null,

    /**
     * 删除课程前的二次确认对象；null = 没在确认。
     *
     * 删课是不可逆的，而入口有两处（课程详情弹层、更多抽屉的课程行），两处都得先落到这里，
     * 所以把「正在确认哪门课」放进状态，而不是让两处各自记一个局部 flag。
     */
    val deletingCourse: CourseWithSlots? = null,
    val candidateTasksForPreview: List<TaskEntity> = emptyList(),
    val isQuickGenerateDialogOpen: Boolean = false,
    /**
     * 预览弹层里那批候选待办**实际属于第几周**（课后作业与实验报告的范围）。
     *
     * 不能拿 [selectedWeek] 顶替：生成永远落在真今天所在的周，而浏览周次可以随便翻，
     * 两者在弹层打开的那一瞬间就可能不同步。按点击那一刻解析出来的周存下来，
     * 弹层文案和生成结果才必然说同一件事。
     */
    val quickGenerateWeek: Int? = null,

    /**
     * 这批候选里**预习**覆盖到第几周（作业与实验报告只看 [quickGenerateWeek] 那一周）。
     *
     * 单独存是因为两类待办的视野不同（预习看到下周结束，作业只看本周），
     * 弹层要如实说明这一点，用户才知道为什么列表里会出现下一周的课。
     * 等于 [quickGenerateWeek] 表示预习没有跨周（今天是学期最后一周）。
     */
    val quickGeneratePreStudyLastWeek: Int? = null,

    val isCategoryRulesDialogOpen: Boolean = false,
    /** 课程 × 类型的生成规则弹层。 */
    val isTaskRulesDialogOpen: Boolean = false,
    val isWeekPickerDialogOpen: Boolean = false,

    // 数据导入 / 导出（整机快照）
    val isTransferDialogOpen: Boolean = false,

    /**
     * 「添加课程表」弹层（更多抽屉 → 添加课程表）。
     *
     * 与 [isTransferDialogOpen] 分开：那个管的是整机备份的搬运，这个是
     * 「从一张课表截图里认出一学期的课」。两者共用下面那组
     * importPreview / importReport 状态，但同一时刻只会有其中一个弹层开着。
     */
    val isAddTimetableDialogOpen: Boolean = false,
    /**
     * 「添加到桌面」弹层。
     *
     * 存在的理由是**桌面面板不可靠**：HyperOS / MIUI 的小组件面板会筛掉第三方
     * 应用，走应用内 `requestPinAppWidget` 才能把小组件钉上去。
     * 它不需要任何数据，只是一个入口开关。
     */
    val isWidgetPinDialogOpen: Boolean = false,
    /** 上一次识别的过程摘要（页数 / 文本块 / 课程数），给用户看一眼「它到底读到了什么」。 */
    val timetableRecognitionNote: String? = null,
    /**
     * 默认整机同步。这条接口现在的定位就是「把本机状态搬到另一台设备」，
     * 课表之外的待办、自定义分类、生成规则只有这一条路能带走；
     * 默认选别的等于让用户每次导入都要先想一遍「我这次到底想不想同步待办」。
     */
    val importStrategy: ImportStrategy = ImportStrategy.SNAPSHOT,

    // 待办分类管理
    val isTaskCategoryManageDialogOpen: Boolean = false,

    // 自定义壁纸
    val wallpaperConfig: WallpaperConfig = WallpaperConfig(),
    val isWallpaperDialogOpen: Boolean = false,

    // 上手引导
    /**
     * 引导是否打开。
     *
     * 三条来路：**空态自动触发**（本地一门课都没有、且用户还没看过）、
     * **设置页的入口**（不受「看过」标记限制，想重看随时能看）、
     * 以及**从目标那边接回来**（用户点「去看看」去配置某个功能，
     * 那个功能做完关掉之后，引导自己回到刚才那一步）。
     */
    val isOnboardingGuideOpen: Boolean = false,

    /**
     * 引导当前停在**哪一步**。
     *
     * 记的是**目标**而不是序号：引导的步骤数会随「一键生成待办」这个开关变
     * （关着时四步、开着时六步），序号在两套清单里指的不是同一步。
     *
     * 放在 state 里而不是引导组件的局部变量：组件可能被整体重建（配置变化、
     * 进程恢复），而「用户读到第几步」是这次引导的进度，不该在重建后从头再来。
     */
    val onboardingTarget: GuideTarget = GuideTarget.ZJU_SYNC,

    /**
     * 「一键生成待办」开没开。
     *
     * **默认关闭**：有些人更想要一个轻量的清单 —— 手动加待办，不碰任何规则。
     * 关着时顶栏不摆 ✨，引导也不推他去配类别与规则。
     *
     * 它是一个**偏好**（落在 SharedPreferences 里），不是数据库派生的字段，
     * 所以它不进 combine 那条流，只跟着 [_uiState] 走 —— 见
     * `QuickGeneratePreference`。
     */
    val isQuickGenerateEnabled: Boolean = false,

    /**
     * 「完成待办前要不要先确认」开没开。
     *
     * **默认开启**：勾掉一条待办是**不可见地丢掉了它** —— 它从清单里消失，
     * 而「刚才那条是不是真的做完了」只有用户自己能回答。
     * 一次多问一句，换来手滑勾掉不再发生。
     *
     * 它是一个**偏好**（落在 SharedPreferences 里），不是数据库派生的字段，
     * 所以它不进 combine 那条流，只跟着 [_uiState] 走 —— 见
     * `TaskCompleteConfirmPreference`。
     */
    val isTaskCompleteConfirmEnabled: Boolean = true,

    /**
     * 本地提醒的偏好。
     *
     * 存在 UI state 里只为了让设置弹层与开关即时反映；真相仍在
     * `NotificationSettingsRepository`（SharedPreferences）。
     */
    val notificationSettings: NotificationSettings = NotificationSettings(),
    /** 设置页的「通知提醒」弹层。 */
    val isNotificationSettingsDialogOpen: Boolean = false,

    /**
     * 设置页的「WebDAV 同步」弹层。
     *
     * 不并进 [com.example.ui.viewmodel.WebDavViewModel] 的原因和别的弹层一样：
     * 开关状态在**这一层**统一管，弹层里的业务状态（同步进度、上次错误）才归
     * 那个 ViewModel —— 混在一起的话，主界面重组会牵连一张正在同步的弹层。
     */
    val isWebDavDialogOpen: Boolean = false,

    /**
     * 「去总览看今日课程」的一次性请求。每次从上课/考试通知进来就换一个新值，
     * 总览页据此滚到今日课程那一段。
     *
     * 用递增令牌而不是 Boolean：同一个 Boolean 连续两次置 true 不会触发重组，
     * 用户第二次点通知时会表现成「没反应」。
     */
    val dashboardFocusRequest: Long = 0L,

    /**
     * 待办通知点进来时要定位的那条待办，以及这一次定位的令牌。
     *
     * 同样用令牌而不是只存 id：同一条待办可能被提醒两次（改了截止时间），
     * 第二次点通知时 id 没变，只靠 id 不会重新滚动/高亮。
     */
    val highlightedTaskId: Long? = null,
    val taskHighlightRequest: Long = 0L,

    /**
     * 正在等用户确认的那条待办。null = 没在确认。
     *
     * 放在 state 里而不是让每个界面各记一个局部 flag：勾选入口有三个
     * （总览 / 清单 / 课程详情弹层），各记各的就会出现「总览问一句、清单不问」。
     */
    val confirmingTaskComplete: TaskEntity? = null,

    /**
     * 正在检查 App 有没有新版本。
     *
     * **只在用户点了「检查更新」之后才为 true**：检查是手动动作，
     * 不是打开 App 就自动跑的事。
     */
    val isCheckingAppUpdate: Boolean = false,

    /**
     * 发现了新版本，等用户决定要不要去看发布页。null = 没发现。
     *
     * 放在 state 里：这个提示可能出现在任何一页上（检查是在设置页点的，
     * 但用户可能已经翻到别处），让每个界面各记一个局部 flag 就会漏。
     */
    val appUpdateAvailable: AppUpdateAvailable? = null,

    /**
     * 引导被送去某个功能了，正在等那个功能做完。
     *
     * 「去看看」不是关闭，是**暂停**：用户去配置壁纸，关掉壁纸弹层之后
     * 引导要自己接回来 —— 他还欠着几页没看。null = 没在等。
     *
     * 判据与接回规则见 [resumeOnboardingIfTargetDone]。
     */
    val onboardingAwaitingTarget: GuideTarget? = null,

    /**
     * 引导刚从目标那边接回来。
     *
     * 只在「接回来」这一瞬间为真，用来给面板加一句「刚带你看过这一项」——
     * 否则用户看到的是和离开前一模一样的第 N 步，会以为引导没动过。
     */
    val onboardingResumed: Boolean = false,

    // 浙大同步（账号 / 学期下拉 / 取课表）与文件导入导出各自的状态
    val isZjuImportRunning: Boolean = false,
    /** 学期的下拉选项，来自 zju-ical 的公共校历配置。 */
    val zjuTermOptions: List<ZjuTermOption> = emptyList(),
    /** 非敏感的错误提示。密码**不进 state**，只留在弹层的 remember 里。 */
    val zjuError: String? = null,
    val importPreview: ImportPreview? = null,
    val importIssues: List<ImportIssue> = emptyList(),
    val importError: String? = null,
    val isImporting: Boolean = false,
    val importReport: ImportReport? = null,

    /** 校历 OCR 识别出的草稿；确认前只填进弹层表单，不写库。null = 还没识别。 */
    val calendarOcrDraft: com.example.data.source.local.CalendarOcrResult? = null,
    val isCalendarImporting: Boolean = false,
    val calendarImportError: String? = null,

    // 学期校历设置
    val isAcademicCalendarDialogOpen: Boolean = false,

    // 云端同步与账号状态
    val isSyncing: Boolean = false,
    val lastSyncTimestamp: Long? = null,

    /**
     * 当前要展示的同步失败详情。
     *
     * 与 [userMessage] 的分工：Snackbar 一闪就没、还会被弹层盖住，
     * 而用户面对「同步没成功」需要的是**能停下来照着做**的提示，
     * 所以失败详情走弹层里那张卡，Snackbar 只带一句摘要。
     */
    val syncFailure: SyncFailure? = null,

    /** 上一次尝试（不论成败）的时间，用来如实表述同步历史。 */
    val lastSyncAttemptTime: Long? = null,

    /** 上一次失败的类别。成功过一次之后为 null。 */
    val lastSyncFailureKind: ZjuFailureKind? = null,

    val boundStudentId: String? = null,
    val isRememberCredentials: Boolean = false,
    val isCloudAccountDialogOpen: Boolean = false,

    /**
     * 总览页当天那块天气。
     *
     * 默认 [WeatherState.Loading] 而不是 null：「还没读到」和「压根没这个功能」
     * 是两件事，共用一个可空字段的话，界面上分不出该显示骨架还是该显示「未配置」。
     */
    val weather: WeatherService.WeatherState = WeatherService.WeatherState.Loading,

    /**
     * 天气块最后一行显示哪套 AQI。
     *
     * **默认国标**：国内用户比较的是国内天气 App / 国控站。美国口径是
     * Open-Meteo 原生的 `us_aqi`，与国标不是同一个数（见 [AqiStandard]）。
     *
     * 它是偏好（SharedPreferences），不是数据库派生字段；设置页拨动后
     * 只改这里，天气本身不用重新联网 —— 两个数都已经在 weather.json 里。
     */
    val aqiStandard: AqiStandard = AqiStandard.CN,

    /** 当前选用的天气源。偏好落在 [com.example.data.repository.WeatherPreference]。 */
    val weatherSourceKind: WeatherSourceKind = WeatherSourceKind.DEFAULT,

    /** 当前所选城市（名字 + 坐标成对）。 */
    val weatherLocation: WeatherLocation = WeatherLocation.DEFAULT,

    /** 「天气」设置弹层是否打开。 */
    val isWeatherDialogOpen: Boolean = false,

    // 学在浙大 (courses.zju.edu.cn) 待办事项
    val coursesTodoList: List<CoursesTodoItem> = emptyList(),
    val isCoursesTodoLoading: Boolean = false,
    val coursesTodoLastUpdated: Long = 0L,
    val coursesTodoError: String? = null,
    val isQuickZjuLoginDialogOpen: Boolean = false,

    /**
     * 「学在浙大」配置弹层是否打开（抽屉里那一行合并入口）。
     *
     * 弹层内同时管：账号绑定入口、是否抑制登录提示、总览是否显示学在浙大卡片。
     */
    val isZjuConfigDialogOpen: Boolean = false,

    // ------------------------------------------------------------ 学在绍大（校内校历网页导入）

    /** 「学在绍大」弹层是否打开（抽屉里那一行入口）。 */
    val isUsxDialogOpen: Boolean = false,
    /** 用户在「学在绍大」里填的校历链接，默认预置绍兴大学校历页。 */
    val usxUrl: String = com.example.data.source.usx.UsxCalendarSource.DEFAULT_CALENDAR_URL,
    /** 正在读取校历网页。 */
    val isUsxLoading: Boolean = false,
    /** 读取校历网页失败的原因；null = 没出错。 */
    val usxError: String? = null,
    /** 从网页解析出的校历（两个学期 + 作息）；null = 还没成功读过。 */
    val usxCalendar: com.example.data.source.usx.UsxCalendar? = null,

    /**
     * 未绑定凭据时，是否不再主动弹出快速登录提示。来自 [com.example.data.repository.ZjuPreference]。
     */
    val isQuickLoginPromptSuppressed: Boolean = false,

    /** 总览主卡背面的学在浙大待办卡片是否显示。来自 [com.example.data.repository.ZjuPreference]。 */
    val isCoursesTodoDashboardVisible: Boolean = true,

    /**
     * 正在看详情的那条学在浙大待办。null = 详情弹层没开。
     *
     * 存**快照**而不是 id：弹层里要显示的标题、课程、截止时间都在这条上，
     * 拿 id 反而要再查一次列表、多一份可能对不上的副本。
     */
    val inspectingCoursesTodo: CoursesTodoItem? = null,
    /** 已经拉下来的详情（说明 + 附件）。null = 还没拉到。 */
    val coursesTodoDetail: CoursesTodoDetail? = null,
    /** 详情正在拉。 */
    val isCoursesTodoDetailLoading: Boolean = false,
    /** 详情拉取失败的提示。null = 没有错误。 */
    val coursesTodoDetailError: String? = null,
    /**
     * 已经加进 MiuList 的学在浙大待办 id。
     *
     * 用来挡住「同一条作业加两遍」：弹层里的按钮会变成「已添加」。
     * 只在本次运行内有效 —— 重启之后允许再加一次，因为用户可能确实想再记一条。
     */
    val coursesTodoAddedIds: Set<String> = emptySet(),

    val userMessage: String? = null
) {
    /** 是否已保存凭据（用于判断卡片背面是否显示未绑定提示） */
    val hasZjuCredentials: Boolean
        get() = !boundStudentId.isNullOrBlank() && isRememberCredentials
}