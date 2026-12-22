package com.example.data.di

import android.content.Context
import com.example.data.calendar.AppZone
import com.example.data.calendar.CalendarCache
import com.example.data.codec.JsonScheduleCodec
import com.example.data.codec.ScheduleCodec
import com.example.data.local.AppDatabase
import com.example.data.model.CategoryRule
import com.example.data.model.CourseCategory
import com.example.data.recurring.RecurringTaskGenerator
import com.example.data.repository.AcademicCalendarRepository
import com.example.data.repository.RecurringRuleRepository
import com.example.data.repository.AqiStandardPreference
import com.example.data.repository.CourseRepository
import com.example.data.repository.ExamRepository
import com.example.data.repository.OnboardingRepository
import com.example.data.repository.QuickGeneratePreference
import com.example.data.repository.ScheduleSettingsRepository
import com.example.data.repository.TaskCompleteConfirmPreference
import com.example.data.repository.TaskRepository
import com.example.data.repository.TaskTypeRepository
import com.example.data.repository.WallpaperRepository
import com.example.data.repository.WeatherPreference
import com.example.data.repository.WeatherSourceKind
import com.example.data.repository.ZjuPreference
import com.example.data.source.zju.CalendarUpdateService
import com.example.data.source.zju.CoursesTodoCache
import com.example.data.source.zju.ZjuCalendarSource
import com.example.data.source.zju.ZjuCoursesClient
import com.example.data.source.local.LocalDocumentImporter
import com.example.data.source.zju.ZjuImportService
import com.example.data.source.weather.DailyWeather
import com.example.data.source.weather.seniverse.SeniverseWeatherSource
import com.example.data.source.weather.openmeteo.OpenMeteoWeatherSource
import com.example.data.source.weather.WeatherCache
import com.example.data.source.weather.WeatherLocation
import com.example.data.source.weather.WeatherService
import com.example.data.security.SecureAccountStorage
import com.example.data.sync.ScheduleSyncManager
import com.example.data.sync.web.WebSyncService
import com.example.data.transfer.ScheduleExportService
import com.example.data.transfer.ScheduleImportService
import com.example.data.update.AppUpdateChecker
import com.example.data.validate.ScheduleBundleValidator
import com.example.data.webdav.OkHttpWebDavClient
import com.example.data.webdav.WebDavClient
import com.example.data.webdav.WebDavPreferences
import com.example.data.webdav.WebDavSyncService
import com.example.widget.WidgetRefresher
import com.example.data.validate.SnapshotValidator
import com.example.notification.NotificationScheduler
import com.example.notification.NotificationSettingsRepository
import com.example.notification.ReminderDeliveryStore
import com.example.notification.ReminderNotifier
import com.example.notification.ReminderSnapshotLoader
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * 手写的依赖容器。
 *
 * 改造前 `MainActivity` 里直接 `AppDatabase.getDatabase → 3 个 DAO → Repository`
 * 现场拼，装配逻辑跟着 UI 走、测试里要重复抄一遍。现在集中在这里：
 * 加一个后端能力只改这一个文件，界面与测试都从同一处取依赖。
 */
class AppContainer(context: Context) {

    val appContext = context.applicationContext

    val database: AppDatabase by lazy { AppDatabase.getDatabase(appContext) }

    /**
     * 循环待办的每日补齐。挂在「回到前台」上，靠规则里的日期标记去重（见生成器注释），
     * 所以重复调用是安全的。
     */
    val recurringRuleRepository: RecurringRuleRepository by lazy {
        RecurringRuleRepository(database.recurringRuleDao())
    }

    val recurringTaskGenerator: RecurringTaskGenerator by lazy {
        RecurringTaskGenerator(
            ruleDao = database.recurringRuleDao(),
            taskDao = database.taskDao(),
            calendarRepository = calendarRepository
        )
    }

    val courseRepository: CourseRepository by lazy {
        CourseRepository(
            db = database,
            courseDao = database.courseDao(),
            slotDao = database.courseSlotDao(),
            weekDao = database.courseSlotWeekDao(),
            taskDao = database.taskDao(),
            categoryRuleDao = database.categoryRuleDao()
        )
    }

    val taskRepository: TaskRepository by lazy {
        TaskRepository(database, database.taskDao(), database.taskTombstoneDao())
    }

