package com.example.ui.viewmodel

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.calendar.CalendarDiffCalculator
import com.example.data.calendar.CalendarOrigin
import com.example.data.calendar.CalendarSnapshot
import com.example.data.calendar.EpochDays
import com.example.data.calendar.ScheduleResolver
import com.example.data.codec.AcademicTerm
import com.example.data.di.AppContainer
import com.example.data.generation.CourseRuleSpec
import com.example.data.generation.WeekScope
import com.example.data.generation.WeekTaskGenerationEngine
import com.example.data.local.CourseEntity
import com.example.data.local.CourseSlotEntity
import com.example.data.local.CourseWithSlots
import com.example.data.local.MakeupDayEntity
import com.example.data.local.NoClassDayEntity
import com.example.data.local.SemesterEntity
import com.example.data.calendar.AppZone
import com.example.data.local.RecurringRuleEntity
import com.example.data.recurring.RecurringTaskPlanner
import com.example.data.local.TaskEntity
import com.example.data.model.CategoryRule
import com.example.data.model.CustomTaskType
import com.example.data.model.ExamEntry
import com.example.data.model.SlotWithWeeks
import com.example.data.model.TaskStar
import com.example.data.model.TaskType
import com.example.data.repository.AcademicCalendarRepository
import com.example.data.source.zju.CalendarUpdateService
import com.example.data.source.zju.CoursesTodoDetail
import com.example.data.source.zju.CoursesTodoItem
import com.example.data.source.zju.ZjuException
import com.example.data.source.zju.ZjuFailureKind
import com.example.data.source.zju.ZjuImportService
import com.example.data.source.zju.buildCoursesTodoDraft
import com.example.data.source.weather.AqiStandard
import com.example.data.source.weather.WeatherLocation
import com.example.data.source.weather.WeatherService
import com.example.data.repository.WeatherSourceKind
import com.example.data.sync.SyncFailure
import com.example.data.sync.SyncResult
import com.example.data.transfer.CourseCategoryConflictException
import com.example.data.transfer.ImportReport
import com.example.data.transfer.ImportStrategy
import com.example.data.transfer.PreviewResult
import com.example.data.update.AppUpdateAvailable
import com.example.data.update.AppUpdateChecker
import com.example.widget.WidgetRefresher
import com.example.notification.NotificationNavigation
import com.example.notification.NotificationSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainViewModel(
    private val container: AppContainer
) : ViewModel() {

    private val _uiState = MutableStateFlow(MainUiState())

    private val courseRepo = container.courseRepository
    private val taskRepo = container.taskRepository
    private val settingsRepo = container.settingsRepository
    private val calendarRepo = container.calendarRepository
    private val taskTypeRepo = container.taskTypeRepository
    private val examRepo = container.examRepository
    private val zjuImportService = container.zjuImportService
    private val calendarUpdates = container.calendarUpdateService
    private val secureStorage = container.secureAccountStorage
    private val syncManager = container.syncManager
    private val weatherService: WeatherService
        get() = currentWeatherService
    private var currentWeatherService: WeatherService = container.weatherService
    private val weatherPref = container.weatherPreference
    private val wallpaperRepo = container.wallpaperRepository
    private val onboardingRepo = container.onboardingRepository
    private val quickGeneratePref = container.quickGeneratePreference
    private val taskCompleteConfirmPref = container.taskCompleteConfirmPreference
    private val aqiStandardPref = container.aqiStandardPreference
    private val zjuPref = container.zjuPreference
    private val notificationSettingsRepo = container.notificationSettingsRepository
    private val notificationScheduler = container.notificationScheduler
    private val appUpdateChecker = container.appUpdateChecker
    private val zjuCoursesClient = container.zjuCoursesClient
    private val coursesTodoCache = container.coursesTodoCache

    /** 写库之后主动刷新已挂载的桌面小组件；本机没挂组件时刷新器直接跳过。 */
    private fun refreshWidgets() = WidgetRefresher.refreshAll(container.appContext)

    private data class RepoState(
        val coursesWithSlots: List<CourseWithSlots>,
        val slots: List<CourseSlotEntity>,
        val slotWeeks: Map<Long, Set<Int>>,
        val tasks: List<TaskEntity>,
        val rules: List<CategoryRule>,
        val taskRules: Map<Long, Map<TaskType, CourseRuleSpec>>,
        val calendar: AcademicCalendarRepository.CalendarState,
        val semester: SemesterEntity?,
        val noClassDays: List<NoClassDayEntity>,
        val makeupDays: List<MakeupDayEntity>,
        val selectedWeek: Int
    )

    private val calendarFlow = calendarRepo.calendarState

    // 分两级 combine：Kotlin 的 combine 超过 5 路就走 vararg + Any? 强转，
    // 那样丢掉了类型安全，编译期也帮不上忙。
    private val scheduleData = combine(
        courseRepo.getAllCoursesWithSlots(),
        courseRepo.getAllSlots(),
        courseRepo.getWeeksBySlotId()
    ) { cws, slots, weeks ->
        Triple(cws, slots, weeks)
    }

    private val calendarData = combine(
        calendarFlow,
        calendarRepo.semester,
        calendarRepo.noClassDays,
        calendarRepo.makeupDays
    ) { calState, semester, noClass, makeup ->
        CalendarData(calState, semester, noClass, makeup)
    }

    private data class CalendarData(
        val calendar: AcademicCalendarRepository.CalendarState,
        val semester: SemesterEntity?,
        val noClassDays: List<NoClassDayEntity>,
        val makeupDays: List<MakeupDayEntity>
    )

    /**
     * 两路规则流先合成一路。
     *
     * `kotlinx.coroutines.flow.combine` 只有 2..5 路的具体重载，第 6 路就退化成
     * vararg + `Any?` 强转，类型安全当场失效、编译期也不再报错。所以宁可在这里
     * 先折一层，也不把规则流和别的流硬凑进同一个 6 路 combine。
     */
private val ruleFlow = combine(
        settingsRepo.categoryRules,
        settingsRepo.taskRules
    ) { rules, taskRules -> rules to taskRules }

    private val repoFlow = combine(
        scheduleData,
        taskRepo.getAllTasks(),
        ruleFlow,
        calendarData,
        settingsRepo.selectedWeek
    ) { schedule, tasks, rulePair, calendar, selectedWeek ->
        RepoState(
            coursesWithSlots = schedule.first,
            slots = schedule.second,
            slotWeeks = schedule.third,
            tasks = tasks,
            rules = rulePair.first,
            taskRules = rulePair.second,
            calendar = calendar.calendar,
            semester = calendar.semester,
            noClassDays = calendar.noClassDays,
            makeupDays = calendar.makeupDays,
            selectedWeek = selectedWeek
        )
    }

    /**
     * 自定义类型单独一路，不塞进 [repoFlow]。
     *
     * repoFlow 已经是 5 路 combine 的上限，再加第 6 路会退化成 vararg + `Any?`
     * 强转（和上面 ruleFlow 那段注释是同一条理由）。自定义类型又是新建/删除都要
     * 立刻反映到界面上的东西，用独立一路喂给 uiState 更直接。
     *
     * 考试同样单独一路：它是**独立于课表**的一份数据，
     * 混进课表那条流会让「课表变了」和「考试变了」变成同一件事。
     */
    val uiState: StateFlow<MainUiState> = combine(
        _uiState,
        repoFlow,
        taskTypeRepo.observeAll(),
        examRepo.getExamEntries()
    ) { currentUi, repo, customTaskTypes, exams ->
        val resolver = ScheduleResolver(repo.calendar.calendar)
        val today = EpochDays.today()
        val derivedWeek = resolver.currentWeek(today)
        currentUi.copy(
            courses = repo.coursesWithSlots.map { it.course },
            coursesWithSlots = repo.coursesWithSlots,
            courseSlots = repo.slots,
            slotWeeks = repo.slotWeeks,
            tasks = repo.tasks,
            exams = exams,
            customTaskTypes = customTaskTypes,
            categoryRules = repo.rules,
            taskRules = repo.taskRules,
            currentWeek = derivedWeek,
            // selectedWeek 是「在看第几周」，从未设置过时跟随今天
            selectedWeek = if (repo.selectedWeek > 0) repo.selectedWeek else derivedWeek,
            semester = repo.semester,
            periodTable = repo.calendar.periodTable,
            calendar = repo.calendar.calendar,
            totalWeeks = repo.calendar.calendar.totalWeeks,
            noClassDays = repo.noClassDays,
            makeupDays = repo.makeupDays,
            noClassDayCount = repo.noClassDays.size,
            makeupDayCount = repo.makeupDays.size
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = MainUiState(isLoading = true)
    )

    init {
        viewModelScope.launch { loadWeather() }

        // 「一键生成待办」：**已经决定过**的值同步读出来。
        //
        // SharedPreferences 是同步的，所以第一帧就知道顶栏那颗 ✨ 该不该摆 ——
        // 不能等一个协程查完库才决定，否则老用户会看到按钮先在、又不在。
        // 还没决定过的（升级上来的老用户）留到下面那个协程里一次性判定。
        _uiState.update { it.copy(isQuickGenerateEnabled = quickGeneratePref.isEnabled) }

        // 「完成待办前要不要确认」：同样是 SharedPreferences，第一帧同步读出来。
        //
        // 这一条尤其不能等：它是**点圆圈那一刻**要不要弹窗的依据，
        // 等一个协程查完再决定，用户点下去的那一瞬间会看到「弹了、又没弹」。
        _uiState.update {
            it.copy(isTaskCompleteConfirmEnabled = taskCompleteConfirmPref.isEnabled)
        }

        // 天气块用哪套 AQI：同步读出来，第一帧就是用户选的那套，
        // 否则会先闪一下国标再跳成美国。
        _uiState.update { it.copy(aqiStandard = aqiStandardPref.standard) }

        // 天气源与城市：同样同步读，第一帧就是用户上次选的。
        _uiState.update {
            it.copy(
                weatherSourceKind = weatherPref.sourceKind,
                weatherLocation = weatherPref.location
            )
        }

        // 学在浙大偏好：同样 SharedPreferences 同步读，第一帧就是用户选过的值。
        _uiState.update {
            it.copy(
                isQuickLoginPromptSuppressed = zjuPref.suppressLoginPrompt,
                isCoursesTodoDashboardVisible = zjuPref.showDashboardCard
            )
        }

        // 本地提醒的偏好：同步读出来，设置弹层第一帧就是真实值。
        _uiState.update { it.copy(notificationSettings = notificationSettingsRepo.read()) }

        // 数据一变就重排三只本地闹钟（勾待办、改课、改校历、同步、导入都会走到）。
        //
        // 合并的是「课表 / 待办 / 考试 / 校历」这几路真正的**排期输入**，
        // 而不是整个 uiState —— 切页、开弹层、输入搜索词也都会改 uiState，
        // 拿它当触发器会让每敲一个字都去读一遍库、重排一遍闹钟。
        viewModelScope.launch {
            observeReminderInputs()
        }

        // 瞬间加载学在浙大待办的本地只读缓存（离线优先，零延迟呈现）
        val (cachedTodos, cachedTime) = coursesTodoCache.load()
        _uiState.update {
            it.copy(
                coursesTodoList = cachedTodos,
                coursesTodoLastUpdated = cachedTime
            )
        }

        // 每次打开软件自动刷新学在浙大待办（若已保存凭据）
        if (secureStorage.hasSavedCredentials()) {
            viewModelScope.launch {
                refreshCoursesTodos(silent = true)
            }
        }

        viewModelScope.launch {
            wallpaperRepo.wallpaperConfig.collect { config ->
                _uiState.update { it.copy(wallpaperConfig = config) }
            }
        }

        viewModelScope.launch {
            settingsRepo.ensureDefaultRules(AppContainer.DEFAULT_CATEGORY_RULES)
            // 全新安装时作息表是空的（迁移只给升级用户写），不补的话课表栅格会是空白
            calendarRepo.ensureDefaultPeriods()
            // 清理历史残留的非法补课脏数据（如旧版本生成的「工作日补周末课」）
            calendarRepo.sanitizeMakeupDays()
            // 给迁移后还没有同步身份的旧待办补上。
            taskRepo.ensureSyncUids()

            // 「一键生成待办」的默认值是**关**，除非这台设备**用过**。
            //
            // 升级上来的老用户如果一直在用一键生成，不该因为加了这个开关
            // 就突然失去那个入口 —— 所以用过的人保持开启，没用过的（包括
            // 全新安装）走轻量体验。判据是库里有没有带周次的待办：
            // 只有生成引擎排出来的才带周次，手工加的是 0。
            //
            // **只判一次**：判定完写进偏好，从此那个键一直都在，
            // 以后用户自己在引导或「更多」里拨。
            if (!quickGeneratePref.hasDecision) {
                quickGeneratePref.isEnabled = taskRepo.hasGeneratedWeekTasks()
            }
            _uiState.update { it.copy(isQuickGenerateEnabled = quickGeneratePref.isEnabled) }

            // 旧版本会自动播种一份示例课表，2026-10-20 起这个功能已整项取消。
            // 存量安装里那份示例数据还在，而界面上已经没有任何东西说明它是假的 ——
            // 用户会把「高等数学(上)」当成自己的课。先清掉，再谈本地有什么。
            courseRepo.clearLegacySampleData()

            val currentCourses = courseRepo.getAllCoursesOnce()
            val hasSavedCreds = secureStorage.hasSavedCredentials()

            // 【离线优先 / 本地缓存优先】
            // 只要本地数据库已有课表，立刻优先展示本地缓存，断网立即可用。
            // 本地为空时才去云端拉；没存凭据就什么都不做 —— 全新安装就是一张空课表，
            // 用户在总览页的账号入口登录或导入课表即可（不再有示例数据兜底）。
            if (currentCourses.isEmpty() && hasSavedCreds) {
                _uiState.update { it.copy(isSyncing = true) }
                val res = syncManager.syncWithSavedCredentials()
                _uiState.update { it.copy(isSyncing = false) }
                when (res) {
                    is SyncResult.Success ->
                        _uiState.update {
                            it.withSyncSuccess(
                                userMessage = "已从教务网更新 ${res.courseCount} 门课程" +
                                    res.report.unlinkedTasksSuffix()
                            )
                        }
                    // 冷启动自动同步失败：以前这里什么都不做，于是用户打开 App 看到一张
                    // 空课表，既不知道是同步没成，也不知道本地本来就没有数据。
                    // 只走 Snackbar、不弹弹层 —— 冷启动就推一个对话框过去太突兀。
                    is SyncResult.Failed ->
                        _uiState.update { it.withSyncFailure(res.failure, keepDialogOpen = false) }
                }
            }

            _uiState.update {
                it.copy(
                    isLoading = false,
                    boundStudentId = secureStorage.getMaskedStudentId(),
                    isRememberCredentials = secureStorage.isRememberCredentials(),
                    lastSyncTimestamp = secureStorage.getLastSyncTimestamp(),
                    lastSyncAttemptTime = secureStorage.getLastSyncAttemptTime(),
                    lastSyncFailureKind = secureStorage.getLastSyncFailureKind()
                )
            }

            // 【空态引导】
            //
            // 本地一门课都没有、而且用户还没看过引导时，给一份上手说明。
            //
            // 判据是「没有课程」而不是「没绑定浙大账号」：有课的用户照样看得见课表，
            // 这时弹引导是在打断一个能正常用的人。
            //
            // 放在同步**之后**判断：存了凭据的用户冷启动会自动同步，
            // 同步成功就有课了，不该再弹引导；同步失败（或者压根没存凭据）
            // 才轮到引导接手。
            if (courseRepo.getAllCoursesOnce().isEmpty() && !onboardingRepo.hasSeenOnboarding) {
                // 从上次停住的那一步接着讲：引导是可以暂停的
                // （去看看某个功能，做完接回来），冷启动不该从头再推一遍。
                val target = resolveOnboardingResumeTarget()
                _uiState.update { it.copy(isOnboardingGuideOpen = true, onboardingTarget = target) }
            }
        }
    }

    // ------------------------------------------------------------ 天气

    /**
     * 排期输入一有变化，就把三只本地闹钟重排一遍。
     *
     * 不直接观察 [uiState]：那个流里还有当前页、筛选、弹层开关，
     * 敲一个字也会触发一次重排。这里只订阅**真正影响提醒内容**的几张表。
     *
     * `conflate()` 与 600ms 延迟合成一只低成本防抖：一次同步会连续改
     * 课程、时段、开课周次、考试四张表，不防抖就会重排四遍。
     */
    private suspend fun observeReminderInputs() {
        val scheduleInputs = combine(
            taskRepo.getAllTasks(),
            courseRepo.getAllCoursesWithSlots(),
            examRepo.getAllExams()
        ) { _, _, _ -> Unit }
        val calendarInputs = combine(
            courseRepo.getAllSlots(),
            courseRepo.getWeeksBySlotId(),
            calendarRepo.calendarState
        ) { _, _, _ -> Unit }

        combine(scheduleInputs, calendarInputs) { _, _ -> Unit }
            .conflate()
            .collect {
                delay(REMINDER_RESCHEDULE_DEBOUNCE_MILLIS)
                notificationScheduler.reschedule()
            }
    }

    /**
     * 总览页当天那块天气的唯一入口。
     *
     * 「先用缓存立刻显示，再后台刷新」的两段式在这里是**自动完成**的：
     * 3 小时窗口内直接返回缓存、一次请求都不发；窗口外先联网，
     * 拉不到再退回今天的缓存 —— 用户全程面对一个非空的那一块。
     *
     * **没有 force 参数了**（2026-10-16 用户定）：手动刷新已取消，
     * 「无视窗口强制拉一次」这条路径因此没有调用方。留着它等于留一个
     * 没有入口的开关，下一个人会以为天气还能手动刷。
     */
    private suspend fun loadWeather() {
        when (val state = weatherService.loadForEntry()) {
            is WeatherService.WeatherState.Available ->
                _uiState.update { it.copy(weather = state) }

            is WeatherService.WeatherState.Unavailable -> {
                // 正在显示着一份天气时，不把它撤成一句报错：
                // 用户看到天气凭空消失，却不知道是自己断网了还是服务挂了。
                // 冷启动时没得可撤，才让原因直接显示在那一块上。
                val showingSomething = _uiState.value.weather is WeatherService.WeatherState.Available
                _uiState.update {
                    if (showingSomething) it else it.copy(weather = state)
                }
            }

            WeatherService.WeatherState.Loading -> Unit
        }
    }

    /**
     * **每次进入软件**自动同步一次（冷启动 + 从后台切回来都会走到）。
     *
     * 距上次拉取不足 3 小时就直接读缓存，不发请求。
     *
     * 手动刷新取消后，**这是唯一会触发拉取的入口** —— 用户在前台停留再久
     * 也不会有第二次拉取（没有定时器，也没有别的地方挂它）。真要在一屏之内
     * 更新，得先加一个周期检查，别指望现在有。
     */
    fun syncWeather() = viewModelScope.launch { loadWeather() }

    // ------------------------------------------------------------ 导航与筛选

    fun setNavigationTab(tab: NavigationTab) = _uiState.update { it.copy(currentTab = tab) }
    fun setSearchQuery(q: String) = _uiState.update { it.copy(searchQuery = q) }
    fun setSelectedTaskType(key: String?) = _uiState.update { it.copy(selectedTaskTypeKey = key) }
    fun setGroupingMode(mode: TaskGroupingMode) = _uiState.update { it.copy(groupingMode = mode) }
    fun setStatusFilters(filters: Set<TaskStatusFilter>) = _uiState.update { it.copy(statusFilters = filters) }
    fun toggleStatusFilter(filter: TaskStatusFilter) = _uiState.update { current ->
        val currentFilters = current.statusFilters
        val nextFilters = if (filter in currentFilters) {
            if (currentFilters.size > 1) currentFilters - filter else currentFilters
        } else {
            currentFilters + filter
        }
        current.copy(statusFilters = nextFilters)
    }
    fun setStatusFilter(filter: TaskStatusFilter) = toggleStatusFilter(filter)
    fun setScheduleViewMode(mode: ScheduleViewMode) = _uiState.update { it.copy(scheduleViewMode = mode) }

    /** 现在是「浏览第 N 周」，不再是「声明现在是第几周」——周次由校历派生。 */
    fun selectWeek(week: Int) {
        settingsRepo.setSelectedWeek(week)
    }

    fun openWeekPicker() = _uiState.update { it.copy(isWeekPickerDialogOpen = true) }
    fun closeWeekPicker() = _uiState.update { it.copy(isWeekPickerDialogOpen = false) }

    fun clearUserMessage() = _uiState.update { it.copy(userMessage = null) }

    // ------------------------------------------------------------ 外部打开跳转

    /**
     * 「从外部落到某一页」的统一入口：通知点击、桌面小组件点击都走这里。
     *
     * ## 只清搜索词，不动筛选开关
     *
     * 提醒发出后用户可能过了一阵才点，其间那条待办完全可能已经被勾掉。
     * 「已完成」被用户自己的筛选挡在外面时，清单页会让**被定位的那一条**
     * 临时穿透筛选显示（见 `ChecklistScreen.filteredTasks`）—— 这样既找得到它，
     * 又不会把用户的筛选条件悄悄改掉。
     *
     * 搜索词仍然清掉：搜索框在顶栏里，留着它会让用户看到一个主动收窄过的列表，
     * 却不知道为什么会这样。
     *
     * ## 先把浮层全收掉
     *
     * 通知/小组件进来时 Activity 往往是 `SINGLE_TOP` 复用，界面不会重建，
     * 此前打开的弹层会原地留着把目标页整个盖住 —— 用户点了小组件却只看到
     * 一个「添加到桌面」的旧弹层。外部入口本质是「重新定位页面」，
     * 任何会话型浮层都该让位。
     */
    fun openDestination(destination: String, taskId: Long?) {
        _uiState.update { current ->
            val cleared = current.copy(
                taskEditor = null,
                inspectingCourse = null,
                confirmingTaskComplete = null,
                isNewTaskTypeDialogOpen = false,
                isAddCourseDialogOpen = false,
                isCourseCategoryDialogOpen = false,
                isQuickGenerateDialogOpen = false,
                isCategoryRulesDialogOpen = false,
                isTaskRulesDialogOpen = false,
                isWeekPickerDialogOpen = false,
                isTransferDialogOpen = false,
                isAddTimetableDialogOpen = false,
                isWidgetPinDialogOpen = false,
                isTaskCategoryManageDialogOpen = false,
                isWallpaperDialogOpen = false,
                isNotificationSettingsDialogOpen = false,
                isAcademicCalendarDialogOpen = false,
                isCloudAccountDialogOpen = false,
                isWeatherDialogOpen = false,
                isQuickZjuLoginDialogOpen = false,
                isZjuConfigDialogOpen = false,
                isUsxDialogOpen = false
            )
            when (destination) {
                NotificationNavigation.DEST_CHECKLIST -> cleared.copy(
                    currentTab = NavigationTab.CHECKLIST,
                    searchQuery = "",
                    highlightedTaskId = taskId,
                    taskHighlightRequest = current.taskHighlightRequest + 1
                )

                NotificationNavigation.DEST_TODAY_COURSES -> cleared.copy(
                    currentTab = NavigationTab.DASHBOARD,
                    dashboardFocusRequest = current.dashboardFocusRequest + 1
                )

                // 课程表小组件、以及任何没指明具体位置的入口，都停在总览页。
                NotificationNavigation.DEST_DASHBOARD -> cleared.copy(
                    currentTab = NavigationTab.DASHBOARD
                )

                else -> cleared.copy(currentTab = NavigationTab.DASHBOARD)
            }
        }
    }

    // ------------------------------------------------------------ 本地提醒设置

    fun openNotificationSettingsDialog() = _uiState.update {
        it.copy(
            isNotificationSettingsDialogOpen = true,
            notificationSettings = notificationSettingsRepo.read()
        )
    }

    fun closeNotificationSettingsDialog() = _uiState.update {
        it.copy(isNotificationSettingsDialogOpen = false)
    }

    fun openWebDavDialog() = _uiState.update { it.copy(isWebDavDialogOpen = true) }

    fun closeWebDavDialog() = _uiState.update { it.copy(isWebDavDialogOpen = false) }

    fun setNotificationsEnabled(enabled: Boolean) =
        updateNotificationSettings { it.copy(enabled = enabled) }

    fun setDailyBriefingEnabled(enabled: Boolean) =
        updateNotificationSettings { it.copy(dailyEnabled = enabled) }

    fun setDailyBriefingMinute(minuteOfDay: Int) =
        updateNotificationSettings { it.copy(dailyMinuteOfDay = minuteOfDay) }

    fun setClassReminderEnabled(enabled: Boolean) =
        updateNotificationSettings { it.copy(classEnabled = enabled) }

    fun setClassLeadMinutes(minutes: Int) =
        updateNotificationSettings { it.copy(classLeadMinutes = minutes) }

    fun setTodoReminderEnabled(enabled: Boolean) =
        updateNotificationSettings { it.copy(todoEnabled = enabled) }

    fun setTodoLeadMinutes(minutes: Int) =
        updateNotificationSettings { it.copy(todoLeadMinutes = minutes) }

    /**
     * 每次 App 回到前台都重排一次。
     *
     * 覆盖三类「在 App 外面发生的变化」：用户刚在系统设置里给了通知/精确闹钟权限、
     * 手动改了系统时间、以及长时间没打开（滚动链在某个时刻断掉）。
     * 重排成本是几张本地表的一次读取，远小于「回来发现提醒全没了」的代价。
     */
    fun refreshNotifications() {
        viewModelScope.launch { notificationScheduler.reschedule() }
    }

    fun onNotificationPermissionResult(granted: Boolean) {
        if (granted) refreshNotifications()
    }

    private fun updateNotificationSettings(transform: (NotificationSettings) -> NotificationSettings) {
        val next = transform(notificationSettingsRepo.read())
        notificationSettingsRepo.save(next)
        _uiState.update { it.copy(notificationSettings = next) }
        viewModelScope.launch { notificationScheduler.reschedule() }
    }

    // ------------------------------------------------------------ 待办

    /**
     * 打开待办编辑弹层（新建）。
     *
     * 新建与编辑**共用同一个弹层**：以前是两个入口、两种外观（一个居中弹窗、
     * 一个底部弹层），同一件事却两种样子。现在合成一层，新建只是「一条空的草稿」。
     */
    fun openTaskEditor(courseId: Long? = null) = _uiState.update {
        it.copy(taskEditor = TaskEditorTarget(task = null, preselectedCourseId = courseId))
    }

    /**
     * 打开一条已有待办 —— 进弹层就等于在编辑它。
     *
     * 这一层原来是「详情弹层（只读）→ 点编辑 → 编辑弹窗（表单）」，
     * 为了改一个字要点三次、还要在两个弹层之间来回。现在弹层本身就是编辑面。
     */
    fun inspectTask(task: TaskEntity) {
        _uiState.update {
            it.copy(taskEditor = TaskEditorTarget(task = task, preselectedCourseId = task.courseId))
        }
        // 循环待办：把规则一起读进弹层，否则左下角会显示成「没设过循环」。
        // 异步读，读完要核对弹层还停在这条待办上 —— 期间用户可能已经关掉或换了别的。
        if (task.recurringRuleId != 0L) {
            viewModelScope.launch {
                val rule = container.recurringRuleRepository.once(task.recurringRuleId)
                _uiState.update { state ->
                    val target = state.taskEditor
                    if (target?.task?.id == task.id) {
                        state.copy(taskEditor = target.copy(recurringRule = rule))
                    } else {
                        state
                    }
                }
            }
        }
    }

    fun closeTaskEditor() = _uiState.update { it.copy(taskEditor = null) }

    /**
     * 勾选 / 取消勾选一条待办（待办卡左侧那颗小圆圈）。
     *
     * **标成已完成时先问一句**（设置里可以关掉这个确认）：
     * 勾掉一条待办是**不可见地丢掉了它** —— 它从总览的清单里消失，
     * 而「刚才那条是不是真的做完了」只有用户自己能回答。
     * 一次多问一句，换来手滑勾掉不再发生。
     *
     * **取消完成不问**：那是一次撤销，把待办放回清单里没有风险，
     * 而问一句只会让人多按一次。
     *
     * 确认弹窗的状态放在 state 里（[MainUiState.confirmingTaskComplete]），
     * 而不是让每个界面各记一个局部 flag：勾选入口有三个（总览 / 清单 / 课程详情弹层），
     * 各记各的就会出现「总览问一句、清单不问」这种不一致。
     */
    fun toggleTaskComplete(task: TaskEntity) {
        if (shouldConfirmTaskComplete(task, taskCompleteConfirmPref.isEnabled)) {
            _uiState.update { it.copy(confirmingTaskComplete = task) }
            return
        }
        applyToggleTaskComplete(task)
    }

    /** 真的去改那条待办的完成状态（确认之后，或不需要确认时）。 */
    private fun applyToggleTaskComplete(task: TaskEntity) {
        // 只有「勾上」才留信号：取消完成是把待办放回清单，没有东西要离开。
        //
        // 而且必须记在写库**之前**：清单页要先把这一行留在原位演完，
        // 等数据库那边「已完成」回流时，它才不会先消失一下、再冒出来演一遍。
        if (!task.isCompleted) {
            _uiState.update { state ->
                state.copy(pendingCompletions = state.pendingCompletions + PendingCompletion(task.id))
            }
        }
        viewModelScope.launch {
            taskRepo.toggleTaskComplete(task.id, task.isCompleted)
            refreshWidgets()
        }
    }

    /**
     * 清单页演完（或判断这批信号已经过期）之后把信号消费掉。
     *
     * 不消费的后果不只是多演一次：切页再回来、换一次筛选都会重播，
     * 而那些待办其实早就完成了。
     */
    fun consumeCompletions(taskIds: List<Long>) = _uiState.update { state ->
        if (state.pendingCompletions.isEmpty() || taskIds.isEmpty()) {
            state
        } else {
            state.copy(
                pendingCompletions = state.pendingCompletions.filterNot { it.taskId in taskIds }
            )
        }
    }

    /**
     * 确认弹窗上按「完成」：把那条待办勾掉，然后收起弹窗。
     *
     * 状态先收再改：弹窗还开着的时候待办就已经变样了，
     * 用户会看到「勾已经打上了、弹窗还杵在中间」。
     */
    fun confirmTaskComplete() {
        val task = _uiState.value.confirmingTaskComplete ?: return
        _uiState.update { it.copy(confirmingTaskComplete = null) }
        applyToggleTaskComplete(task)
    }

    /** 确认弹窗上按「取消」：什么也不改，只收起弹窗。 */
    fun cancelTaskCompleteConfirm() = _uiState.update {
        it.copy(confirmingTaskComplete = null)
    }

    /**
     * 星标切换（待办卡片右侧那颗星）。
     *
     * 当前状态从传入的 `task` 上读，和 [toggleTaskComplete] 同一个路子——
     * 界面上那颗星渲染时用的就是这份值，用户点下去时它一定还没过期。
     * 旧值里可能混着 `HIGH`/`MEDIUM`/`LOW`，所以读也要走 `TaskStar.isMarked`，
     * 直接比字符串会把「旧 HIGH」当成没标星，点一下反而把它标上。
     */
    fun toggleTaskStar(task: TaskEntity) = viewModelScope.launch {
        taskRepo.setTaskStar(task.id, !TaskStar.isMarked(task.priority))
        refreshWidgets()
    }

    // ------------------------------------------------------------ 待办类型

    fun openNewTaskTypeDialog() = _uiState.update { it.copy(isNewTaskTypeDialogOpen = true) }

    fun closeNewTaskTypeDialog() = _uiState.update { it.copy(isNewTaskTypeDialogOpen = false) }

    /**
     * 新建一个自定义待办分类。
     *
     * 失败（重名 / 超上限）不静默：分类是筛选和分组的一级维度，
     * 一个「没建上但也不吭声」的反馈会让用户以为是自己哪里点错了。
     */
    fun createTaskType(label: String, paletteIndex: Int) = viewModelScope.launch {
        val result = taskTypeRepo.create(label, paletteIndex)
        _uiState.update {
            if (result.isSuccess) {
                it.copy(isNewTaskTypeDialogOpen = false, userMessage = "已新建分类")
            } else {
                it.copy(userMessage = result.exceptionOrNull()?.message ?: "新建分类失败")
            }
        }
    }

    fun confirmDeleteTaskType(type: CustomTaskType) = _uiState.update {
        it.copy(deletingTaskType = type)
    }

    fun cancelDeleteTaskType() = _uiState.update { it.copy(deletingTaskType = null) }

    fun openTaskCategoryManageDialog() = _uiState.update {
        it.copy(isTaskCategoryManageDialogOpen = true)
    }

    fun closeTaskCategoryManageDialog() = _uiState.update {
        it.copy(isTaskCategoryManageDialogOpen = false)
    }

    /**
     * 删掉一个自定义类型。级联删除该分类下的所有待办。
     */
    fun deleteTaskType(type: CustomTaskType) = viewModelScope.launch {
        taskTypeRepo.delete(type.id)
        // 正按这个类型筛着的话，把它一起撤掉，正查看的待办如果属于此分类也关闭
        _uiState.update {
            it.copy(
                deletingTaskType = null,
                selectedTaskTypeKey = it.selectedTaskTypeKey?.takeIf { key -> key != type.key },
                // 正在编辑的那条正好属于这个分类 → 它连同分类下的待办一起被删了，
                // 弹层得跟着收掉，不能停在一个已经不存在的待办上。
                taskEditor = it.taskEditor?.takeIf { editor -> editor.task?.taskType != type.key },
                userMessage = "已删除「${type.label}」及该分类下的待办"
            )
        }
    }

    fun saveTask(task: TaskEntity, rule: RecurringRuleEntity? = null) = viewModelScope.launch {
        // 先把规则落库、拿回它挂在待办上的 id，再存待办本身 —— 反过来先存待办的话，
        // 待办会带着 recurringRuleId = 0 落库，用户再打开它时左下角显示「循环」而
        // 不是已有的设置，等于每次都要重设一遍。
        val attached = attachRecurrence(task, rule)
        if (attached.id == 0L) {
            taskRepo.insertTask(attached)
            _uiState.update { it.copy(userMessage = "待办已添加") }
        } else {
            taskRepo.updateTask(attached)
            _uiState.update { it.copy(userMessage = "待办已更新") }
        }
        refreshWidgets()
        // 从学在浙大搬过来的待办：存好之后记一笔「这条已经加过了」。
        _uiState.value.taskEditor?.sourceCoursesTodoId?.let { zjuId ->
            _uiState.update { it.copy(coursesTodoAddedIds = it.coursesTodoAddedIds + zjuId) }
        }
        closeTaskEditor()
    }

    /**
     * 把编辑弹层交出来的规则落到库里，并返回带好 [TaskEntity.recurringRuleId] 的待办。
     *
     * 三种情况：
     * - 有规则 → 存规则（id = 0 时是新建），待办指向它；
     * - 原来有规则、这次被清空 → 删规则、断开链接。**已经生成出来的实例不删** ——
     *   它是用户清单里一条真实的待办，删规则不该顺手把历史抹掉；
     * - 本来就没有 → 原样返回。
     */
    private suspend fun attachRecurrence(
        task: TaskEntity,
        rule: RecurringRuleEntity?
    ): TaskEntity = when {
        rule != null -> {
            // 刚建的这条待办**可能**就是今天的实例：是的话标记一下，免得出前台时
            // 生成器再补一条一模一样的；不是的话（编辑弹层的默认截止在几天后）不能标记，
            // 否则今天那条真实例会被永久跳过。
            val today = AppZone.epochDayOf(System.currentTimeMillis())
            val marksToday = RecurringTaskPlanner.countsAsTodaysInstance(task.dueDateTimestamp, today)
            val ruleId = container.recurringRuleRepository.save(
                rule.copy(
                    lastGeneratedEpochDay = if (marksToday) today else rule.lastGeneratedEpochDay
                )
            )
            task.copy(recurringRuleId = ruleId)
        }
        task.recurringRuleId != 0L -> {
            container.recurringRuleRepository.delete(task.recurringRuleId)
            task.copy(recurringRuleId = 0L)
        }
        else -> task
    }

    /**
     * 补齐今天的循环实例。挂在「回到前台」上，靠规则里的日期标记去重，
     * 所以重复调用是安全的（见 [com.example.data.recurring.RecurringTaskGenerator]）。
     */
    fun syncRecurringTasks() = viewModelScope.launch {
        val created = runCatching { container.recurringTaskGenerator.generateForToday() }
            .onFailure { android.util.Log.w("MiuRecurring", "生成循环待办失败", it) }
            .getOrDefault(0)
        // 这一行是排障入口：循环任务不出现在清单里时，先看它有没有跑、是不是 0 条 ——
        // 「生成器没跑」和「跑了但规则不命中」是两回事，没有这行日志分不清。
        android.util.Log.d("MiuRecurring", "每日循环补齐：新建 $created 条")
        // 新生成的待办要立刻出现在桌面组件上，否则要等到下一次刷新才看得见。
        if (created > 0) refreshWidgets()
    }

    fun deleteTask(task: TaskEntity) = viewModelScope.launch {
        taskRepo.deleteTask(task)
        refreshWidgets()
        _uiState.update { it.copy(userMessage = "待办已删除", taskEditor = null) }
    }

    // ------------------------------------------------------------ 课程

    /**
     * 打开新增课程弹层时的状态变化。
     *
     * 抽成可复用的变换，是因为引导的「去看看」要**在同一次更新里**
     * 既打开这个弹层又暂停引导（见 [openOnboardingTarget]）。
     */
    private fun MainUiState.withAddCourseOpen() =
        copy(isAddCourseDialogOpen = true, editingCourseWithSlots = null)

    /**
     * 「设置课程类别」这一步要打开的弹层。
     *
     * 落点是**课程分类弹层**，不是课程编辑表单：这一步只跟类别有关，
     * 而编辑表单里还有教师、教室、主题色、时段、周次和三个待办开关 ——
     * 为改一个类别让用户穿过那张表单，既吓人又容易顺手改坏别的字段。
     *
     * 弹层里所有课程列在一起，一门一门展开选；没有课时空态里直接给「去添加课程」。
     */
    private fun MainUiState.withCourseCategoryOpen() = copy(isCourseCategoryDialogOpen = true)

    fun openCourseCategoryDialog() = _uiState.update { it.withCourseCategoryOpen() }

    fun closeCourseCategoryDialog() = _uiState.update {
        it.copy(isCourseCategoryDialogOpen = false).resumeOnboardingIfTargetDone()
    }

    /**
     * 改一门课的类别。
     *
     * **只改类别**，不动那三个待办开关 —— 它们是用户自己在课程编辑里给的值，
     * 改类别不等于替他重置（见 `CourseRepository.saveCourseWithSlots` 的编辑分支）。
     * 要按类别批量改开关，去「课程联动规则」。
     */
    fun updateCourseCategory(course: CourseWithSlots, category: String) = viewModelScope.launch {
        courseRepo.updateCourseCategory(course.course.id, category)
        _uiState.update {
            it.copy(userMessage = "课程「${course.course.name}」已归到「$category」")
        }
    }

    fun openAddCourseDialog() = _uiState.update { it.withAddCourseOpen() }

    fun openEditCourseDialog(c: CourseWithSlots) = _uiState.update {
        it.copy(isAddCourseDialogOpen = true, editingCourseWithSlots = c)
    }

    fun closeCourseDialog() = _uiState.update {
        it.copy(isAddCourseDialogOpen = false, editingCourseWithSlots = null)
            .resumeOnboardingIfTargetDone()
    }

    fun inspectCourse(c: CourseWithSlots?) = _uiState.update { it.copy(inspectingCourse = c) }

    // ---------------------------------------------------------------- 考试编辑

    /** 打开考试编辑弹层。 */
    fun openExamEditor(exam: ExamEntry) = _uiState.update { it.copy(editingExam = exam) }

    fun closeExamEditor() = _uiState.update { it.copy(editingExam = null) }

    /**
     * 保存本地对考试的修改。
     *
     * **教务网同步会把它覆盖掉** —— 本地编辑是临时补丁
     * （学校还没公布座位号时学生自己补一个），不是对学校数据的修改。
     */
    fun saveExamEdit(
        exam: ExamEntry,
        classroom: String,
        seat: String,
        startMinute: Int,
        endMinute: Int
    ) = viewModelScope.launch {
        val ok = examRepo.updateLocal(exam, classroom, seat, startMinute, endMinute)
        _uiState.update {
            it.copy(
                editingExam = null,
                userMessage = if (ok) "考试已更新（下次教务网同步会被覆盖）" else "考试已不存在"
            )
        }
    }

    fun saveCourseWithSlots(course: CourseEntity, slots: List<SlotWithWeeks>) = viewModelScope.launch {
        courseRepo.saveCourseWithSlots(course, slots)
        refreshWidgets()
        _uiState.update {
            it.copy(userMessage = "课程「${course.name}」已保存（包含 ${slots.size} 个上课时段）")
        }
        closeCourseDialog()
    }

    /**
     * 请求删除课程：**只打开确认弹层，不动数据**。
     *
     * 两个入口（课程详情弹层、更多抽屉的课程行）都走这里，于是「按错一下就没了」
     * 和「抽屉里手滑删掉一门课」这两种不可逆误操作都有同一道闸。
     */
    fun confirmDeleteCourse(course: CourseWithSlots) = _uiState.update {
        it.copy(deletingCourse = course)
    }

    /** 取消删除：门课程都不碰，确认对象丢掉即可。 */
    fun cancelDeleteCourse() = _uiState.update { it.copy(deletingCourse = null) }

    /**
     * 删课程。课程与时段真的删掉，它上面的待办**移入「未关联课程」而不是跟着删** ——
     * 待办是用户自己的数据，一门课不上了不代表那些作业记录该消失。
     *
     * 移走多少条要如实报出来：这是替用户改了一批待办的归属，
     * 闷头改完只说「课程已删除」，用户回头发现待办换了个分组却不知道为什么。
     */
    fun deleteCourse(courseId: Long, courseName: String) = viewModelScope.launch {
        val unlinked = courseRepo.deleteCourse(courseId)
        refreshWidgets()
        _uiState.update {
            it.copy(
                userMessage = buildString {
                    append("课程「$courseName」及对应时段已删除")
                    if (unlinked > 0) append("；$unlinked 条待办已移入「未关联课程」")
                },
                // 删完连同确认弹层一起收：确认的标的已经不存在了，
                // 留着它等于让用户对着一个消失的课程再点一次「删除」。
                deletingCourse = null,
                inspectingCourse = null
            )
        }
    }

    // ------------------------------------------------------------ 类别规则

    /** 打开类别联动规则弹层时的状态变化。见 [withAddCourseOpen] 的说明。 */
    private fun MainUiState.withCategoryRulesOpen() = copy(isCategoryRulesDialogOpen = true)

    fun openCategoryRulesDialog() = _uiState.update { it.withCategoryRulesOpen() }
    fun closeCategoryRulesDialog() = _uiState.update {
        it.copy(isCategoryRulesDialogOpen = false).resumeOnboardingIfTargetDone()
    }

    /**
     * 批量应用类别联动规则（弹层「应用」一次覆盖**全部类别**）。
     *
     * [com.example.data.repository.ScheduleSettingsRepository.saveRules] 会把三个开关
     * **批量设置**到每个类别下的所有课程，所以这里把实际同步了几门课如实报给用户 ——
     * 联动改的是别人的课，闷头改完不吭声会让人以为没生效。
     *
     * 传进来的是**全部类别**，不是只传改动过的那几个：这一层是批量设置，
     * 「应用」= 把当前规则重新盖一遍到所有类别的课程上，
     * 所以**没有改动时也能应用**（改过类别、单独调过开关之后都要靠它推平）。
     *
     * 一门课都没同步时要说清楚「按了是生效的，只是没有课需要改」——
     * 只报「已应用到 N 个类别」会被读成「什么都没发生」。
     */
    fun applyCategoryRules(rules: List<CategoryRule>) = viewModelScope.launch {
        if (rules.isEmpty()) {
            closeCategoryRulesDialog()
            return@launch
        }
        val synced = settingsRepo.saveRules(rules)
        val categories = rules.size
        _uiState.update {
            it.copy(
                userMessage = if (synced > 0) {
                    "已应用到 $categories 个类别 · 同步 $synced 门课程"
                } else {
                    "已应用到 $categories 个类别 · 课程已是当前设置"
                },
                isCategoryRulesDialogOpen = false
            ).resumeOnboardingIfTargetDone()
        }
    }

    // ------------------------------------------------------------ 课程级生成规则

    fun openTaskRulesDialog() = _uiState.update { it.copy(isTaskRulesDialogOpen = true) }
    fun closeTaskRulesDialog() = _uiState.update { it.copy(isTaskRulesDialogOpen = false) }

    /** 保存一格「课程 × 类型」的节奏与截止。 */
    fun saveTaskRule(courseId: Long, taskType: TaskType, spec: CourseRuleSpec) = viewModelScope.launch {
        settingsRepo.saveTaskRule(courseId, taskType, spec)
        _uiState.update { it.copy(userMessage = "规则已保存") }
    }

    /** 清掉一格，让它回落到类别默认 / 内置默认。 */
    fun clearTaskRule(courseId: Long, taskType: TaskType) = viewModelScope.launch {
        settingsRepo.clearTaskRule(courseId, taskType)
        _uiState.update { it.copy(userMessage = "已恢复默认规则") }
    }

    /**
     * 某一类待办的开关。**写穿回 `CourseEntity.auto*`**，规则表不存开关
     * （见 `TaskGenerationRuleEntity` 的注释：两个真相源必然有一处忘改）。
     */
    fun setCourseTaskEnabled(courseId: Long, taskType: TaskType, enabled: Boolean) = viewModelScope.launch {
        val course = courseRepo.getCourseById(courseId) ?: return@launch
        val updated = when (taskType) {
            TaskType.PRE_STUDY -> course.copy(autoPreStudy = enabled)
            TaskType.POST_CLASS -> course.copy(autoPostHomework = enabled)
            TaskType.LAB_REPORT -> course.copy(autoLabReport = enabled)
            else -> return@launch
        }
        // 时段与开课周次原样回写：这里只改一个开关，不该顺手把排课重排一遍。
        val weeksBySlot = courseRepo.getWeeksBySlotIdOnce()
        val slots = courseRepo.getSlotsForCourseSync(courseId).map {
            SlotWithWeeks(slot = it, weeks = weeksBySlot[it.id].orEmpty())
        }
        courseRepo.saveCourseWithSlots(updated, slots)
    }

    // ------------------------------------------------------------ 自动生成待办

    /** 一批候选待办 + 它的覆盖范围，供弹层文案与提示语如实说明。 */
    private data class CandidateBatch(
        val tasks: List<TaskEntity>,
        /** 作业 / 实验报告所属周次。 */
        val week: Int,
        /** 预习覆盖到的最后一周周次；等于 [week] 表示预习没有跨周。 */
        val preStudyLastWeek: Int
    )

    /**
     * 造出「一键生成」的全部候选待办。
     *
     * 周次由调用方给，调用方一律传 [resolveRealGenerationWeek] 的结果，**不再取**
     * [MainUiState.selectedWeek]（正在浏览的那一周）。
     *
     * **三类待办的视野不一样**，这是本函数存在的理由：
     * - 课后作业、实验报告 = **本周**。它们是「上完课才交」，本周的课上完才几天，
     *   再往后看就超出了「今天该做」的视野。
     * - 预习 = **今天起至下周结束**。预习是上课之前要做的事，只看本周的话，
     *   周二打开 App 就得一次性把周三到周日的课全预习完，而下周才上的课此刻就该有个预告；
     *   反过来，本周已经上过的课再补一条预习毫无意义（课都上了）。
     *
     * 因此预习拆成**两个范围**（本周 `fromStartTimestamp = 现在`、下周整周），
     * 而作业与实验报告合用**本周整周**这一个范围。
     *
     * 边界都由学期裁：下周超出 [SemesterEntity.totalWeeks] 时那个范围整个不产出，
     * 而不是造出一批不属于任何一周的待办。
     *
     * 没配置学期时**拒绝生成**：没有学期就没有周次概念，
     * 硬生成出来的去重键全是 0，第二周第三次点就会把第一周那份也当成重复。
     */
    private suspend fun buildCandidatesForWeek(week: Int): CandidateBatch {
        val calState = calendarRepo.calendarState.first()
        val semester = calendarRepo.semesterOnce()
            ?: return CandidateBatch(emptyList(), week, week)
        val resolver = ScheduleResolver(calState.calendar)
        val engine = WeekTaskGenerationEngine(calState.periodTable)

        val allSlots = courseRepo.getAllSlotsOnce()
        val weeksBySlot = courseRepo.getWeeksBySlotIdOnce()
        val now = System.currentTimeMillis()

        fun mondayOf(w: Int) = semester.firstMondayEpochDay + (w - 1).coerceAtLeast(0) * 7L
        fun slotsOf(w: Int) = resolver.slotsInWeek(w, allSlots, weeksBySlot).values.flatten()

        // 下周还在学期内才做预习跨周那一段；否则预习只到本周（仍是今天起）。
        val preStudyLastWeek = if (week + 1 <= semester.totalWeeks) week + 1 else week

        val scopes = buildList {
            // 作业与实验报告：本周整周，不设下界 —— 上周遗留的作业照样该出现在清单里。
            add(
                WeekScope(
                    week = week,
                    weekMondayEpochDay = mondayOf(week),
                    slots = slotsOf(week),
                    types = setOf(TaskType.POST_CLASS, TaskType.LAB_REPORT)
                )
            )
            // 预习：本周从「现在」起（今天之前那几天的课已经上过了，当天已经开课的
            // 那节截止时刻也已过去，补出来只会是一条一出生就逾期的待办）。
            add(
                WeekScope(
                    week = week,
                    weekMondayEpochDay = mondayOf(week),
                    slots = slotsOf(week),
                    types = setOf(TaskType.PRE_STUDY),
                    fromStartTimestamp = now
                )
            )
            // 预习：下周整周（必然还没上，所以同样给同一个下界也不影响）。
            if (preStudyLastWeek > week) {
                add(
                    WeekScope(
                        week = preStudyLastWeek,
                        weekMondayEpochDay = mondayOf(preStudyLastWeek),
                        slots = slotsOf(preStudyLastWeek),
                        types = setOf(TaskType.PRE_STUDY),
                        fromStartTimestamp = now
                    )
                )
            }
        }

        val tasks = engine.build(
            WeekTaskGenerationEngine.Input(
                scopes = scopes,
                coursesById = courseRepo.getAllCoursesOnce().associateBy { it.id },
                courseRules = settingsRepo.getTaskRulesOnce(),
                categoryRules = settingsRepo.getCategoryRulesOnce().associateBy { it.category }
            )
        ) { courseId, taskType, w, day, start -> taskRepo.hasWeekTask(courseId, taskType.name, w, day, start) }

        return CandidateBatch(tasks, week, preStudyLastWeek)
    }

    /**
     * 「生成本周待办」要落在哪一周：**永远是真实时间所在的周**，与界面上在看第几周无关。
     *
     * `selectedWeek` 是「浏览周次」，是纯读操作留下的位置；生成是一次性动作，
     * 用户翻到第 12 周看点别的再点生成，产出的却要是今天这一周 —— 否则顶栏那个
     * 「生成本周待办」的常驻按钮会因为当前页面在看哪一周而产出不同的一周，
     * 同一个按钮两次点出不同结果。
     *
     * 读**最新**的校历而不是 [uiState] 里那份：combine 有一帧延迟，
     * 刚存完校历就点生成时那份可能还是空的，那样会误判成「今天不在学期内」。
     *
     * 今天不在学期范围内（学期开始前 / 结束后 / 假期）时返回 null 并如实说明：
     * 那时压根没有「本周」这个周次，编一个（[ScheduleResolver.FALLBACK_CURRENT_WEEK]
     * 那种兜底）只会静默生成出一批不在任何一周上的待办。
     */
    private suspend fun resolveRealGenerationWeek(): Int? {
        val week = calendarRepo.calendarState.first().calendar.weekOf(EpochDays.today())
        if (week > 0) return week
        _uiState.update { it.copy(userMessage = "今天不在本学期，没有可生成的周") }
        return null
    }

    private suspend fun commitCandidates(candidates: List<TaskEntity>): Int {
        if (candidates.isEmpty()) return 0
        taskRepo.insertTasks(candidates)
        refreshWidgets()
        return candidates.size
    }

    /**
     * 生成本周待办时没有学期就不给生成。
     *
     * 必须读 [uiState] 而不是 [_uiState]：`_uiState` 只是「一次性动作」的载体
     * （开关弹层、userMessage），**数据库派生的字段一个都不写它** ——
     * `semester` / `tasks` / `courses` 全都只存在于 `uiState` 这条 combine 结果里。
     * 这里原本读 `_uiState.value.semester`，而那个值恒为 `MainUiState` 的默认 `null`，
     * 于是「先设置本学期校历」这条提示在**校历明明已经保存**的情况下照样弹出来，
     * 而且按周生成永远走不下去。
     */
    private fun requireSemester(): Boolean {
        if (uiState.value.semester != null) return true
        _uiState.update { it.copy(userMessage = "先设置本学期校历，才能生成待办") }
        return false
    }

    /**
     * 「一键生成待办」关着时不给生成。
     *
     * 入口本身（顶栏那颗 ✨）在关着时是**不摆**的，所以这条是对外的兜底：
     * 万一还有别的路径调到生成（导入后的补生成、将来的快捷方式），
     * 要有一句能指路的提示，而不是安安静静地什么都不发生。
     */
    private fun requireQuickGenerateEnabled(): Boolean {
        if (quickGeneratePref.isEnabled) return true
        _uiState.update { it.copy(userMessage = "一键生成待办已关闭，可在「更多」里开启") }
        return false
    }

    /**
     * 打开「生成本周待办」的预览弹层。
     *
     * @return 弹层**真的开起来**了吗。false = 没配校历或今天不在学期内 ——
     *   失败原因已经写进 [MainUiState.userMessage] 了。
     *
     * 为什么要单独返回这个布尔：引导的「去看看」要用它判断**还能不能把引导接回来**
     * （见 `openOnboardingTarget`）。弹层开不出来时若照旧把引导收掉，
     * 用户点了个按钮却什么都没发生，而他还欠着几页没看 —— 人就卡在这儿了。
     *
     * 以前这里还有个公开的 `openQuickGenerateWeekDialog()`，唯一的调用点是总览页
     * 那个**从来没被调用过**的回调参数（入口早就上顶栏了）。预览弹层现在只由
     * 引导第 4 步打开，所以只留这一个私有的。
     */
    private suspend fun openQuickGenerateWeekDialogNow(): Boolean {
        if (!requireQuickGenerateEnabled()) return false
        if (!requireSemester()) return false
        val week = resolveRealGenerationWeek() ?: return false
        val batch = buildCandidatesForWeek(week)
        _uiState.update {
            it.copy(
                candidateTasksForPreview = batch.tasks,
                quickGenerateWeek = batch.week,
                quickGeneratePreStudyLastWeek = batch.preStudyLastWeek,
                isQuickGenerateDialogOpen = true
            )
        }
        return true
    }

    /**
     * 关掉预览弹层。
     *
     * 末尾接一个 [resumeOnboardingIfTargetDone]：引导的「去看看」会开到**这个**弹层，
     * 用户在弹层里挑完（或按取消）关掉它，就是「这一步做完了」的信号，
     * 引导要自己接回来 —— 否则用户被扔在总览页，还欠着几页没看。
     */
    fun closeQuickGenerateDialog() = _uiState.update {
        it.copy(
            isQuickGenerateDialogOpen = false,
            quickGenerateWeek = null,
            quickGeneratePreStudyLastWeek = null
        ).resumeOnboardingIfTargetDone()
    }

    fun confirmGenerateTasks(selected: List<TaskEntity>) = viewModelScope.launch {
        // 周次取弹层打开那一刻存下的那个，不重算：候选是那会儿按这个周造出来的，
        // 中间跨过了一周一字不改地换个周次报，会出现「说的是 A、生成了 B」。
        val week = _uiState.value.quickGenerateWeek ?: uiState.value.currentWeek
        val preStudyLastWeek = _uiState.value.quickGeneratePreStudyLastWeek ?: week
        val count = commitCandidates(selected)
        closeQuickGenerateDialog()
        _uiState.update {
            it.copy(userMessage = generatedMessage(count, week, preStudyLastWeek))
        }
    }

    fun generateTasksDirectlyForWeek() = viewModelScope.launch {
        if (!requireQuickGenerateEnabled()) return@launch
        if (!requireSemester()) return@launch
        val week = resolveRealGenerationWeek() ?: return@launch
        val batch = buildCandidatesForWeek(week)
        val count = commitCandidates(batch.tasks)
        _uiState.update {
            it.copy(userMessage = generatedMessage(count, batch.week, batch.preStudyLastWeek))
        }
    }

    /**
     * 生成结果的提示语。
     *
     * **报数就报数，范围只在反常的时候补一句。**
     *
     * 原来是把范围整个塞进消息里：「已生成 3 项：第 6 周作业与实验报告，
     * 今天起至第 7 周末的预习」——一句话装了三件事，读完还得拆。
     * 跨周时真正需要解释的其实只有一件：**为什么清单里冒出了第 7 周的预习**。
     * 其余的（第 6 周）用户自己就在那一周里，说了反而更绕。
     *
     * 一条也没生成时报「第 N 周的待办都已生成」：这个周次要留着 ——
     * 它回答的是「我刚才那一下到底管的是哪一周」。
     */
    private fun generatedMessage(count: Int, week: Int, preStudyLastWeek: Int): String {
        if (count <= 0) return "第 $week 周的待办都已生成"
        return if (preStudyLastWeek > week) {
            "已生成 $count 条待办，含第 $preStudyLastWeek 周的预习"
        } else {
            "已生成 $count 条待办"
        }
    }

    // ------------------------------------------------------------ 导入 / 导出

    fun openTransferDialog() = _uiState.update {
        it.copy(
            isTransferDialogOpen = true,
            importPreview = null,
            importReport = null,
            importError = null,
            importIssues = emptyList()
        )
    }

    fun closeTransferDialog() = _uiState.update {
        it.copy(isTransferDialogOpen = false, importPreview = null, importReport = null, importError = null)
    }

    /**
     * 「添加课程表」：从课表 PDF / 截图认出课表。
     *
     * 和「数据导入 / 导出」是两件事，所以各占一个独立入口与状态位：
     * 那边搬的是整机备份（连待办、分类、规则一起），这边只认一学期课表。
     * 预览 / 报告仍复用 importPreview / importReport —— 两者不会同时打开。
     */
    fun openAddTimetableDialog() = _uiState.update {
        it.copy(
            isAddTimetableDialogOpen = true,
            importPreview = null,
            importReport = null,
            importError = null,
            importIssues = emptyList(),
            timetableRecognitionNote = null,
            // 课表导入的常理是「并进来」，不是「清空重来」：
            // 用户点的是「添加课程表」，而替换会让原有课程消失。
            importStrategy = ImportStrategy.MERGE
        )
    }

    fun closeAddTimetableDialog() {
        pendingImportJson = null
        _uiState.update {
            it.copy(
                isAddTimetableDialogOpen = false,
                importPreview = null,
                importReport = null,
                importError = null,
                timetableRecognitionNote = null
            )
        }
    }

    /** 打开「添加到桌面」弹层（应用内一键钉小组件）。 */
    fun openWidgetPinDialog() = _uiState.update { it.copy(isWidgetPinDialogOpen = true) }

    fun closeWidgetPinDialog() = _uiState.update { it.copy(isWidgetPinDialogOpen = false) }

    /**
     * 切换「合并 / 替换」。
     *
     * **不能顺手把预览清掉**：识别一次要解码整张图再过一遍 OCR（实测十几秒），
     * 用户只是想看看换成替换会是什么结果，清空等于罚他重选一次文件、再等一遍。
     * 这里按新策略把同一份 JSON 重新算一遍预览 —— 数字（新增 / 更新 / 不变）本来就
     * 随策略变，重算才能对上。
     */
    fun setImportStrategy(strategy: ImportStrategy) {
        val state = _uiState.value
        if (state.importStrategy == strategy) return
        _uiState.update { it.copy(importStrategy = strategy, importError = null) }
        val json = pendingImportJson ?: return
        if (state.importPreview != null) previewImportAndHold(json, keepPreview = true)
    }
    fun dismissImportReport() {
        // 关弹层等于放弃这批结果：还在跑的识别不该再往状态里写东西。
        previewJob?.cancel()
        _uiState.update { it.copy(importReport = null, importPreview = null) }
    }

    /**
     * 只解析不落库：产出预览并存下，等用户确认。
     *
     * ## 必须取消上一次
     *
     * 识别一次要十几秒，用户完全可能在这期间连点「合并 / 替换」。原先每次都新起
     * 一个协程、互不知情，几个识别并发跑完之后，**最后完成的那次**才写状态 ——
     * 而它对应的未必是最后选中的策略。结果是：界面显示的是 B 策略的数字，
     * `pendingPreview` 里存的却是 A 策略的结果，用户点确认就按 A 落库。
     *
     * @param keepPreview 换策略重算时置 true —— 旧预览先留在屏幕上，
     *        否则列表会消失再长出来，看着像识别失败重来了一遍。
     */
    fun previewImportAndHold(text: String, keepPreview: Boolean = false) {
        previewJob?.cancel()
        previewJob = viewModelScope.launch {
            // 留一份原文：用户切「合并 / 替换」时按新策略重算，不必重新读文件、重新 OCR。
            pendingImportJson = text
            val strategy = _uiState.value.importStrategy
            _uiState.update {
                it.copy(
                    isImporting = true,
                    importError = null,
                    importPreview = if (keepPreview) it.importPreview else null
                )
            }
            val r = withContext(Dispatchers.IO) { container.importService.preview(text, strategy) }
            // 识别本身是阻塞计算，cancel() 打断不了它，所以回来之后要自己确认：
            // 这次任务还是不是「最新那次」。不是就把结果丢掉，绝不写进状态。
            ensureActive()
            when (r) {
                is PreviewResult.Failed -> {
                    pendingPreview = null
                    _uiState.update { it.copy(isImporting = false, importError = r.message) }
                }

                is PreviewResult.Ready -> {
                    pendingPreview = r
                    _uiState.update {
                        it.copy(isImporting = false, importPreview = r.preview, importIssues = r.validated.issues)
                    }
                }
            }
        }
    }

    /** 正在跑的预览任务。换策略 / 换文件时先取消它，避免旧结果覆盖新选择。 */
    private var previewJob: Job? = null

    private var pendingPreview: PreviewResult.Ready? = null

    /**
     * 上一次交给 [previewImportAndHold] 的原文 JSON。
     *
     * 只用于「合并 / 替换」之间重算预览，不参与落库 —— 落库用的始终是
     * [pendingPreview] 里那份已经校验过的结果。关弹层时清掉，
     * 免得下次打开拿着过期的内容重算出一个对不上的预览。
     */
    private var pendingImportJson: String? = null

    /**
     * 「从浙大取课表」这条路上顺手抓到的考试，要带进导入完成的那句话里。
     *
     * 为什么单独存：考试是**独立于课表**的数据，它在抓到的当场就落库了
     * （不等课表导入被确认），所以到「导入完成」这一刻它已经不在任何待提交状态里了。
     * 不把结果记下来，这句话里就没法提考试 —— 而用户看不到考试时会以为同步没生效。
     *
     * null = 这条路上没有抓过考试（文件导入）。
     */
    private var pendingExamSuffix: String? = null

    fun importFromUri(uri: Uri, contentResolver: ContentResolver) = viewModelScope.launch {
        val text = withContext(Dispatchers.IO) {
            runCatching {
                contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            }.getOrNull()
        }
        if (text == null) {
            _uiState.update { it.copy(isImporting = false, importError = "无法读取所选文件") }
            return@launch
        }
        previewImportAndHold(text)
    }

    /**
     * 从本地课表文件（PDF / 图片）导入：OCR 解析出 v2 JSON 后，交回既有 [previewImportAndHold]
     * 预览管线。识别失败不写库，错误进导入弹层的错误条。
     */
    fun importFromDocumentUri(uri: Uri, contentResolver: ContentResolver) = viewModelScope.launch {
        _uiState.update {
            it.copy(
                isImporting = true,
                importError = null,
                importPreview = null,
                importReport = null,
                timetableRecognitionNote = null
            )
        }
        val result = runCatching {
            withContext(Dispatchers.IO) {
                container.localDocumentImporter.import(uri, contentResolver)
            }
        }
        result.onSuccess { doc ->
            // 把「识别到几页 / 几段字 / 几门课」摆在弹层里：
            // 认出来的课不对时，这一行是用户判断「它到底读到了什么」的唯一线索。
            _uiState.update { it.copy(timetableRecognitionNote = doc.summary.describe()) }
            previewImportAndHold(doc.json)
        }.onFailure { e ->
            _uiState.update {
                it.copy(isImporting = false, importError = e.message ?: "读取图片失败")
            }
        }
    }

    /**
     * 从本地校历文件（PDF / 图片）识别学期日期与周数。
     *
     * 识别结果只作为草稿填进校历弹层表单（[calendarOcrDraft]），用户核对后点保存才写库；
     * 识别不出的字段留空让用户手补，解析层不猜日期。
     */
    fun importCalendarFromUri(uri: Uri, contentResolver: ContentResolver) = viewModelScope.launch {
        _uiState.update { it.copy(isCalendarImporting = true, calendarImportError = null) }
        val result = runCatching {
            withContext(Dispatchers.IO) {
                val blocks = container.localDocumentImporter.recognizePlainText(uri, contentResolver)
                com.example.data.source.local.CalendarOcrParser.parse(blocks)
            }
        }
        result.onSuccess { draft ->
            _uiState.update {
                it.copy(isCalendarImporting = false, calendarOcrDraft = draft)
            }
        }.onFailure { e ->
            _uiState.update {
                it.copy(
                    isCalendarImporting = false,
                    calendarImportError = e.message ?: "识别校历失败"
                )
            }
        }
    }

    /** 清掉校历 OCR 草稿（换文件、关闭弹层时）。 */
    fun clearCalendarOcrDraft() {
        _uiState.update { it.copy(calendarOcrDraft = null, calendarImportError = null) }
    }

    /** 预览确认后才落库。全程单事务，任一步失败整体回滚。 */
    fun commitImport() = viewModelScope.launch {
        val pending = pendingPreview ?: return@launch
        _uiState.update { it.copy(isImporting = true, importError = null) }
        val report = try {
            withContext(Dispatchers.IO) { container.importService.commit(pending) }
        } catch (e: CourseCategoryConflictException) {
            // 类别冲突：这次导入被拒绝，**库里的数据一条都没动**。
            // 预览留着 —— 用户把冲突整理好之后可以直接再点一次确认
            // （提交时读的是那一刻的本机数据，所以不用重新预览）。
            _uiState.update {
                it.copy(isImporting = false, importError = e.message)
            }
            return@launch
        } catch (e: Exception) {
            // 任何别的失败也是同样处理：事务已经回滚，库里是导入前的样子。
            // 不接住它的话，异常会从协程里逃出去把 App 带崩 ——
            // 而用户只是导入失败了一次。
            _uiState.update {
                it.copy(
                    isImporting = false,
                    importError = "导入失败：${e.message ?: "未知原因"}"
                )
            }
            return@launch
        }
        pendingPreview = null
        val examSuffix = pendingExamSuffix
        pendingExamSuffix = null
        refreshWidgets()
        _uiState.update {
            it.copy(
                isImporting = false,
                importError = null,
                importPreview = null,
                importReport = report,
                // 待办那部分也要报出来，否则用户点完「确认导入」只看到课程数字，
                // 会以为同步没生效 —— 而他真正关心的往往就是待办。
                userMessage = "导入完成：课程新增 ${report.inserted} 门、更新 ${report.updated} 门" +
                    if (report.taskMerge.added > 0 || report.taskMerge.overwritten > 0) {
                        "；待办新增 ${report.taskMerge.added} 条、覆盖 ${report.taskMerge.overwritten} 条"
                    } else {
                        ""
                    } +
                    // 考试是**另一份数据**，单独说一句 —— 混进课程那句里，
                    // 用户看不到考试时会去检查课表，而真正的原因常常是
                    // 「学校还没安排座位表」。
                    (examSuffix ?: "")
            )
        }
    }

    fun exportSchedule(uri: Uri, contentResolver: ContentResolver) = viewModelScope.launch {
        _uiState.update { it.copy(isImporting = true) }
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                val json = container.exportService.exportJson()
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(json.toByteArray(Charsets.UTF_8))
                } ?: return@runCatching false
                true
            }.getOrDefault(false)
        }
        _uiState.update {
            it.copy(
                isImporting = false,
                userMessage = if (ok) "数据已导出到所选位置" else "导出失败：无法写入所选位置"
            )
        }
    }

    // ------------------------------------------------------------ 浙大同步：学期下拉与取课表

    /**
     * 拉一次公共校历配置，填学期的下拉。
     *
     * 由浙大同步的入口触发（「更多」抽屉的 ZJU 账号、总览页翻面卡的快捷登录）：
     * 下拉里没有学期用户就无从选起。
     */
    fun loadZjuTerms() = viewModelScope.launch {
        if (_uiState.value.zjuTermOptions.isNotEmpty()) return@launch
        _uiState.update { it.copy(isZjuImportRunning = true, zjuError = null) }
        val options = runCatching { zjuImportService.availableTerms() }
            .getOrElse { emptyList() }
        _uiState.update {
            it.copy(
                isZjuImportRunning = false,
                zjuTermOptions = options.map { o -> ZjuTermOption(o.year, o.term, o.season) },
                zjuError = if (options.isEmpty()) "校历配置拉取失败，可改用文件导入" else null
            )
        }
    }

    /**
     * 登录浙大、取课表与校历，产出的 JSON 交给**既有的** [previewImportAndHold]。
     *
     * 密码只作为参数在这条调用栈里活一次，不进 state、不落库、不进日志。
     */
    fun importFromZju(
        studentId: String,
        password: String,
        option: ZjuTermOption,
        remember: Boolean = true
    ) = viewModelScope.launch {
        if (_uiState.value.isZjuImportRunning) return@launch
        if (studentId.isBlank() || password.isBlank()) {
            _uiState.update { it.copy(zjuError = "请填写学号与密码") }
            return@launch
        }
        _uiState.update { it.copy(isZjuImportRunning = true, zjuError = null) }

        val json = runCatching {
            zjuImportService.fetchScheduleJson(
                studentId = studentId,
                password = password,
                option = com.example.data.source.zju.ZjuImportService.TermOption(
                    option.year, option.term
                )
            )
        }

        json.onSuccess { text ->
            // 考试与课表**同一个账号、同一次登录**：zjuImportService 长期持有那个
            // cas 客户端，刚才取课表时建立的 zdbk 会话还在，
            // 所以这里不会再输一次密码。
            //
            // **当场就落库**，不等课表导入被确认：考试是独立的一份数据，
            // 用户取消课表导入不该让已经抓到的考试消失。
            //
            // 拉不到考试**不影响课表**：教务网在还没到考试季时本来就回空。
            val examOutcome = runCatching {
                examRepo.replaceAll(zjuImportService.fetchExams(studentId, password))
            }
            pendingExamSuffix = when {
                examOutcome.isFailure ->
                    "；考试没拉到（${examOutcome.exceptionOrNull()?.message ?: "未知原因"}）"
                examOutcome.getOrDefault(0) > 0 ->
                    "；同步到 ${examOutcome.getOrDefault(0)} 场考试"
                else -> ""
            }

            if (remember) {
                secureStorage.saveCredentials(studentId, password, remember = true)
            } else {
                secureStorage.saveMaskedStudentIdOnly(studentId)
            }
            secureStorage.saveLastTerm(option.year, option.term)
            val currentCourses = courseRepo.getAllCoursesOnce()
            // 本地一张课表都没有 → 整表替换；已经有课表 → 合并，
            // 别把用户自己加过、改过的课冲掉。
            //
            // 这里的判据原来是「当前是不是示例数据」：示例数据本来就该被整表顶掉，
            // 而真实数据不该。示例数据功能取消后，「本地有没有东西」就成了同一件事
            // ——本地空 = 没什么可丢的，语义完全一致。
            val strategy = if (currentCourses.isEmpty()) ImportStrategy.REPLACE else ImportStrategy.MERGE
            _uiState.update {
                it.copy(
                    isZjuImportRunning = false,
                    importStrategy = strategy,
                    boundStudentId = secureStorage.getMaskedStudentId(),
                    isRememberCredentials = secureStorage.isRememberCredentials()
                )
            }
            previewImportAndHold(text)
        }.onFailure { e ->
            _uiState.update {
                it.copy(
                    isZjuImportRunning = false,
                    zjuError = e.message ?: "取课表失败，可改用文件导入"
                )
            }
        }
    }

    // ------------------------------------------------------------ 云端同步与账号管理

    fun openCloudAccountDialog() = _uiState.update { it.withCloudAccountOpen() }

    /** 打开浙大账号弹层时的状态变化。见 [withAddCourseOpen] 的说明。 */
    private fun MainUiState.withCloudAccountOpen() =
        copy(isCloudAccountDialogOpen = true, zjuError = null, syncFailure = null)

    fun closeCloudAccountDialog() = _uiState.update {
        it.copy(isCloudAccountDialogOpen = false, zjuError = null, syncFailure = null)
            .resumeOnboardingIfTargetDone()
    }

    fun syncFromCloud(
        studentId: String,
        password: String,
        option: ZjuTermOption,
        remember: Boolean = true
    ) = viewModelScope.launch {
        if (_uiState.value.isSyncing) return@launch
        _uiState.update { it.copy(isSyncing = true, zjuError = null, syncFailure = null) }

        val result = syncManager.sync(
            studentId = studentId,
            password = password,
            option = com.example.data.source.zju.ZjuImportService.TermOption(option.year, option.term),
            rememberCredentials = remember
        )

        _uiState.update { state ->
            when (result) {
                is SyncResult.Success -> state.withSyncSuccess(
                    userMessage = "同步完成：${result.courseCount} 门课程已更新" +
                        result.report.unlinkedTasksSuffix() +
                        result.examSuffix(),
                    closeDialog = true
                )
                is SyncResult.Failed -> state.withSyncFailure(result.failure)
            }
        }
    }

    fun syncWithSavedCredentials() = viewModelScope.launch {
        if (_uiState.value.isSyncing) return@launch
        if (!secureStorage.hasSavedCredentials()) {
            _uiState.update {
                it.copy(
                    isCloudAccountDialogOpen = true,
                    userMessage = "请先配置教务网学号与密码"
                )
            }
            return@launch
        }
        _uiState.update { it.copy(isSyncing = true, syncFailure = null) }
        val result = syncManager.syncWithSavedCredentials()
        _uiState.update { state ->
            when (result) {
                is SyncResult.Success -> state.withSyncSuccess(
                    userMessage = "同步完成：${result.courseCount} 门课程已更新" +
                        result.report.unlinkedTasksSuffix() +
                        result.examSuffix()
                )
                // 失败一律回到弹层里那张卡。早先这里只写了 userMessage，
                // 于是「在弹层里点立即同步 → 失败」这条最常见的路径上，
                // 弹层什么都不显示（Snackbar 画在 Scaffold 上，被弹层盖住），
                // 用户看到的唯一现象就是按钮转了一圈然后什么也没发生。
                is SyncResult.Failed -> state.withSyncFailure(result.failure, keepDialogOpen = true)
            }
        }
    }

    /**
     * 一次成功之后要落到 state 上的东西，**只有这一处**在写。
     *
     * ## 为什么要专门抽出来
     *
     * 因为这里出过一次 bug：成功时只回填了 `lastSyncTimestamp`，没回填
     * `lastSyncFailureKind`，而 `ScheduleSyncManager.markSyncSuccess` 明明已经把
     * 持久化的失败类别清掉了。内存里于是留着一份旧值 ——
     * 用户同步成功后再打开弹层，**「最近一次尝试失败：浙大教务系统异常」仍然红着**。
     *
     * 那个 bug 和上一次那个（漏设 `zjuError`）是同一类：**「失败时会更新哪些字段」
     * 没有唯一答案，就迟早有一处忘了**。所以成功也收敛成一个函数，
     * 三个字段（成功时间 / 尝试时间 / 失败类别）永远一起从存储刷新，
     * 谁都别想只更新其中一部分。
     *
     * [closeDialog] 为真时弹层是**代码**收的，不是用户点的「关闭」——
     * 所以接回引导也得在这里做（见 [closeCloudAccountDialogAfterSync]）。
     */
    private fun MainUiState.withSyncSuccess(
        userMessage: String,
        closeDialog: Boolean = false
    ): MainUiState {
        val base = copy(
            isSyncing = false,
            boundStudentId = secureStorage.getMaskedStudentId(),
            isRememberCredentials = secureStorage.isRememberCredentials(),
            lastSyncTimestamp = secureStorage.getLastSyncTimestamp(),
            lastSyncAttemptTime = secureStorage.getLastSyncAttemptTime(),
            // 成功过一次之后这里是 null：那条失败信息已经过期，不该再挂着吓人。
            lastSyncFailureKind = secureStorage.getLastSyncFailureKind(),
            syncFailure = null,
            userMessage = userMessage
        )
        // 收弹层 + 接回引导合成一步：分两次做的话，中间会有一瞬间「弹层没了、
        // 引导还没回来」，那一瞬间屏幕上什么都不剩。
        return if (closeDialog) base.closeCloudAccountDialogAfterSync() else base
    }

    /**
     * 把一次失败同时落到三处：**弹层里的卡**（能照着做）、**Snackbar 摘要**（弹层关掉后还在）、
     * **同步历史**（下次打开弹层仍能看到「上次那次没成」）。
     *
     * 凭据类的失败顺带把弹层切到输入态：用户已经停在这个页面上了，
     * 让ta再去点一次「修改账号/学期」才能修，是把「给出解法」和「提供入口」拆成了两步。
     */
    private fun MainUiState.withSyncFailure(
        failure: SyncFailure,
        keepDialogOpen: Boolean = true
    ): MainUiState {
        val needsEdit = failure.kind.needsCredentials
        val localLine = when {
            !failure.localDataIntact -> "本地课表已被这次同步更新过"
            failure.localCourseCount != null && failure.localCourseCount > 0 ->
                "本地 ${failure.localCourseCount} 门课程仍然照常可用"
            failure.localCourseCount == 0 -> "本地还没有课表数据"
            else -> null
        }
        return copy(
            isSyncing = false,
            isCloudAccountDialogOpen = keepDialogOpen || needsEdit,
            syncFailure = failure,
            lastSyncTimestamp = secureStorage.getLastSyncTimestamp(),
            lastSyncAttemptTime = secureStorage.getLastSyncAttemptTime(),
            lastSyncFailureKind = secureStorage.getLastSyncFailureKind(),
            userMessage = listOfNotNull(failure.headline(), localLine).joinToString("，")
        )
    }

    fun clearSavedAccount() {
        secureStorage.clearCredentials()
        _uiState.update {
            it.copy(
                boundStudentId = null,
                isRememberCredentials = false,
                syncFailure = null,
                userMessage = "已清除保存的凭据"
            )
        }
    }

    // ------------------------------------------------------------ 校历设置

    /**
     * 打开弹层。
     *
     * 「开弹层」与「开始读官方校历」必须落在**同一次 update** 里：分成两次的话，
     * 中间那一帧弹层看到的是 `preset = null && loading = false`，
     * 于是先闪一句「读不到官方校历」再变成「正在读取…」。
     * 读不到和没在读是两件事，不该用同一帧去表示。
     */
    fun openAcademicCalendarDialog() {
        _uiState.update {
            it.copy(
                isAcademicCalendarDialogOpen = true,
                isZjuPresetLoading = it.zjuPreset == null
            )
        }
        loadZjuPreset()
    }

    fun closeAcademicCalendarDialog() = _uiState.update {
        // 差异预览是一次性动作：关掉弹层时一并收起，否则下次打开会直接顶在
        // 上一次的确认界面上。
        it.copy(isAcademicCalendarDialogOpen = false, isCalendarDiffOpen = false, calendarDiff = null)
    }

    /**
     * 读当前可用的官方校历，给弹层单独显示。**不联网**（缓存 → 内置），秒开。
     *
     * 远程更新是**显式**点「检查更新」才发生的，不在开弹层这条路上 ——
     * 否则每开一次弹层都要等最多 15s 超时，而校历是天级变更的低频动作。
     *
     * 结果与 loading 在**同一次 update** 里落：只设 `isZjuPresetLoading = false` 而漏了
     * `zjuPreset`，界面上就会一直转圈；反过来只设结果不设 loading，转圈永远不停。
     * 成功与失败都不抛 —— 读不到是「这台机器上没这份数据」，
     * 该由弹层显示「官方校历不可用」，不该让开弹层这个动作失败。
     */
    private fun loadZjuPreset() = viewModelScope.launch {
        // 只按「有没有结果」判重，不按 loading：打开时已经把 loading 置 true 了，
        // 拿 loading 当「已经在读」的凭据会把这次读取自己挡在门外。
        if (_uiState.value.zjuPreset != null) return@launch
        val loaded = runCatching { calendarUpdates.loadOffline() }.getOrNull()
        val prefer = currentTermRef()
        val preset = loaded?.let {
            runCatching { zjuImportService.presetFrom(it.bundle, prefer, it.origin) }.getOrNull()
        }
        // 把这份配置里**所有**的学年学期一起摆出来：加新学期之后用户要能切过去，
        // 只自动选一的话新加的那期永远不会被摆出来，看着像"检查更新没生效"。
        val allTerms = loaded?.let {
            runCatching { zjuImportService.academicTermsIn(it.bundle) }.getOrDefault(emptyList())
        }.orEmpty()
        _uiState.update {
            it.copy(isZjuPresetLoading = false, zjuPreset = preset, zjuAvailableTerms = allTerms)
        }
    }

    /** 当前正在用的学期，作为"官方校历该摆哪一期"的偏好。 */
    private fun currentTermRef(): ZjuImportService.PreferredTerm? {
        val s = uiState.value.semester ?: return null
        return ZjuImportService.PreferredTerm(s.yearSpan, s.term.takeIf { it.isNotBlank() })
    }

    /**
     * 换一个学年学期看 —— 只影响弹层上"官方校历"那块显示哪一期，**不写库**。
     *
     * 加了新学期（同一学年多出春夏，或多了一个新学年）之后，用户要有个办法
     * 把它切过去看内容。真正落库仍然走「应用到本机校历」→ 差异 → 确认。
     */
    fun previewZjuTerm(term: AcademicTerm) = viewModelScope.launch {
        val loaded = runCatching { calendarUpdates.loadOffline() }.getOrNull() ?: return@launch
        val preset = runCatching {
            zjuImportService.presetFrom(
                loaded.bundle,
                ZjuImportService.PreferredTerm(term.yearSpan, term.season),
                loaded.origin
            )
        }.getOrNull()
        // 切看的动作不该把"上次检查到的待应用新版"清掉：那是另一次检查的结果。
        _uiState.update { it.copy(zjuPreset = preset) }
    }

    /**
     * 「检查更新」：联网拉一次远程配置，比 `lastUpdated`，可能写缓存。**不碰用户正在用的校历。**
     *
     * 结果与 [MainUiState.isCheckingCalendarUpdate] 必须落**同一次 update**，
     * 否则按钮会永远停在转圈状态（沿用 [loadZjuPreset] 那条教训）。
     *
     * 三个分支**语义互不重叠**，别把它们揉成一句话：
     * - [CalendarUpdateService.UpdateOutcome.Updated]：有新版 → 存进 `pendingPreset`，
     *   界面上出现「发现新版」，等用户看差异。**这时已经把远程那份写进缓存了**，
     *   所以下次开弹层看到的就是新版；但仍要用户确认才落到库里。
     * - `UpToDate`：确实拉到过远程，且不比缓存新。
     * - `Failed`：拉不到或内容坏了。**绝不显示成「已是最新」** ——
     *   那等于骗用户，而恰恰是网络受限时最需要说实话的时候。
     */
    fun checkCalendarUpdate() = viewModelScope.launch {
        _uiState.update { it.copy(isCheckingCalendarUpdate = true) }

        when (val outcome = runCatching { calendarUpdates.checkForUpdate() }.getOrElse {
            CalendarUpdateService.UpdateOutcome.Failed(it.message ?: "检查失败")
        }) {
            is CalendarUpdateService.UpdateOutcome.Updated -> {
                val prefer = currentTermRef()
                val preset = runCatching {
                    zjuImportService.presetFrom(outcome.bundle, prefer, CalendarOrigin.REMOTE)
                }.getOrNull()
                val allTerms = runCatching {
                    zjuImportService.academicTermsIn(outcome.bundle)
                }.getOrDefault(emptyList())
                _uiState.update {
                    it.copy(
                        isCheckingCalendarUpdate = false,
                        pendingPreset = preset,
                        zjuAvailableTerms = allTerms,
                        userMessage = if (preset == null) {
                            "校历已更新，但这一期解析不出来，没有可应用的内容"
                        } else {
                            "发现新版校历（${preset.versionLabel ?: "未知版本"}），可查看差异后应用"
                        }
                    )
                }
            }

            is CalendarUpdateService.UpdateOutcome.UpToDate -> _uiState.update {
                it.copy(
                    isCheckingCalendarUpdate = false,
                    userMessage = "官方校历已是最新（版本 ${outcome.version?.let(::formatVersion) ?: "未知"}）"
                )
            }

            is CalendarUpdateService.UpdateOutcome.Failed -> _uiState.update {
                it.copy(isCheckingCalendarUpdate = false, userMessage = "检查更新失败：${outcome.reason}")
            }
        }
    }

    /**
     * 算「应用 [MainUiState.pendingPreset] 或 [MainUiState.zjuPreset] 会变什么」，打开差异预览。
     *
     * **差异是用当前库里的值算的，不是用上一次拉到的值** —— 用户可能在
     * 上一次预览之后又手改过校历，界面上摆的必须是此刻真会发生的变化。
     */
    fun previewPendingPreset() = viewModelScope.launch {
        val target = _uiState.value.pendingPreset ?: _uiState.value.zjuPreset
        if (target == null) {
            _uiState.update { it.copy(userMessage = "没有可应用的官方校历") }
            return@launch
        }
        val current = CalendarSnapshot.of(
            semester = uiState.value.semester,
            noClassDays = uiState.value.noClassDays,
            makeupDays = uiState.value.makeupDays
        )
        val diff = CalendarDiffCalculator.compute(current, target.toSnapshot())
        _uiState.update {
            it.copy(
                pendingPreset = target,
                calendarDiff = diff,
                isCalendarDiffOpen = true,
                userMessage = if (diff.isEmpty) "与当前校历没有差异" else null
            )
        }
    }

    fun dismissCalendarDiff() =
        _uiState.update { it.copy(isCalendarDiffOpen = false, calendarDiff = null) }

    /**
     * 确认应用官方校历。
     *
     * 落库走的是与手动保存**同一条**路径（[saveAcademicCalendar]），
     * 语义是全量替换停课与补课 —— 用户在差异预览里已经看过会被删掉什么了。
     *
     * **不动作息表**：官方配置不带作息，刻意只换学期起止与停课 / 补课。
     * 作息由用户单独维护，官方那份的作息是硬编码在 app 里的另一份常量，
     * 混进来会让「我明明设过 13 节」这类配置被悄悄改掉。
     *
     * `periods` 传空 → [AcademicCalendarRepository.saveCalendar] 的
     * `replacePeriods` 为 false，作息表原样保留。
     */
    fun confirmApplyPreset() = viewModelScope.launch {
        val pending = _uiState.value.pendingPreset ?: _uiState.value.zjuPreset ?: return@launch
        val periods = container.calendarRepository.periodsOnce()

        calendarRepo.saveCalendar(
            semester = SemesterEntity(
                name = pending.label,
                yearSpan = pending.yearSpan,
                term = AcademicCalendarRepository.seasonOf(pending.label),
                startEpochDay = pending.startEpochDay,
                firstMondayEpochDay = pending.firstMondayEpochDay,
                endEpochDay = pending.endEpochDay,
                totalWeeks = pending.totalWeeks,
                // 节数跟着**实际保留的作息表**走，不是官方那份里带的数字。
                periodsPerDay = periods.size
            ),
            periods = emptyList(),
            noClass = pending.noClassDays,
            makeup = pending.makeupDays,
            replacePeriods = false,
            replaceNoClass = true,
            replaceMakeup = true
        )
        courseRepo.clampSlotWeeksTo(pending.totalWeeks)
        refreshWidgets()

        _uiState.update {
            it.copy(
                // 关弹层：与手动保存那条路径保持一致。
                // 留着的话用户会停在一个已经落库的表单前，不知道该干什么。
                isAcademicCalendarDialogOpen = false,
                isCalendarDiffOpen = false,
                calendarDiff = null,
                pendingPreset = null,
                // 应用之后官方那块就与本机一致了，没有"待应用"这回事。
                zjuPreset = pending.copy(origin = CalendarOrigin.CACHED),
                userMessage = "本机校历已更新至 ${pending.versionLabel ?: "官方版本"}"
            )
        }
    }

    /** `20260917` → `2026-09-17`。 */
    private fun formatVersion(v: Int): String =
        "%04d-%02d-%02d".format(v / 10000, v / 100 % 100, v % 100)

    fun saveAcademicCalendar(
        semester: SemesterEntity?,
        periods: List<com.example.data.local.TimetablePeriodEntity>,
        noClassDays: List<NoClassDayEntity>,
        makeupDays: List<MakeupDayEntity>
    ) = viewModelScope.launch {
        calendarRepo.saveCalendar(
            semester = semester,
            periods = periods,
            noClass = noClassDays,
            makeup = makeupDays,
            replacePeriods = periods.isNotEmpty(),
            // 弹层里展示的就是已存的全部条目，保存即整体替换 —— 用户删掉的那些要真的消失
            replaceNoClass = true,
            replaceMakeup = true
        )
        semester?.let { courseRepo.clampSlotWeeksTo(it.totalWeeks) }
        refreshWidgets()
        closeAcademicCalendarDialog()
        _uiState.update { it.copy(userMessage = "学期校历已保存") }
    }

    // ------------------------------------------------------------ 学在绍大（校内校历网页导入）

    fun openUsxDialog() {
        _uiState.update {
            it.copy(isUsxDialogOpen = true, usxError = null)
        }
    }

    fun closeUsxDialog() {
        _uiState.update {
            it.copy(isUsxDialogOpen = false, usxError = null)
        }
    }

    /**
     * 改「学在绍大」里的链接输入框。
     *
     * 改了链接就把上次解析结果一起丢掉：那些学期卡片属于**上一个网址**，
     * 留在屏幕上会和「这次还没读」混在一起 —— 用户会以为卡片是新链接读出来的，
     * 直接点导入就把别的学校的学期写进去了。
     */
    fun setUsxUrl(url: String) {
        _uiState.update { it.copy(usxUrl = url, usxError = null, usxCalendar = null) }
    }

    /**
     * 读取用户填的校历网页并解析。成功把结果放进 [MainUiState.usxCalendar] 展示，
     * 失败原因放进 [MainUiState.usxError] —— 都不抛异常，弹层里显示得出来。
     */
    fun fetchUsxCalendar() = viewModelScope.launch {
        val url = _uiState.value.usxUrl
        // 一开始读就把旧结果清掉：读取要几秒，这几秒里屏幕上还挂着上一份结果的话，
        // 用户会当成这次读出来的。读失败后也不该留着旧卡片。
        _uiState.update { it.copy(isUsxLoading = true, usxError = null, usxCalendar = null) }
        when (val result = withContext(Dispatchers.IO) { container.usxCalendarSource.load(url) }) {
            is com.example.data.source.usx.UsxCalendarSource.Result.Success ->
                _uiState.update { it.copy(isUsxLoading = false, usxCalendar = result.calendar, usxError = null) }
            is com.example.data.source.usx.UsxCalendarSource.Result.Failure ->
                _uiState.update { it.copy(isUsxLoading = false, usxError = result.reason) }
        }
    }

    /**
     * 把解析出的某个学期导入本机：学期起止与周数落库，作息表按学校的 11 节替换。
     * 用户已有的停课 / 补课日不动（replace = false）——网页里没有这些，不能清掉。
     */
    fun importUsxTerm(term: com.example.data.source.usx.UsxTerm) = viewModelScope.launch {
        val periods = _uiState.value.usxCalendar?.periods.orEmpty().map {
            com.example.data.local.TimetablePeriodEntity(
                period = it.period,
                startMinute = it.startMinute,
                endMinute = it.endMinute,
                section = it.section
            )
        }
        val semester = com.example.data.local.SemesterEntity(
            name = term.name,
            yearSpan = term.yearSpan,
            term = term.term,
            startEpochDay = term.startEpochDay,
            firstMondayEpochDay = term.firstMondayEpochDay,
            endEpochDay = term.endEpochDay,
            totalWeeks = term.totalWeeks,
            periodsPerDay = periods.size.coerceAtLeast(1)
        )
        withContext(Dispatchers.IO) {
            calendarRepo.saveCalendar(
                semester = semester,
                periods = periods,
                noClass = emptyList(),
                makeup = emptyList(),
                replacePeriods = periods.isNotEmpty(),
                replaceNoClass = false,
                replaceMakeup = false
            )
        }
        courseRepo.clampSlotWeeksTo(term.totalWeeks)
        refreshWidgets()
        _uiState.update {
            it.copy(
                isUsxDialogOpen = false,
                userMessage = "已导入「${term.name}」· ${term.totalWeeks} 周，作息 ${periods.size} 节"
            )
        }
    }

    // ------------------------------------------------------------ 自定义壁纸

    fun openWallpaperDialog() {
        _uiState.update { it.withWallpaperOpen() }
    }

    /** 打开壁纸弹层时的状态变化。见 [withAddCourseOpen] 的说明。 */
    private fun MainUiState.withWallpaperOpen() = copy(isWallpaperDialogOpen = true)

    fun closeWallpaperDialog() {
        _uiState.update { it.copy(isWallpaperDialogOpen = false).resumeOnboardingIfTargetDone() }
    }

    fun applyCustomWallpaper(uri: Uri, contentResolver: ContentResolver) {
        viewModelScope.launch {
            val path = wallpaperRepo.setCustomWallpaperFromUri(uri, contentResolver)
            if (path != null) {
                _uiState.update { it.copy(userMessage = "已应用自定义壁纸") }
            } else {
                _uiState.update { it.copy(userMessage = "导入壁纸失败，请重试") }
            }
        }
    }

    fun applyPresetWallpaper(presetId: String) {
        wallpaperRepo.setPresetWallpaper(presetId)
        _uiState.update { it.copy(userMessage = "已应用预设壁纸") }
    }

    fun resetToDefaultWallpaper() {
        wallpaperRepo.resetToDefault()
        _uiState.update { it.copy(userMessage = "已恢复默认壁纸") }
    }

    fun setWallpaperDimOpacity(opacity: Float) {
        wallpaperRepo.setDimOpacity(opacity)
    }

    fun setWallpaperSoftFocus(value: Float) {
        wallpaperRepo.setSoftFocus(value)
    }

    // ------------------------------------------------------------ 上手引导

    /**
     * 「一键生成待办」开没开。
     *
     * 两处入口（引导里那一步、「更多」抽屉里那个开关）都走这一条路，
     * 写进偏好、也立刻反映到界面上（顶栏那颗 ✨、抽屉里那两行规则、
     * 引导走哪套清单）。
     *
     * **关掉不会删掉已经生成的待办**：那些是用户自己的数据，
     * 开关只管「要不要有这个功能」。
     */
    fun setQuickGenerateEnabled(enabled: Boolean) {
        quickGeneratePref.isEnabled = enabled
        _uiState.update { it.copy(isQuickGenerateEnabled = enabled) }
    }

    /**
     * 「完成待办前要不要确认」开没开。
     *
     * 写进偏好、也立刻反映到界面上（设置页里那颗开关）。
     *
     * **关掉只是不再问**：已经完成的待办不受影响，也不会被改回来 ——
     * 这个开关管的是「接下来勾的那一下要不要问」，不是回滚数据。
     */
    fun setTaskCompleteConfirmEnabled(enabled: Boolean) {
        taskCompleteConfirmPref.isEnabled = enabled
        _uiState.update { it.copy(isTaskCompleteConfirmEnabled = enabled) }
    }

    /**
     * 天气块最后一行用国标还是美国 AQI。
     *
     * 只改显示，**不重新联网**：两套数都已经在下一次拉到的 weather.json 里；
     * 旧缓存里可能只有其中一套，那就按选中那套显示（缺了就不画这一段），
     * 不回退到另一套。
     */
    fun setAqiStandard(standard: AqiStandard) {
        aqiStandardPref.standard = standard
        _uiState.update { it.copy(aqiStandard = standard) }
    }

    /** 打开「天气」设置弹层（AQI 口径 / 天气源 / 所在城市）。 */
    fun openWeatherDialog() {
        _uiState.update { it.copy(isWeatherDialogOpen = true) }
    }

    fun setWeatherDialogOpen(isOpen: Boolean) {
        _uiState.update { it.copy(isWeatherDialogOpen = isOpen) }
    }

    /** 切换天气源。切换后按新源重建服务并重新拉一次。 */
    fun setWeatherSourceKind(kind: WeatherSourceKind) {
        weatherPref.sourceKind = kind
        _uiState.update { it.copy(weatherSourceKind = kind) }
        rebuildWeatherAndReload()
    }

    /** 切换所在城市（名字 + 坐标成对写入偏好）。 */
    fun setWeatherCity(location: WeatherLocation) {
        weatherPref.location = location
        _uiState.update { it.copy(weatherLocation = location) }
        rebuildWeatherAndReload()
    }

    /** 偏好变了：按当前源与城市重建服务，然后重新拉一次天气。 */
    private fun rebuildWeatherAndReload() {
        // 旧缓存属于旧源 / 旧城市：先清掉，免得命中后只改地名、温度还是旧那一份。
        container.clearWeatherCache()
        currentWeatherService = container.buildWeatherService(
            weatherPref.sourceKind,
            weatherPref.location
        )
        viewModelScope.launch { loadWeather() }
    }

    /** 打开「学在浙大」配置弹层（抽屉那一行合并入口）。 */
    fun openZjuConfigDialog() {
        _uiState.update { it.copy(isZjuConfigDialogOpen = true) }
    }

    fun setZjuConfigDialogOpen(isOpen: Boolean) {
        _uiState.update { it.copy(isZjuConfigDialogOpen = isOpen) }
    }

    /**
     * 未绑定凭据时，是否不再主动弹出快速登录提示。
     *
     * 关掉之后，刷新失败只会给一句 Snackbar 提示，不再把登录弹窗顶上来。
     */
    fun setZjuSuppressLoginPrompt(suppressed: Boolean) {
        zjuPref.suppressLoginPrompt = suppressed
        _uiState.update { it.copy(isQuickLoginPromptSuppressed = suppressed) }
    }

    /** 总览主卡背面的学在浙大待办卡片是否显示。 */
    fun setShowDashboardCourseTodo(visible: Boolean) {
        zjuPref.showDashboardCard = visible
        _uiState.update { it.copy(isCoursesTodoDashboardVisible = visible) }
    }

    /**
     * 手动检查 App 有没有新版本。
     *
     * **只在用户点「检查更新」时才联网**：开机自动查等于每次启动都欠一次网络请求，
     * 而多数时候什么也不会发生 —— 用户要的是「我想知道的时候能问一句」。
     *
     * 结果有三种，**不能混**：
     *
     * - 已是最新 → 一句提示。
     * - 有新版 → 弹窗，把用户送到发布页（那里有下载地址）。
     * - 没查成 → 明确说失败。**绝不说成「已是最新」** ——
     *   网络受限时那正是最需要说实话的时候。
     */
    fun checkAppUpdate() = viewModelScope.launch {
        // 连点两下「检查」时，后一次直接忽略：两次请求的结果可能先后到达，
        // 而先到的那个未必是新的那个。
        if (_uiState.value.isCheckingAppUpdate) return@launch

        _uiState.update { it.copy(isCheckingAppUpdate = true) }
        val result = runCatching { appUpdateChecker.check() }
            .getOrElse { AppUpdateChecker.Result.Failed(it.message ?: "检查失败") }

        _uiState.update {
            when (result) {
                is AppUpdateChecker.Result.UpToDate -> it.copy(
                    isCheckingAppUpdate = false,
                    userMessage = "已是最新版本 v${result.latestVersion}"
                )
                is AppUpdateChecker.Result.UpdateAvailable -> it.copy(
                    isCheckingAppUpdate = false,
                    appUpdateAvailable = AppUpdateAvailable(result.latestVersion)
                )
                is AppUpdateChecker.Result.Failed -> it.copy(
                    isCheckingAppUpdate = false,
                    userMessage = "检查更新失败：${result.reason}"
                )
            }
        }
    }

    /**
     * 关掉「发现新版本」弹层。
     *
     * 用户点「稍后」时调用 —— **不当作「以后别提醒」**：他没说不提醒，
     * 只是这一次不想被打断。
     */
    fun dismissAppUpdate() = _uiState.update { it.copy(appUpdateAvailable = null) }

    /**
     * 引导从**上次停住的那一步**接着看，停在哪一步。
     *
     * 存的是目标的**名字**（见 [OnboardingRepository.currentTarget]）：
     * 引导的步骤数会随「一键生成待办」这个开关变，序号认不准。
     *
     * 老版本存的是序号 —— 那时引导固定六步、顺序不变，
     * 按 [GuideTarget.legacyOrderBeforeToggle] 换算成目标名。
     */
    private fun resolveOnboardingResumeTarget(): GuideTarget {
        onboardingRepo.currentTarget?.let { name ->
            GuideTarget.entries.firstOrNull { it.name == name }?.let { return it }
            // 存的是**名字**，所以老设备上还可能留着**已经从引导里去掉**的那一步
            // （「HERO_FLIP_CARD」= 总览页主卡翻面）。认不得这个名字就等于
            // 把他推回第 1 步 —— 白看一遍。落到新的最后一步就好。
            GuideTarget.retiredTargetNames[name]?.let { return it }
        }
        // 进度**从没按新格式记过** = 这个键还没被写过 = 这台设备上的进度
        // 还是老版本那个序号（那时引导固定六步、顺序不变）→ 按老顺序换算。
        //
        // 但如果新格式记过了、记的是「从头看」（走完 / 跳过），
        // 那就是从头看：不能又回落到那个早就过期的老序号。
        if (!onboardingRepo.hasTargetProgress) {
            val legacy = onboardingRepo.legacyCurrentStep
            return GuideTarget.legacyOrderBeforeToggle.getOrNull(legacy) ?: GuideTarget.ZJU_SYNC
        }
        return GuideTarget.ZJU_SYNC
    }

    /**
     * 打开引导。
     *
     * 从**上次停住的那一步**接着看，而不是每次都从头开始：
     * 引导现在是可以暂停的（去看看某个功能，做完再回来接着讲），
     * 停在哪就是停在哪 —— 从头再推一遍，等于把用户刚看过的东西又推一次。
     *
     * 走完或跳过的那一趟会把进度清掉，所以「重看一遍」和「接着看」
     * 用的是同一个位置：没走完就接着看，走完了就从头看。
     */
    fun openOnboardingGuide() {
        val target = resolveOnboardingResumeTarget()
        _uiState.update {
            it.copy(
                isOnboardingGuideOpen = true,
                onboardingTarget = target,
                onboardingAwaitingTarget = null,
                onboardingResumed = false
            )
        }
    }

    /**
     * 关掉引导。
     *
     * **跳过**（以及返回键、点外面）算「这一趟到此为止」：记下「看过」，
     * 下次冷启动不该再弹一次打断他。进度清掉 —— 这一趟没走完，
     * 下次从设置页进来是「重看一遍」，从头开始。
     */
    fun closeOnboardingGuide() {
        onboardingRepo.hasSeenOnboarding = true
        onboardingRepo.currentTarget = null
        _uiState.update {
            it.copy(
                isOnboardingGuideOpen = false,
                onboardingAwaitingTarget = null,
                onboardingResumed = false
            )
        }
    }

    /**
     * 下一步；已经是最后一步就走完这一趟（记「看过」并把进度清掉）。
     *
     * 走的是**当前看得见的那套清单**：一键生成关着时是三步，
     * 从「开关」那一步按下会直接落到「壁纸」（那三步不出现）；
     * 开着时是五步。
     */
    fun advanceOnboardingStep() {
        val next = nextVisibleGuideTarget(_uiState.value.onboardingTarget, quickGeneratePref.isEnabled)
        if (next == null) {
            onboardingRepo.hasSeenOnboarding = true
            onboardingRepo.currentTarget = null
            _uiState.update {
                it.copy(
                    isOnboardingGuideOpen = false,
                    onboardingTarget = GuideTarget.ZJU_SYNC,
                    onboardingAwaitingTarget = null,
                    onboardingResumed = false
                )
            }
        } else {
            onboardingRepo.currentTarget = next.name
            _uiState.update { it.copy(onboardingTarget = next, onboardingResumed = false) }
        }
    }

    /**
     * 「去看看」：把引导**暂停**在这里，打开那个功能。
     *
     * ## 暂停，不是关闭
     *
     * 收掉引导就把用户一个人扔在目标功能里了 —— 他还欠着几页没看，
     * 收掉等于让他自己记着「我刚才看到第几步了」。所以这里只**暂停**：
     * 目标功能做完、弹层关掉之后，引导自己接回来（见
     * [resumeOnboardingIfTargetDone]）。
     *
     * 顺带：「去看看」不再算「看过」。空态的条件还在（他可能没同步成功），
     * 下次冷启动引导该回来还得回来。
     *
     * ## 为什么收掉而不是叠在上面
     *
     * 叠着的话弹层的遮罩会叠着引导的遮罩，背后被压两遍，玻璃面也就糊了；
     * 两张面板还会重叠成一堆。收掉（暂停）等目标做完再接回来，
     * 全程同一时刻只有一层。
     *
     * ## 为什么一次更新里做完两件事
     *
     * 「关掉引导 + 记下在等谁」和「打开目标」必须发生在**同一次状态更新**里：
     * 分两次的话，中途会有一瞬间既「引导开着」又「目标开着」，
     * 两层遮罩与两张面板撞在一起 —— 正是上面要避免的那一幕。
     *
     * ## 落点只管「打开哪个弹层」
     *
     * 别在这里挑课程：课程列表是**仓库来的**字段，只存在于合成后的 `uiState` 里，
     * raw 的 `_uiState` 那份永远是空的 —— 读它不报错，只是「没有课」，
     * 于是「挑一门课」这种分支会被悄悄走成另一条。
     * 要课程就取 `uiState.value`。
     */
    fun openOnboardingTarget(target: GuideTarget) {
        when (target) {
            // ----------------------------------------------------------------
            // 「生成本周待办」：落点是**预览弹层**，而它是**异步**造的
            // （要读校历、课程与规则），不能像别的目标那样一次更新里开完。
            //
            // 做法：先把引导收起来，再去开弹层。两件事分开做的原因见上面
            // 「为什么一次更新里做完两件事」—— 但这里不是「同一瞬间两层遮罩」，
            // 而是「弹层开不起来」：那种情况下必须把引导**放回来**，
            // 否则用户点了个按钮、界面上一件事都没发生，人还欠着几页没看。
            //
            // 「在等谁」要等弹层**真的开起来**才记：记早了的话，
            // 在那几十毫秒里关掉别的弹层会把引导提前拽回来。
            // ----------------------------------------------------------------
            GuideTarget.WEEK_TASK_GENERATION -> {
                _uiState.update {
                    it.copy(
                        isOnboardingGuideOpen = false,
                        onboardingAwaitingTarget = null,
                        onboardingResumed = false
                    )
                }
                viewModelScope.launch {
                    if (openQuickGenerateWeekDialogNow()) {
                        _uiState.update {
                            it.copy(onboardingAwaitingTarget = GuideTarget.WEEK_TASK_GENERATION)
                        }
                    } else {
                        // 开不出来（没配校历 / 今天不在学期内）：原因已经写在
                        // userMessage 里了，这里把引导放回原处。
                        _uiState.update { it.copy(isOnboardingGuideOpen = true) }
                    }
                }
                return
            }
            // ----------------------------------------------------------------
            // 「一键生成待办」这个开关：按下去是**打开这个功能**，不是去某个地方。
            //
            // 所以这里既不收引导（那是「去看看」的收法），也不记「在等谁」
            // （没有弹层可等）。功能一开，可见步骤就从四步变成六步，
            // 而引导正停在的那一步（开关那一步）随之不在清单里了 ——
            // 它会落到**它后面第一个看得见的**步骤上，也就是「课程分类」。
            // 引导不暂停、也不跳步，只是把用户领到该配规则的地方。
            // ----------------------------------------------------------------
            GuideTarget.QUICK_GENERATE_TOGGLE -> {
                setQuickGenerateEnabled(true)
                // 开启之后引导落在**课程分类**（那一组规则步骤的第一步）。
                // 显式写下来，而不是靠「开关那一步不见了 → 往后找一步」那条回退规则
                // 现算：这样这一趟的进度在进程被杀之后也接得上。
                onboardingRepo.currentTarget = GuideTarget.COURSE_CATEGORY.name
                _uiState.update {
                    it.copy(
                        onboardingTarget = GuideTarget.COURSE_CATEGORY,
                        onboardingResumed = false
                    )
                }
                return
            }
            else -> {
                _uiState.update { state ->
                    val opened = when (target) {
                        GuideTarget.ZJU_SYNC -> state.withCloudAccountOpen()
                        GuideTarget.COURSE_CATEGORY -> state.withCourseCategoryOpen()
                        GuideTarget.LINKAGE_RULES -> state.withCategoryRulesOpen()
                        GuideTarget.WALLPAPER -> state.withWallpaperOpen()
                        // 上面三个已经各自 return 了，走不到这里。
                        GuideTarget.WEEK_TASK_GENERATION -> state
                        GuideTarget.QUICK_GENERATE_TOGGLE -> state
                    }
                    opened.copy(
                        isOnboardingGuideOpen = false,
                        onboardingAwaitingTarget = target,
                        onboardingResumed = false
                    )
                }
            }
        }
    }

    /**
     * 刷新学在浙大待办事项。
     * [silent] 为 true 时代表启动静默刷新，不主动弹出成功/失败 Snackbar。
     */
    fun refreshCoursesTodos(silent: Boolean = false) {
        val studentId = secureStorage.getStudentId()
        val password = secureStorage.getPassword()
        if (studentId.isNullOrBlank() || password.isNullOrBlank()) {
            if (!silent) {
                _uiState.update {
                    it.copy(
                        userMessage = "未保存浙大统一身份认证凭据，请先绑定",
                        // 用户在学在浙大配置里关掉了登录提示：只给文字，不再顶出弹窗。
                        isQuickZjuLoginDialogOpen = !it.isQuickLoginPromptSuppressed
                    )
                }
            }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isCoursesTodoLoading = true, coursesTodoError = null) }
            try {
                val todos = zjuCoursesClient.fetchTodos(studentId, password)
                val now = System.currentTimeMillis()
                coursesTodoCache.save(todos, now)
                _uiState.update {
                    it.copy(
                        coursesTodoList = todos,
                        coursesTodoLastUpdated = now,
                        isCoursesTodoLoading = false,
                        coursesTodoError = null,
                        userMessage = if (!silent) "学在浙大待办已更新（共 ${todos.size} 项）" else it.userMessage
                    )
                }
            } catch (e: Exception) {
                val msg = e.message ?: "刷新学在浙大待办失败"
                _uiState.update {
                    it.copy(
                        isCoursesTodoLoading = false,
                        coursesTodoError = msg,
                        userMessage = if (!silent) msg else it.userMessage
                    )
                }
            }
        }
    }

    fun setQuickZjuLoginDialogOpen(isOpen: Boolean) {
        _uiState.update { it.copy(isQuickZjuLoginDialogOpen = isOpen) }
    }

    // ------------------------------------------------ 学在浙大待办详情

    /**
     * 点开一张学在浙大待办小卡：打开详情弹层，同时去拉那条作业的说明与附件。
     *
     * 说明与附件**不在列表里**：列表那份是离线缓存的（只有标题、课程、截止），
     * 而正文每次刷新都可能变，缓存一份陈旧的正文比不缓存更糟。
     */
    fun inspectCoursesTodo(item: CoursesTodoItem) {
        _uiState.update {
            it.copy(
                inspectingCoursesTodo = item,
                coursesTodoDetail = null,
                coursesTodoDetailError = null,
                isCoursesTodoDetailLoading = true
            )
        }
        viewModelScope.launch {
            try {
                val detail = loadCoursesTodoDetail(item)
                _uiState.update {
                    it.copy(coursesTodoDetail = detail, isCoursesTodoDetailLoading = false)
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isCoursesTodoDetailLoading = false,
                        coursesTodoDetailError = e.message ?: "获取作业详情失败"
                    )
                }
            }
        }
    }

    fun closeCoursesTodoDetail() = _uiState.update {
        it.copy(
            inspectingCoursesTodo = null,
            coursesTodoDetail = null,
            coursesTodoDetailError = null,
            isCoursesTodoDetailLoading = false
        )
    }

    /**
     * 把这条学在浙大作业加进 MiuList：生成草稿并打开待办编辑弹层。
     *
     * 走编辑弹层而不是直接存：名称、截止、备注、关联课程都是**搬过来的**，
     * 用户多半还要改一改（比如把截止提前一天）。直接存的话这些改动就没处改了。
     */
    fun addCoursesTodoToMiuList(item: CoursesTodoItem) {
        // 课程表读 [uiState]，**不读 [_uiState]**。
        //
        // `_uiState` 只是「一次性动作」的载体（弹层开关、userMessage），
        // **数据库派生的字段一个都不写它** —— `courses` 只存在于 `uiState`
        // 这条 combine 的结果里（见上面 `uiState` 的定义）。
        // 于是读 `_uiState.value.courses` 拿到的是**恒为空的默认表**：
        // `matchCourse` 拿空表去比，必然对不上，搬过来的待办就一直是「未关联」。
        //
        // 这个坑特别难自己发现，因为**同一个弹窗上方的课程色圆点是对的** ——
        // 那边读的是界面的 state（combine 的结果），于是看起来「明明匹配上了」，
        // 点进去却没挂上课程。同一门课，两处读的是两份状态。
        //
        // 作业说明仍然读 `_uiState`：它是「一次性动作」带出来的（见 `inspectCoursesTodo`），
        // 不经数据库那条流，两边读的是同一份值。
        val draft = buildCoursesTodoDraft(
            item = item,
            detail = _uiState.value.coursesTodoDetail,
            courses = uiState.value.courses
        )
        _uiState.update {
            it.copy(
                inspectingCoursesTodo = null,
                coursesTodoDetail = null,
                coursesTodoDetailError = null,
                isCoursesTodoDetailLoading = false,
                taskEditor = TaskEditorTarget(
                    task = draft,
                    preselectedCourseId = draft.courseId.takeIf { id -> id != TaskEntity.UNLINKED_COURSE_ID },
                    // 存好之后记一笔「这条已经加过了」，挡住重复添加。
                    sourceCoursesTodoId = item.id
                )
            )
        }
    }

    /**
     * 拉一条作业详情。
     *
     * 会话没了就用已保存的凭据重建一次再试 —— 用户不该为了看一条作业
     * 再输一次密码。
     */
    private suspend fun loadCoursesTodoDetail(item: CoursesTodoItem): CoursesTodoDetail {
        val activityId = item.id
        return try {
            zjuCoursesClient.fetchTodoDetail(activityId)
        } catch (e: ZjuException) {
            if (e.kind != ZjuFailureKind.SESSION) throw e
            val studentId = secureStorage.getStudentId()
            val password = secureStorage.getPassword()
            if (studentId.isNullOrBlank() || password.isNullOrBlank()) throw e
            zjuCoursesClient.login(studentId, password)
            zjuCoursesClient.fetchTodoDetail(activityId)
        }
    }

    fun saveZjuCredentialsAndSyncTodos(studentId: String, password: String) {
        if (studentId.isBlank() || password.isBlank()) {
            _uiState.update { it.copy(userMessage = "学号与密码不能为空") }
            return
        }
        secureStorage.saveCredentials(studentId, password, remember = true)
        _uiState.update {
            it.copy(
                boundStudentId = secureStorage.getMaskedStudentId(),
                isRememberCredentials = true,
                isQuickZjuLoginDialogOpen = false,
                userMessage = "已保存浙大统一身份认证凭据"
            )
        }
        refreshCoursesTodos(silent = false)
    }
}