    /**
     * 考试。**独立于课程**：它有自己的表、自己的同步路径，
     * 不参与课表那条「编码 → 校验 → 预览 → 提交」的管线。
     *
     * 与课程的关系在**读时**解析（见 `ExamRepository.getExamEntries`），
     * 所以这里同时拿着 `courseDao` —— 删课不会牵连考试，
     * 而考试仍然能认出自己属于哪门课。
     */
    val examRepository: ExamRepository by lazy {
        ExamRepository(
            db = database,
            examDao = database.examDao(),
            courseDao = database.courseDao()
        )
    }

    val taskTypeRepository: TaskTypeRepository by lazy {
        TaskTypeRepository(database, database.customTaskTypeDao(), taskRepository)
    }

    val settingsRepository: ScheduleSettingsRepository by lazy {
        ScheduleSettingsRepository(
            database,
            database.categoryRuleDao(),
            database.taskGenerationRuleDao(),
            database.courseDao()
        )
    }

    val calendarRepository: AcademicCalendarRepository by lazy {
        AcademicCalendarRepository(database, database.calendarDao())
    }

    val wallpaperRepository: WallpaperRepository by lazy {
        WallpaperRepository(appContext)
    }

    /**
     * 上手引导的「看过」标记。
     *
     * 单独一个仓储而不是塞进 [secureAccountStorage]：那儿放的是凭据与同步元数据，
     * 而这个是**界面状态**（用户看过没有），混进去会让「安全存储」这个类名
     * 名不副实。
     */
    val onboardingRepository: OnboardingRepository by lazy {
        OnboardingRepository(appContext)
    }

    /**
     * 「一键生成待办」这个开关（默认关）。
     *
     * 也是**界面状态**那一类：它不是数据，是一个偏好。与引导的标记一样
     * 单独一个仓储，别塞进规则仓储（那里是「这个功能怎么排」，不是「要不要有」）。
     */
    val quickGeneratePreference: QuickGeneratePreference by lazy {
        QuickGeneratePreference(appContext)
    }

    /**
     * 「完成待办时要不要先确认」这个开关（默认开）。
     *
     * 同样是**偏好**而不是数据：没有表、没有行。与上面那个开关的默认值
     * 方向相反，理由见 `TaskCompleteConfirmPreference` 的类头注释。
     */
    val taskCompleteConfirmPreference: TaskCompleteConfirmPreference by lazy {
        TaskCompleteConfirmPreference(appContext)
    }

    /**
     * 「天气块用国标还是美国 AQI」这个偏好（默认国标）。
     *
     * 同样是**偏好**而不是数据：两份 AQI 都由 CI 写进 weather.json，
     * 这里只记住用户想看哪一个，拨开关不会触发任何网络请求。
     */
    val aqiStandardPreference: AqiStandardPreference by lazy {
        AqiStandardPreference(appContext)
    }

    /**
     * 「学在浙大」界面偏好：是否抑制登录提示、总览是否显示学在浙大卡片。
     * 同样是偏好而不是数据，与 [QuickGeneratePreference] 一类。
     */
    val zjuPreference: ZjuPreference by lazy { ZjuPreference(appContext) }

    /**
     * 本地提醒的偏好与投递记录。
     *
     * 都是 SharedPreferences：提醒「几点、提前多久」是配置不是数据，
     * 「哪条待办已经提醒过」是排期状态不是用户内容 —— 两样都不该进 Room，
     * 它们不参与导出快照，也不需要按行查询。
     */
    val notificationSettingsRepository: NotificationSettingsRepository by lazy {
        NotificationSettingsRepository(appContext)
    }

    private val reminderDeliveryStore: ReminderDeliveryStore by lazy {
        ReminderDeliveryStore(appContext)
    }

    val reminderNotifier: ReminderNotifier by lazy {
        ReminderNotifier(appContext)
    }

    /**
     * 本机提醒的唯一调度入口。三只 Alarm + 三个通知渠道，不依赖任何推送 SDK。
     *
     * 所有数据都来自本机的 Room 与天气缓存：提醒的内容与时刻在这里算，
     * 不经过服务器，也不把待办标题发到任何地方。
     */
    val notificationScheduler: NotificationScheduler by lazy {
        NotificationScheduler(
            context = appContext,
            settingsRepository = notificationSettingsRepository,
            snapshotLoader = ReminderSnapshotLoader(this),
            notifier = reminderNotifier,
            deliveryStore = reminderDeliveryStore,
            weatherLine = ::weatherLineForReminder
        )
    }

    /**
     * 每日汇总里那句天气。
     *
     * ## 先用缓存，缺了再做一次很短的补充拉取
     *
     * 绝大多数早晨，本机已经有今天那份天气缓存（用户打开过 App 就会刷新），
     * 这时**一次网络都不发**。
     *
     * 缓存不是今天的、或者压根没有时，才给一次很短的窗口去拉：
     * 07:30 的提醒里带一句「多云 18° ~ 24°」是需求的一部分，
     * 而完全不出网就只能在一半的早晨省掉这一行。超时 2.5 秒就放弃 ——
     * 提醒本身必须准点，不能被天气拖住。
     *
     * 这次拉取只发固定的杭州坐标，不携带课程、待办或账号信息。
     */
    private suspend fun weatherLineForReminder(): String? {
        cachedWeatherLine()?.let { return it }
        val state = withTimeoutOrNull(REMINDER_WEATHER_TIMEOUT_MILLIS) {
            runCatching { weatherService.loadForEntry() }.getOrNull()
        }
        val weather = (state as? WeatherService.WeatherState.Available)?.weather ?: return null
        return weatherLineOf(weather)
    }

    /** 只读本机缓存。没有今天那份就返回 null。 */
    private fun cachedWeatherLine(): String? =
        weatherService.cachedToday()?.weather?.let(::weatherLineOf)

    private fun weatherLineOf(weather: DailyWeather): String? {
        val text = weather.textAt(AppZone.hourOfDayNow()).takeIf { it.isNotBlank() }
        val temperature = weather.temperatureRange()
        return listOfNotNull(text, temperature).joinToString(" ").takeIf { it.isNotBlank() }
    }

    val codec: ScheduleCodec by lazy { JsonScheduleCodec() }

    /**
     * 检查 App 有没有新版本。
     *
     * **手动触发**：只有用户在设置页点了「检查更新」才会联网。
     * 开机自动查等于每次启动都欠一次网络请求，而多数时候什么也不会发生。
     */
    val appUpdateChecker: AppUpdateChecker by lazy {
        AppUpdateChecker()
    }


    val validator: ScheduleBundleValidator by lazy { ScheduleBundleValidator() }

    val importService: ScheduleImportService by lazy {
        ScheduleImportService(
            db = database,
            codec = codec,
            validator = validator,
            courseRepo = courseRepository,
            calendarRepo = calendarRepository,
            settingsRepo = settingsRepository
        )
    }

    val exportService: ScheduleExportService by lazy {
        ScheduleExportService(
            codec,
            courseRepository,
            calendarRepository,
            settingsRepository,
            taskRepository,
            taskTypeRepository,
            examRepository
        )
    }

    /**
     * WebDAV：待办 / 课程 ⇄ 一个不加密的 JSON 文件。
     *
     * 文件格式就是 [exportService] 那份整机快照（`schemaVersion = 4`），所以这个
     * 文件同时是"备份"和"协同媒介"——用户随时能把它拖回 App 手动导入，
     * 也能用脚本读写。合并逻辑全部复用 [importService] 的 SNAPSHOT 策略。
     */
    val webDavPreferences: WebDavPreferences by lazy { WebDavPreferences(appContext) }

    val webDavClient: WebDavClient by lazy { OkHttpWebDavClient() }

    val webDavSync: WebDavSyncService by lazy {
        WebDavSyncService(
            context = appContext,
            prefs = webDavPreferences,
            client = webDavClient,
            exportService = exportService,
            importService = importService,
            taskRepository = taskRepository,
            // 三张表任意一张变动都算"本机数据变了"。**不在这里判重**：
            // "变了但内容没变"（比如一次 no-op 更新）由服务里比哈希那一步挡，
            // 这里只负责把信号送过去。
            dataChanges = merge(
                taskRepository.getAllTasks().map { },
                courseRepository.getAllCourses().map { },
                taskTypeRepository.observeAll().map { }
            ),
            // 远端合并进来之后，桌面卡片的内容也变了 —— 不刷就会看到
            // "App 里待办少了，桌面上还挂着那条"。
            onRemoteApplied = { WidgetRefresher.refreshAll(appContext) }
        )
    }

    /** v3 三块用户数据的归一化与判错。与 `validator` 同一套分层，各自只吃 Bundle。 */
    val snapshotValidator: SnapshotValidator by lazy { SnapshotValidator() }

    /**
     * 「ZJU」导入源。纯网络客户端，不依赖 Room，所以它自己不持有数据库 ——
     * 产出的 JSON 走 `importService` 那条与文件导入相同的管线落库。
     *
     * Context 在这里有两个用途：让 [ZjuCalendarSource] 读内置的校历兜底 assets，
     * 以及给 [CalendarCache] 一个 `filesDir` 落缓存。
     */
    val zjuCalendarSource: ZjuCalendarSource by lazy {
        ZjuCalendarSource(assets = appContext.assets)
    }