/**
 * 数据变化 → 重排本地闹钟之间的防抖窗口。
 *
 * 一次同步会连续改课程、时段、开课周次、考试四张表；600ms 足以把它们收成一次重排，
 * 又短到用户勾完待办、切到后台之前就已经注销了旧闹钟。
 */
private const val REMINDER_RESCHEDULE_DEBOUNCE_MILLIS = 600L

class MainViewModelFactory(
    private val container: AppContainer
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(MainViewModel::class.java)) {
            return MainViewModel(container) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}

/**
 * 同步成功后追加的一句：有多少条待办因为所属课程被换掉而落进了「未关联课程」。
 *
 * 这件事不该只有用户自己在清单里翻到才发现 —— 静默改挂一批待办的归属，
 * 不说出来就等于让用户自己怀疑数据是不是坏了。没有待办被动过时返回空串。
 */
private fun ImportReport.unlinkedTasksSuffix(): String =
    if (tasksUnlinked > 0) "；$tasksUnlinked 条待办已移入「未关联课程」" else ""

/**
 * 同步成功后追加的一句：这次同步到了几场考试。
 *
 * ## 为什么要单独说一句，而不是混进「N 门课程已更新」
 *
 * 考试是**独立于课表**的一份数据（另一个接口、另一张表）。
 * 混进课程那一句里，用户会以为「课程 = 课表 + 考试」，
 * 于是看不到考试时去检查课表 —— 而真正的原因往往是「学校还没安排座位表」。
 *
 * ## 两种「0」要分清
 *
 * - 没拉到考试（[SyncResult.Success.examError] 非空）：**如实说没拉到**，
 *   别让用户以为是「一场考试都没有」；
 * - 拉到了但确实是 0 场：学校还没到考试季，这是正常状态，不提。
 */
private fun SyncResult.Success.examSuffix(): String = when {
    examCount > 0 -> "；同步到 $examCount 场考试"
    examError != null -> "；考试没拉到（$examError）"
    else -> ""
}