    /**
     * 校历的三层来源（远程 → 缓存 → 内置）。
     *
     * 弹层的预置块与课表导入**共用这一个实例** —— 它们必须看到同一份数据。
     * 改造前是两条独立链路（弹层只读内置、导入才联网），于是界面上显示的
     * 官方校历与真正落库的那份可以不是同一份，而两边都「看起来对」。
     */
    val calendarUpdateService: CalendarUpdateService by lazy {
        CalendarUpdateService(
            source = zjuCalendarSource,
            cache = CalendarCache(File(appContext.filesDir, CalendarCache.FILE_NAME))
        )
    }

    /** 学在绍大：从校内静态校历网页读取学期与作息。 */
    val usxCalendarSource: com.example.data.source.usx.UsxCalendarSource by lazy {
        com.example.data.source.usx.UsxCalendarSource()
    }

    val zjuImportService: ZjuImportService by lazy {
        ZjuImportService(
            calendarSource = zjuCalendarSource,
            calendarUpdates = calendarUpdateService
        )
    }

    val zjuCoursesClient: ZjuCoursesClient by lazy {
        ZjuCoursesClient()
    }

    /**
     * 本地课表截图导入：OCR 解析后产出与文件导入同形的 v2 JSON，
     * 走 [importService] 那条既有「预览 → 提交」管线。
     */
    val localDocumentImporter: LocalDocumentImporter by lazy {
        LocalDocumentImporter(codec = codec)
    }

    val coursesTodoCache: CoursesTodoCache by lazy {
        CoursesTodoCache(appContext)
    }

    /**
     * 天气源与所在城市偏好（AQI 口径另见 [aqiStandardPreference]）。
     */
    val weatherPreference: WeatherPreference by lazy { WeatherPreference(appContext) }

    /** 天气缓存文件被容器内所有天气服务共用；换源 / 换城市前要清掉它。 */
    private val weatherCache = WeatherCache(File(appContext.filesDir, WeatherCache.FILE_NAME))

    /**
     * 清掉本地天气缓存。切换天气源或所在城市后调用：旧缓存属于旧源 / 旧城市，
     * 不清的话会被当成「今天还新鲜」直接显示，只把地名换成新城市，温度还是旧的。
     */
    fun clearWeatherCache() = weatherCache.clear()

    /**
     * 总览页当天的天气。
     *
     * **这里没有任何密钥**，是刻意的：这一块曾经接心知天气，需要把私钥编译进
     * dex 才能在客户端算签名 —— 于是它以明文常量躺在安装包里（实测能直接搜到）。
     * 现在的形态是**静态托管**：客户端只拉一份公开的 `weather.json`，
     * 那份文件由 GitHub Actions 在云端合成 —— 天气本体用心知（地面观测），
     * 空气质量用 Open-Meteo（心知的空气接口要单独开通产品权限，一把 key 没有）。
     * 空气在这个文件里带两套口径：国标（服务端换算）与美国（Open-Meteo 原生），
     * 客户端设置里二选一，见 [AqiStandardPreference]。
     * 密钥只在 CI 的 Secrets 里，永远不进包，也不需要 `isConfigured` 闸门。
     *
     * 天气走托管而不是客户端直连心知，是因为直连就得把私钥塞进 APK。
     * 天气走托管而不是客户端直连 Open-Meteo，是因为用户要的是**地面观测**，
     * 而 Open-Meteo 给的是数值模式。空气则两边都无所谓，托管那份本来就是它。
     *
     * ## 不能写成 `by lazy`
     *
     * 它原本是 `by lazy { buildWeatherService(sourceKind, location) }`，等于把
     * **首次启动时**的源与城市永久固化下来。界面在用户切换天气源后会自己重建一份
     * （见 `MainViewModel.currentWeatherService`），但提醒那条链路
     * （[weatherLineForReminder]）读的是这里，于是出现「界面显示新源的数据、
     * 每天早晨那条汇总里的天气却是旧源/旧城市」—— 两者都"有值"，用户根本发现不了。
     *
     * 现在按「源 + 城市」做键：偏好没变就复用同一实例（不重复建客户端），
     * 变了就重建。所有调用方拿到的都是当前偏好，不存在快照。
     */
    private val weatherServiceLock = Any()
    private var weatherServiceKey: String? = null
    private var weatherServiceCached: WeatherService? = null

    val weatherService: WeatherService
        get() = synchronized(weatherServiceLock) {
            val kind = weatherPreference.sourceKind
            val location = weatherPreference.location
            val key = "$kind|${location.name}|${location.latitude}|${location.longitude}"
            weatherServiceCached?.takeIf { weatherServiceKey == key }?.let { return it }
            buildWeatherService(kind, location).also {
                weatherServiceKey = key
                weatherServiceCached = it
            }
        }

    /**
     * 按用户选的天气源与城市重新构建一份服务。
     *
     * 偏好一改，源与地点都可能变；旧服务手里那份缓存外壳是按旧源写的，重建一次
     * 比在服务里再挂一层可变引用简单，也不会让两个源共用一个缓存文件。
     */
    fun buildWeatherService(kind: WeatherSourceKind, location: WeatherLocation): WeatherService {
        val source = when (kind) {
            WeatherSourceKind.HOSTED_SENIVERSE -> SeniverseWeatherSource()
            WeatherSourceKind.OPEN_METEO -> OpenMeteoWeatherSource()
        }
        return WeatherService(
            source = source,
            cache = weatherCache,
            location = location
        )
    }

    val secureAccountStorage: SecureAccountStorage by lazy {
        SecureAccountStorage(appContext)
    }


    val syncManager: ScheduleSyncManager by lazy {
        ScheduleSyncManager(
            zjuImportService = zjuImportService,
            importService = importService,
            courseRepo = courseRepository,
            calendarRepo = calendarRepository,
            secureStorage = secureAccountStorage,
            examRepo = examRepository
        )
    }

    /**
     * 局域网同步服务。**手机是主机**：它持有数据，网页端配对成功后连上来。
     *
     * 放在容器里而不是每个界面各建一个，是因为**服务必须活得比界面久** ——
     * 用户在「网页同步」弹层里开了服务，然后去别的页面看一眼，
     * 服务不该跟着弹层一起没了。
     */
    val webSyncService: WebSyncService by lazy {
        WebSyncService(appContext, this)
    }

    companion object {
        /**
         * 每日汇总缺当天天气缓存时，最多等这么久去补一次。
         *
         * 2.5 秒：足够一次正常的 HTTPS 往返，又短到用户感觉不到提醒变慢；
         * 断网时宁可少一行天气，也不让「07:30 的提醒」变成「07:30 开始等网络」。
         */
        private const val REMINDER_WEATHER_TIMEOUT_MILLIS = 2_500L

        /**
         * 内置类别规则。这 5 条现在退居为「默认值层」：课程 × 类型的规则优先，
         * 这里只在课程级没配时兜底（见 `GenerationRuleResolver`）。
         *
         * 三个开关按「这类课实际要交什么」给，而不是一律预习 + 作业（用户 2026-10-14 定）：
         * - 专业必修 / 专业选修 / 公共基础：只交课后作业 → 只开作业
         * - 实验实践：交实验报告，且动手课需要看讲义 → 开预习 + 实验报告，不开作业
         * - 通识公共：三个都不默认开（课外阅读型，成绩不按周作业算）
         *
         * 改动不只落在这份常量：已装机的库里 `category_rules` 与课程上的 `auto*`
         * 都已经按旧默认值写过，由 `MIGRATION_7_8` 按「值仍等于旧种子」精确改写。
         */
        val DEFAULT_CATEGORY_RULES: List<CategoryRule> = listOf(
            CategoryRule(
                "公共基础",
                autoPreStudy = false, autoPostHomework = true, autoLabReport = false,
                defaultPostDays = 6, defaultMinutes = 45
            ),
            CategoryRule(
                "专业必修",
                autoPreStudy = false, autoPostHomework = true, autoLabReport = false,
                defaultPostDays = 6, defaultMinutes = 60
            ),
            CategoryRule(
                CourseCategory.LAB,
                autoPreStudy = true, autoPostHomework = false, autoLabReport = true,
                defaultPostDays = 6, defaultMinutes = 90
            ),
            CategoryRule(
                "通识公共",
                autoPreStudy = false, autoPostHomework = false, autoLabReport = false,
                defaultPostDays = 6, defaultMinutes = 30
            ),
            CategoryRule(
                "专业选修",
                autoPreStudy = false, autoPostHomework = true, autoLabReport = false,
                defaultPostDays = 6, defaultMinutes = 45
            )
        )
    }
}