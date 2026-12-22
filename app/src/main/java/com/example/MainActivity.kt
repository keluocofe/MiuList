package com.example

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import com.example.ui.theme.topSafeArea
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.di.AppContainer
import com.example.data.source.zju.matchCourse
import com.example.ui.theme.LocalGlassHazeState
import com.example.ui.theme.measureTextHeight
import com.example.ui.theme.rememberContentMaxWidth
import com.example.ui.theme.LocalCardRevealProgress
import com.example.ui.theme.LocalWallpaperIsCustom
import com.example.ui.components.AcademicCalendarDialog
import com.example.ui.components.AddTimetableDialog
import com.example.ui.components.AppUpdateDialog
import com.example.ui.components.CategoryRulesDialog
import com.example.ui.components.CloudAccountDialog
import com.example.ui.components.CourseCategoryDialog
import com.example.ui.components.CourseEditDialog
import com.example.ui.components.CourseLinkageSheet
import com.example.ui.components.CoursesTodoDetailDialog
import com.example.ui.components.DeleteCourseConfirmDialog
import com.example.ui.components.FloatingIslandNav
import com.example.ui.components.islandBottomInset
import com.example.ui.components.MoreDrawer
import com.example.ui.components.DeleteTaskTypeConfirmDialog
import com.example.ui.components.ExamEditDialog
import com.example.ui.components.NewTaskTypeDialog
import com.example.ui.components.NotificationSettingsDialog
import com.example.ui.components.WebDavDialog
import com.example.ui.components.OnboardingGuide
import com.example.ui.components.QuickGenerateDialog
import com.example.ui.components.QuickZjuLoginDialog
import com.example.ui.components.ScheduleTransferDialog
import com.example.ui.components.TaskCategoryManageDialog
import com.example.ui.components.TaskCompleteConfirmDialog
import com.example.ui.components.TaskEditorSheet
import com.example.ui.components.TaskRulesDialog
import com.example.ui.components.canPostNotifications
import com.example.ui.components.openAppNotificationSettings
import com.example.ui.components.WallpaperSettingDialog
import com.example.ui.components.WeatherSettingsDialog
import com.example.ui.components.WebSyncDialog
import com.example.ui.components.WeekPickerDialog
import com.example.ui.components.ZjuConfigDialog
import com.example.ui.components.UsxDialog
import com.example.ui.components.WidgetPinDialog
import com.example.ui.screens.ChecklistScreen
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.ScheduleScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.AppBackgroundLayer
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.OverlayHazeState
import com.example.ui.theme.PageHInset
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TopBarActionSize
import com.example.ui.theme.TopBarHeight
import com.example.ui.theme.controlSurface
import com.example.ui.theme.rememberCardRevealProgress
import com.example.ui.theme.pageChangeSpec
import com.example.ui.theme.scaledWithText
import com.example.ui.viewmodel.MainViewModel
import com.example.ui.viewmodel.MainViewModelFactory
import com.example.ui.viewmodel.NavigationTab
import com.example.ui.viewmodel.WebSyncUiState
import com.example.ui.viewmodel.WebSyncViewModel
import com.example.data.calendar.AppZone
import com.example.data.webdav.WebDavStatus
import com.example.ui.viewmodel.WebDavUiMessage
import com.example.ui.viewmodel.WebDavViewModel
import com.example.ui.viewmodel.WebDavViewModelFactory
import com.example.ui.viewmodel.WebSyncViewModelFactory
import com.example.notification.NotificationNavigation
import com.example.widget.WidgetPin
import com.example.widget.WidgetRefresher
import kotlinx.coroutines.flow.MutableStateFlow
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels {
        // 依赖统一从 Application 持有的容器取，界面不再自己拼装数据库与 Repository
        val container = (application as MiuListApplication).container
        MainViewModelFactory(container)
    }

    /**
     * 「网页同步」那一屏的状态。
     *
     * 单独一个 ViewModel：服务要活得比这一屏久（用户关掉弹层，网页端还在连着），
     * 而主 ViewModel 的状态机已经够大了，不该再塞这一摊。
     */
    private val webSyncViewModel: WebSyncViewModel by viewModels {
        WebSyncViewModelFactory((application as MiuListApplication).container)
    }

    /**
     * WebDAV 那一屏。和 [webSyncViewModel] 同一套写法：服务在 container 里，
     * ViewModel 只做这一屏的状态与动作，**不并进主状态机** —— 每 3 秒一次的
     * 自动保存不该让整个主界面重组。
     */
    private val webDavViewModel: WebDavViewModel by viewModels {
        WebDavViewModelFactory((application as MiuListApplication).container)
    }

    /**
     * Android 13+ 的通知权限。
     *
     * 被拒绝之后不再每次冷启动追问：`hasRequestedPostNotifications` 只允许问一次，
     * 之后走设置弹层里的系统设置入口。用户明确想开的时候再开，比反复弹框尊重人。
     */
    // 本项目不使用 Fragment；Activity 1.10.1 的 ComponentActivity 直接支持
    // registerForActivityResult。lint 这条检查假设依赖了旧版 fragment，属误报。
    @SuppressLint("InvalidFragmentVersionForActivityResult")
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            // 「问过了」必须在**回调**里落位，不能提前到 launch 之前。
            // 提前置位的后果：弹框因 Activity 重建、系统策略等原因没真正显示出来时，
            // 标志已经是 true，之后每次冷启动都会跳过申请 —— 用户永久失去被询问的机会，
            // 表现成「应用内提醒开关全开，却一条通知都收不到」。
            notificationSettingsRepository().hasRequestedPostNotifications = true
            viewModel.onNotificationPermissionResult(granted)
        }

    private fun notificationSettingsRepository() =
        (application as MiuListApplication).container.notificationSettingsRepository

    /**
     * App 回到前台时让桌面小组件重画一次。
     *
     * 桌面卡片是一张**静态快照**：没人推它，它就永远停在最后一次渲染的画面上。
     * 而「今天」是会变的 —— 跨过零点、或者用户翻到了某一天之后又隔了几天回来，
     * 卡片上的日期和课表都可能已经过期。原来只有写库（勾选、保存、删除）才会刷新，
     * 于是「打开 App 看一眼」这个最自然的动作对卡片毫无影响：界面里明明写着 11/28，
     * 桌面还停在 11/25。
     *
     * 放在 onStart 而不是 onCreate：从后台切回来也要修。重绘后 Provider 会顺手
     * 重排下一次唤醒闹钟（见 ScheduleWidgetProvider.onUpdate），这里不必单独再排。
     */
    override fun onStart() {
        super.onStart()
        // 循环待办先补齐（每天都在变），再刷组件 —— 顺序反了的话，刚生成的那条
        // 要等到下一次刷新才在桌面出现。
        viewModel.syncRecurringTasks()
        // 广播给系统回调，不直接构造 Provider 实例 —— 原因见 WidgetRefresher 的注释。
        runCatching { WidgetRefresher.refreshAll(applicationContext) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 处理通知带来的跳转。处理完会把 action 清掉，所以同进程内的
        // 配置变化重建不会再来一遍；进程被杀后由系统重新交付的那一次，
        // 仍然应该落到通知目标，而不是只恢复到最后停留的页面。
        handleOpenIntent(intent)
        setContent {
            MyApplicationTheme {
                MainApp(
                    viewModel = viewModel,
                    webSyncViewModel = webSyncViewModel,
                    webDavViewModel = webDavViewModel
                )
            }
        }
        maybeRequestNotificationPermission()
    }

    /**
     * App 已在后台 / 栈里时，点通知走这里。
     *
     * Manifest 里 MainActivity 是 `singleTop`：通知 Intent 带着
     * CLEAR_TOP + SINGLE_TOP 回来，复用现有实例，不叠一个新 Activity ——
     * 叠出来的那个会拿到一份新的 ViewModel，看起来像是「回到首页」。
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOpenIntent(intent)
    }

    /** 通知点击与桌面小组件点击共用：按 action + destination 把用户送到对应页面。 */
    private fun handleOpenIntent(intent: Intent?) {
        if (intent?.action != NotificationNavigation.ACTION_OPEN) return
        val destination = intent.getStringExtra(NotificationNavigation.EXTRA_DESTINATION) ?: return
        val taskId = intent
            .getLongExtra(NotificationNavigation.EXTRA_TASK_ID, -1L)
            .takeIf { it > 0L }
        // 外部入口的落点只能靠日志验证：跳错页时界面本身完全正常，
        // 看不出是 extras 没送到，还是送到了没被消费。
        android.util.Log.i("MiuWidgetDbg", "open external dest=$destination taskId=$taskId")
        viewModel.openDestination(destination, taskId)
        // 消费掉 action：同一个 Activity 实例之后再被系统重建时，
        // 不会因为这条旧 Intent 又把用户送回通知目标。
        intent.action = null
    }

    private fun maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val repository = notificationSettingsRepository()
        // 总开关关着就不要打断用户 —— 他明确表示过不需要提醒。
        if (!repository.read().enabled) return
        if (repository.hasRequestedPostNotifications) return
        // 注意：标志不在这里置位，见 launcher 回调。
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

/**
 * 顶栏本体。**不是 M3 的 `TopAppBar`**，是自己拼的一行。
 *
 * 换掉的理由有三个，都是减法：
 *
 *  1. 原来的标题「MiuList」是一个纯装饰：它不承载任何操作、不随页面变，
 *     却让每一屏都为此让出标题区。删掉之后这一行只剩真正会点的控件
 *     （学期名 / 生成本周待办 / 搜索）。
 *  2. `TopAppBar` 自带 16.dp 水平内边距和一整套标题排版。现在这一行里最高的
 *     东西只有 22.dp 的周次 chip，用不着为它留 64.dp。
 *  3. 少一层 `TopAppBarDefaults` 的颜色管道。顶栏本来就不铺面（容器透明），
 *     这层抽象换来的只是一个可忽略的默认高度。
 *
 * 状态栏内边距自己加：以前是 `TopAppBar` 内部的 `windowInsetsTopHeight` 处理的，
 * *  换掉它就得自己写，否则内容会顶到刘海/状态栏底下。
 *
 * 高度 40.dp 而不是更矮：一行里还要放 32.dp 的按钮和可点区域，
 * 40.dp 是「不碰 Material 的 48.dp 建议值」与「别把内容压得太紧」之间取的折中。
 *
 * 不用 `IconButton` 是有原因的：它内部挂着 `minimumInteractiveComponentSize()`，
 * 那东西用 `maxOf(placeable.size, 48.dp)` 算高度，**不看父级的 maxHeight**，
 * 放进 40.dp 的行里会直接溢出。所以这里用 `Box` + `clickable` 自己管尺寸——
 * 触摸区域跟着图标走，视觉尺寸 32.dp。
 *
 * **搜索就地把顶栏整行换掉**，而不是在顶栏下面展开一块面板：
 * 原来的搜索框是清单页正文里一个 44.dp 的满宽方块，任何形态的展开都还要往下占高度。
 * 让它占用顶栏本来就有的那 40.dp——用户要的空间总量一点没增加，
 * 而且焦点、返回键、系统输入法都落在这条已有的窗口边界内，不需要额外的窗口/弹层协调。
 *
 * **收起态是「学期名 + 两个常驻动作」**。搜索和「生成本周待办」都常驻每一页：
 * 它们是跨页面的全局操作（搜全库、给任意一周生成），藏在某一页里等于要求用户
 * 先想「这件事该去哪一页做」。周次选择则仍然不上顶栏：它会随日期自己变，
 * 是一个**读数**而不是一个入口，该待在总览页那张学期卡上。
 */
@Composable
private fun TopBarStrip(
    termName: String,
    termConfigured: Boolean,
    onOpenMoreMenu: () -> Unit,
    onGenerateWeekTasks: () -> Unit,
    showGenerateAction: Boolean,
    searchActive: Boolean = false,
    searchQuery: String = "",
    onSearchQueryChange: (String) -> Unit = {},
    onOpenSearch: () -> Unit = {},
    onCloseSearch: () -> Unit = {}
) {
    if (searchActive) {
        SearchFieldStrip(
            query = searchQuery,
            onQueryChange = onSearchQueryChange,
            onClose = onCloseSearch
        )
        return
    }
    // 整行是一个落点：左边学期名、右边下拉箭头都只是这一行的视觉组成。
    // 单独再给箭头挂一个 clickable 就会在一行里出现两个含义相同的落点，
    // 用户会先点箭头、发现没反应、再点整行——和卡片「只留一个落点」的约定一致。
    val contentMaxWidth = rememberContentMaxWidth()
    Row(
        modifier = Modifier
            // 限宽 + 居中：顶栏跟着下面那一列内容对齐，宽屏上不会一个标题在
            // 屏幕最左、两个按钮在最右，中间空出半屏。
            .widthIn(max = contentMaxWidth)
            .fillMaxWidth()
            .windowInsetsPadding(topSafeArea)
            // 高度是**下限**不是定值：系统字号放大后学期名那行会变高，
            // 写死 40dp 会把字的上下裁掉。基准屏（14sp）仍只有 40dp，
            // 观感一分不变；大字号时这一行跟着字长。
            .heightIn(min = TopBarHeight.scaledWithText())
            .padding(horizontal = PageHInset)
            .clip(RoundedCornerShape(10.dp))
            .clickable { onOpenMoreMenu() }
            .testTag("topbar_more_menu_button"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 学期名 + 下拉箭头合成一个**占剩余宽度**的标题组。
        //
        // 之前两者是顶栏 Row 的直接子项、都没有 weight：学期名按内容宽度量，
        // 系统字号 2.0 + 320dp 屏时它把整行吃满，右边两个动作被挤到屏幕外
        // （实测只剩一小条绿色）。标题组拿 weight(1f) 之后，动作先占固定宽度，
        // 剩下多少才是学期名的，超出就省略号——两个常驻动作永远在拇指侧。
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 学期名。**纯文本，不带 chip 底色也不描边**：它是一个读数，不是一个按钮。
            // 右边那两个动作是圆角色块（有底色 = 可点），一旦学期名也套一层底色，
            // 这一行里就出现了三个长得一样的东西，读起来分不清哪个能点。
            // 去掉底色之后字号要跟着提上来——11.5.sp 配 chip 才够读，
            // 纯文本同一个字号会缩成一行小字。
            Text(
                text = termName,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                // 未配置校历时学期名是空的：这时用次级墨色，让它读起来像
                // 「还没填的信息」而不是一个真的学期名。
                color = if (termConfigured) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    TextSecondary
                },
                modifier = Modifier.weight(1f, fill = false),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.width(3.dp))

            // 下拉箭头紧跟在文字后面而不是顶到行尾：它是这个标题的「可展开」记号，
            // 离远了就成了另一个独立的控件。它自己不可点（整行才是落点），
            // contentDescription 走 null —— 读屏念的是整行的语义，多念一遍是噪音。
            Icon(
                imageVector = Icons.Outlined.KeyboardArrowDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(19.dp.scaledWithText())
            )
        }

        // 两个常驻动作。顺序是「生成 → 搜索」：搜索是最高频的读操作，放最右（拇指侧）；
        // 生成是低频的写操作，紧挨着它。两个都不给文字标签——顶栏只有 40.dp，
        // 标签会把学期名挤掉，而这些动作的名字（搜索 / 一键生成）在图标上足够直白。
        //
        // 两个色块一深一浅：生成是写操作，用主题绿平涂（绿只做填充、上面配深墨字，
        // 见 Color.kt 的全局约定），搜索是纯读操作，走中性 chip。这是原版的分工，
        // 也是壁纸上的第一眼重心。
        //
        // **一键生成关着时，那颗 ✨ 根本不摆**：
        // 这个功能默认关闭，而一颗点不动的按钮留在那儿只会让人反复去试它
        // ——它又没有「为什么点不动」的提示（画灰也只是让人猜）。
        // 想用这个功能的人去「更多」里打开开关，那儿有完整的说明。
        if (showGenerateAction) {
            TopBarAction(
                icon = Icons.Outlined.AutoAwesome,
                contentDescription = "生成本周待办",
                onClick = onGenerateWeekTasks,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                iconSize = 18.dp.scaledWithText(),
                testTag = "topbar_generate_tasks_button",
                accent = true
            )

            Spacer(modifier = Modifier.width(4.dp))
        }

        // 搜索入口：常驻，点它会先跳到清单页再展开搜索（见 MainApp 的 onOpenSearch）。
        // 标题组占满剩余宽度，两个图标就永远贴在最右边。
        TopBarAction(
            icon = Icons.Outlined.Search,
            contentDescription = "搜索待办",
            onClick = onOpenSearch,
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurface,
            iconSize = 19.dp.scaledWithText(),
            testTag = "topbar_search_button"
        )
    }
}

/**
 * 搜索态的顶栏：一行里是「返回 + 输入框 + 清除」。
 *
 * 高度、状态栏内边距、左右边距全部沿用 [TopBarStrip] 的那一套——搜索态必须和收起态
 * 占同样的一行，否则切换的瞬间整页内容会跳一下。
 *
 * 输入框仍然用 `BasicTextField` 而不是 M3 的 `OutlinedTextField`：后者把上下留白按
 * 自己的 56.dp MinHeight 算死，从外面硬卡一个 32.dp 只会让文字溢出被裁；
 * 而 1.3.0 的 `OutlinedTextField` 还没有 `contentPadding` 参数可以救。
 *
 * 焦点和输入法在进入这一行时就主动要过来：搜索是用户明确点出来的意图，
 * 等他自己再点一次输入框等于让他做两次同样的事。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchFieldStrip(
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit
) {
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
        keyboard?.show()
    }

    val contentMaxWidth = rememberContentMaxWidth()
    Row(
        modifier = Modifier
            .widthIn(max = contentMaxWidth)
            .fillMaxWidth()
            .windowInsetsPadding(topSafeArea)
            // 同 TopBarStrip：高度是下限，系统字号放大时这一行跟着字长。
            .heightIn(min = TopBarHeight.scaledWithText())
            .padding(horizontal = PageHInset)
            .testTag("topbar_search_strip"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 收起用的返回箭头走 IconButton 的替代写法（同 TopBarAction 的理由：
        // minimumInteractiveComponentSize 不看父级高度，40.dp 的行里会溢出）。
        Box(
            modifier = Modifier
                .size(TopBarActionSize.scaledWithText())
                .clip(RoundedCornerShape(10.dp))
                .clickable {
                    keyboard?.hide()
                    onClose()
                }
                .testTag("topbar_search_close_button"),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                contentDescription = "收起搜索",
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(19.dp.scaledWithText())
            )
        }

        Spacer(modifier = Modifier.width(6.dp))

        val shape = RoundedCornerShape(10.dp)
        val inputTextStyle = TextStyle(
            fontSize = 13.5.sp,
            color = MaterialTheme.colorScheme.onSurface
        )
        // 输入框高度**量出来**，不用 `heightIn(min)`：后者只有下限、没有上限，
        // 而 BasicTextField 的 decorationBox 是 fillMaxSize —— 在顶栏这种
        // 「父级高度由内容决定」的地方，没有上限等于让它铺满整屏
        // （实测：搜索框从顶栏一路长到屏幕底部，把页面挤没了）。
        val inputHeight = maxOf(
            32.dp,
            measureTextHeight("搜索课程或待办", inputTextStyle) + 12.dp
        )
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            singleLine = true,
            textStyle = inputTextStyle,
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
            modifier = Modifier
                .weight(1f)
                .height(inputHeight)
                .clip(shape)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .focusRequester(focusRequester)
                .testTag("checklist_search_input"),
            decorationBox = { inner ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 10.dp, end = 4.dp)
                ) {
                    Icon(
                        Icons.Outlined.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(Modifier.width(7.dp))
                    Box(Modifier.weight(1f)) {
                        if (query.isEmpty()) {
                            // 占位文字用 TextSecondary 而不是 onSurfaceVariant：
                            // 后者（#78827B）压在 surfaceVariant 的 #F1F5F9 上只有 3.63:1，
                            // 13.5.sp 属普通小字、过不了 AA。它虽然是提示文字，
                            // 但它同时是「这里可以输入」的唯一说明，糊了就等于输入框没交代用法。
                            Text(
                                "搜索课程或待办",
                                fontSize = 13.5.sp,
                                color = TextSecondary
                            )
                        }
                        inner()
                    }
                    // 清除按钮放在输入框内部而不是外面：它是「把这行文字删掉」，
                    // 属于输入框的一部分，挪到行尾会变成一个和搜索无关的动作。
                    if (query.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(RoundedCornerShape(percent = 50))
                                .clickable { onQueryChange("") }
                                .testTag("checklist_search_clear_button"),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Outlined.Close,
                                contentDescription = "清除搜索",
                                tint = TextSecondary,
                                modifier = Modifier.size(16.dp.scaledWithText())
                            )
                        }
                    }
                }
            }
        )
    }
}

/**
 * 顶栏右侧的动作按钮：圆角色块 + 图标，尺寸见 [TopBarActionSize]。
 *
 * 底色走 [controlSurface]（18.dp 模糊 + 半透明面）而不是实色平涂：顶栏直接压在壁纸上，
 * 满不透明度的色块在一张浅色壁纸上就是两块贴上去的胶带。这一档让按钮底下那片壁纸
 * 透上来并被轻微糊开，于是它和页面里其它玻璃面是同一套材质。
 *
 * [accent] 只决定面的不透明度档位（[ControlAccentFaceAlpha] / [ControlNeutralFaceAlpha]），
 * **不决定前景色**：写操作仍是主题绿配深墨字、读操作仍是中性底配 onSurface，
 * 「一深一浅分主次」那条约定不变，变的只是这两块面各自有多透。
 */
@Composable
private fun TopBarAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    containerColor: Color,
    contentColor: Color,
    iconSize: androidx.compose.ui.unit.Dp,
    testTag: String,
    accent: Boolean = false
) {
    Box(
        modifier = Modifier
            .size(TopBarActionSize.scaledWithText())
            .controlSurface(
                shape = RoundedCornerShape(10.dp),
                color = containerColor,
                accent = accent
            )
            .clickable { onClick() }
            .testTag(testTag),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = contentColor,
            modifier = Modifier.size(iconSize)
        )
    }
}

// 切页转场的时序（三段式）与卡片入场时间轴都在 Mica.kt：
// `pageChangeSpec()` 与 `rememberCardRevealProgress()`。课表页内
// 「周课表 ↔ 列表」的切换用的是同一套，两个地方不各抄一份。

/**
 * 设置页「WebDAV 同步」那一行的读数。
 *
 * 顺序即优先级：**失败优先于一切** —— 一个十秒前失败过的同步，比一条两小时前
 * 成功的时间戳有用得多。错误文案截断到 28 字：这一行只有一个行高，
 * 完整原因在弹层里。
 */
private fun webDavSubtitle(status: WebDavStatus): String? = when {
    !status.configured -> "未配置 · 点此填地址"
    status.lastError != null -> "上次失败 · " + status.lastError.take(28)
    status.lastSyncedAt > 0L -> "已同步 · " + AppZone.format("M月d日 HH:mm", status.lastSyncedAt)
    else -> "已配置 · 还没同步过"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainApp(
    viewModel: MainViewModel,
    webSyncViewModel: WebSyncViewModel? = null,
    webDavViewModel: WebDavViewModel? = null
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    // 打开外部链接用（去发布页下新版）。App 本身不装自己，
    // APK 的覆盖安装必须走系统安装器。
    val uriHandler = LocalUriHandler.current

    LaunchedEffect(state.userMessage) {
        state.userMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearUserMessage()
        }
    }

    // 系统层面收不到通知时，界面其他部分一切正常，用户只会觉得「提醒从来不响」——
    // 真正的开关藏在设置页那一行红字和通知弹层里，多数人不会翻到那里。
    // 这里在进入应用时提示一次，并给一个直达系统设置的入口。
    //
    // `LaunchedEffect(Unit)` 保证每个进程只提示一次：滑动关掉之后不会反复来烦人。
    // 总开关自己关掉时不提示 —— 那是用户明确表示过不需要提醒。
    val notificationPermissionContext = LocalContext.current
    LaunchedEffect(Unit) {
        val application = notificationPermissionContext.applicationContext as? MiuListApplication
            ?: return@LaunchedEffect
        if (!application.container.notificationSettingsRepository.read().enabled) {
            return@LaunchedEffect
        }
        if (canPostNotifications(notificationPermissionContext)) return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = "通知权限未开启，课程与待办提醒都不会响",
            actionLabel = "去开启",
            duration = SnackbarDuration.Long
        )
        if (result == SnackbarResult.ActionPerformed) {
            openAppNotificationSettings(notificationPermissionContext)
        }
    }

    // 「每次进入软件自动刷新天气」。
    //
    // 只挂 ViewModel 的 init 是不够的：Android 切到别的 App 再切回来时进程还活着，
    // init 早就跑完了，那一次「进入」不会有任何反应。ON_RESUME 才对应用户
    // 真正看到界面的那一刻。
    //
    // 真正的节流在 ViewModel 里 —— 距上次拉取不足 20 分钟就读缓存不发请求，
    // 所以这里每次 resume 都触发也不会变成高频请求。
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.syncWeather()
                // 回到前台时重排一次：用户可能刚在系统设置里给了通知 / 精确闹钟权限，
                // 也可能改了系统时间。排一次的成本只是几张本地表的一次读取。
                viewModel.refreshNotifications()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 搜索态属于顶栏，但查询词属于 ViewModel（清单页的过滤要用它）。
    // 留在 MainApp 而不是 ViewModel，是因为它是一个**界面开关**而不是业务状态，
    // 而这一行的生命周期正好和 Scaffold 的 topBar 一致。
    var searchVisible by remember { mutableStateOf(false) }

    // 顶栏抽屉的开关。和搜索态一样是纯界面开关，不进 ViewModel。
    var moreDrawerVisible by remember { mutableStateOf(false) }

    // 「网页同步」弹层的开关。配对请求从 HTTP 进来、进入待确认列表时也要把它顶开 ——
    // 用户可能正在别的页面，必须**立刻看到**「有一台设备请求连接」。
    var webSyncVisible by remember { mutableStateOf(false) }
    val webSyncState by (webSyncViewModel?.uiState
        ?: remember { MutableStateFlow(WebSyncUiState()) }
    ).collectAsStateWithLifecycle()

    val webDavStatus by (webDavViewModel?.status
        ?: remember { MutableStateFlow(WebDavStatus()) }
    ).collectAsStateWithLifecycle()
    val webDavRunning by (webDavViewModel?.running
        ?: remember { MutableStateFlow(false) }
    ).collectAsStateWithLifecycle()
    val webDavMessage by (webDavViewModel?.message
        ?: remember { MutableStateFlow<WebDavUiMessage?>(null) }
    ).collectAsStateWithLifecycle()

    LaunchedEffect(webSyncState.pendingPairings) {
        if (webSyncState.pendingPairings.isNotEmpty()) webSyncVisible = true
    }
    LaunchedEffect(webSyncState.message) {
        webSyncState.message?.let {
            snackbarHostState.showSnackbar(it)
            webSyncViewModel?.consumeMessage()
        }
    }

    // 抽屉盖住大半屏时浮岛还浮在上面会很怪：它是「去哪一页」的入口，
    // 而抽屉里的设置才是此刻要去的地方。让它跟着抽屉一起收掉。
    val semesterEntity = state.semester
    val termConfigured = semesterEntity != null && semesterEntity.firstMondayEpochDay > 0L
    val termName = semesterEntity?.name?.ifBlank { null }
        ?: if (termConfigured) "本学期" else "未设置学期"

    // 切走清单页就收起搜索并清掉查询词：留着查询词会得到一个「看不见搜索框、
    // 却只有 3 条待办」的列表，用户无从判断是被筛了还是本来就只有 3 条。
    //
    // previousTab 记录进入设置页之前所在的标签页：从「更多」进设置后，
    // 系统侧滑 / 返回键要退回上一页，而不是直接退出 App。
    // 清单页、课表页等其它标签页的返回行为保持原样（默认退出）。
    var previousTab by remember { mutableStateOf(NavigationTab.DASHBOARD) }
    LaunchedEffect(state.currentTab) {
        if (state.currentTab != NavigationTab.CHECKLIST) {
            searchVisible = false
            viewModel.setSearchQuery("")
        }
        if (state.currentTab != NavigationTab.SETTINGS) {
            previousTab = state.currentTab
        }
        // 抽屉里的「设置」是切到设置页之后顺手收起的；换页之后还留着半屏面板
        // 会挡住新页面的第一眼内容。用户手动切 tab 时同理。
        moreDrawerVisible = false
    }

    // 仅设置页拦截返回：退回进入设置前的标签页。抽屉本身、抽屉里的各弹层
    // 各自在 MoreDrawer / GlassOverlayHost / GlassBottomSheetHost 里接管返回。
    BackHandler(enabled = state.currentTab == NavigationTab.SETTINGS) {
        viewModel.setNavigationTab(previousTab)
    }

    // haze：整页内容当模糊源。浮岛导航是压在内容之上的，
    // 得把从它下面滚过去的卡片真糊掉，而不只是糊页面底那张渐变。
    //
    // 用的是进程级的 [OverlayHazeState] 而不是 remember 一个新的：弹层在独立窗口里，
    // 拿不到这里挂的 CompositionLocal，源和效果必须指着同一个实例才接得上。
    val hazeState = OverlayHazeState
    // 内容列最大宽度随窗口变化：手机 480dp 封顶，平板 / 折叠屏展开后
    // 按 82% 屏宽放宽到 680dp（见 Responsive.kt 的 contentMaxWidthFor）。
    val contentMaxWidth = rememberContentMaxWidth()

    AppBackgroundLayer(wallpaperConfig = state.wallpaperConfig) {
        CompositionLocalProvider(LocalGlassHazeState provides hazeState) {
        Scaffold(
        modifier = Modifier.fillMaxSize(),
        // 不铺不透明底，让下面 AppBackgroundLayer 的默认壁纸露出来
        containerColor = Color.Transparent,
        // 刻意**不**在这里挂 snackbarHost：这一层之下还有满屏的同窗口 overlay
        // （抽屉、各类弹层），Scaffold 里的 SnackbarHost 会被它们整个盖住。
        // 表现是「点保存 / 点检查更新，一点反应都没有」——提示确实弹了，只是没人看见。
        // 真正的主机挪到了 MainApp 最末尾，和所有弹层同一层的 Box 里，见文件末尾。
        topBar = {
            // 顶栏直接压在照片上，深色/花壁纸里学期名会消失。
            // 固定铺一层很浅的白色渐隐（不是深色模式，也不随壁纸切换），
            // 让文本在任何照片上都有最低限度的承托。
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                if (LocalWallpaperIsCustom.current) {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .background(
                                Brush.verticalGradient(
                                    0f to Color.White.copy(alpha = 0.55f),
                                    0.65f to Color.White.copy(alpha = 0.32f),
                                    1f to Color.White.copy(alpha = 0f)
                                )
                            )
                    )
                }
                TopBarStrip(
                termName = termName,
                termConfigured = termConfigured,
                onOpenMoreMenu = { moreDrawerVisible = true },
                onGenerateWeekTasks = { viewModel.generateTasksDirectlyForWeek() },
                // 一键生成关着时，顶栏那颗 ✨ **不摆**（见 TopBarStrip 里的说明）。
                showGenerateAction = state.isQuickGenerateEnabled,
                searchActive = searchVisible,
                searchQuery = state.searchQuery,
                onSearchQueryChange = { viewModel.setSearchQuery(it) },
                // 搜索是全局入口，但查询词只作用在清单页（只有那一页在筛）。
                // 从别的页点它时先切到清单页再展开：否则顶栏会展开成一条搜得到、
                // 底下却纹丝不动的输入框，用户只会以为是自己输错了。
                onOpenSearch = {
                    if (state.currentTab != NavigationTab.CHECKLIST) {
                        viewModel.setNavigationTab(NavigationTab.CHECKLIST)
                    }
                    searchVisible = true
                },
                    onCloseSearch = { searchVisible = false }
                )
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize()) {
            // hazeSource 和 hazeEffect 必须是兄弟节点，不能互相嵌套：
            // 源层要先被合成进父节点，模糊节点才拿得到那份已完成的纹理。
            // 把 hazeEffect 塞进 hazeSource 内部会变成自绘反馈，
            // 结果是「一点都糊不掉」，只剩一层白纱盖在身后的卡片上。
            //
            // 这里刻意不给底部留 92dp：内容要能滚到浮岛导航底下去，
            // 浮岛才真的是毛玻璃，而不是浮在一片空背景上。
            // 收尾靠各页滚动容器自己的 contentPadding（islandBottomInset）。
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    // 页面底（默认壁纸）由外层 AppBackgroundLayer 提供：
                    // 它自己也挂了一份 hazeSource，把壁纸录进模糊源，
                    // 否则浮岛底下那片壁纸在源层里是空的，会被兜底色填出一圈脏边。
                    .hazeSource(hazeState),
                // 宽屏上内容收进一个居中的内容列（宽度随窗口变化，见 rememberContentMaxWidth）：
                // 不收的话主卡会在 800dp 屏上被拉出 600dp 的空洞。
                contentAlignment = Alignment.TopCenter
            ) {
            if (state.isLoading) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            } else {
                // 「首帧豁免」的标志。它必须活在这里（AnimatedContent 之外）——
                // 放进内容块的话每次切页都会被当成首帧，于是永远没有入场动画。
                val hasEverRendered = remember { mutableStateOf(false) }

                AnimatedContent(
                    targetState = state.currentTab,
                    transitionSpec = { pageChangeSpec() },
                    modifier = Modifier
                        // 宽度上限在**外层**、fillMaxSize 在内层：
                        // widthIn 先把约束的 maxWidth 收到内容列宽，
                        // fillMaxSize 再按这个收窄后的 max 把页面铺满。
                        // 顺序反了的话 fillMaxSize 会先按整屏宽铺开，限宽就不起作用了。
                        .widthIn(max = contentMaxWidth)
                        .fillMaxSize()
                        .clipToBounds(),
                    label = "tab_screen_transition"
                ) { targetTab ->
                    // 第三段：骨架放大到位之后，卡片才由虚及实地依次亮起来。
                    // 整条时间轴（含为什么必须线性）写在 Mica.kt 的
                    // `rememberCardRevealProgress` 上，课表页内切视图用的是同一个。
                    val cardRevealState = rememberCardRevealProgress(
                        // 冷启动豁免：那一次没有「旧界面」，卡片直接满显示。
                        // 标志活在这里（AnimatedContent 之外）：放进内容块的话
                        // 每次切页都会被当成首帧，于是永远没有入场动画。
                        firstMountSeed = if (hasEverRendered.value) 0f else 1f
                    )
                    LaunchedEffect(Unit) { hasEverRendered.value = true }

                    CompositionLocalProvider(
                        LocalCardRevealProgress provides cardRevealState
                    ) {
                        when (targetTab) {
                            NavigationTab.DASHBOARD -> {
                                DashboardScreen(
                                    state = state,
                                    onToggleTaskComplete = { viewModel.toggleTaskComplete(it) },
                                    onConsumeCompletions = { viewModel.consumeCompletions(it) },
                                    onToggleTaskStar = { viewModel.toggleTaskStar(it) },
                                    onInspectTask = { viewModel.inspectTask(it) },
                                    onInspectCourse = { viewModel.inspectCourse(it) },
                                    onOpenWeekPicker = { viewModel.openWeekPicker() },
                                    onRefreshCoursesTodo = { viewModel.refreshCoursesTodos(silent = false) },
                                    onOpenQuickLoginDialog = { viewModel.setQuickZjuLoginDialogOpen(true) },
                                    onOpenCoursesTodoDetail = { viewModel.inspectCoursesTodo(it) },
                                    onEditExam = { viewModel.openExamEditor(it) },
                                    // 从「上课提醒」通知进来时滚到今日课程那一段。
                                    focusTodayCoursesRequest = state.dashboardFocusRequest
                                )
                            }

                            NavigationTab.SCHEDULE -> {
                                ScheduleScreen(
                                    state = state,
                                    onSelectViewMode = { viewModel.setScheduleViewMode(it) },
                                    onSelectWeek = { viewModel.selectWeek(it) },
                                    onOpenWeekPicker = { viewModel.openWeekPicker() },
                                    onInspectCourse = { viewModel.inspectCourse(it) },
                                    onEditExam = { viewModel.openExamEditor(it) }
                                )
                            }

                            NavigationTab.CHECKLIST -> {
                                ChecklistScreen(
                                    state = state,
                                    onSelectTaskTypeKey = { viewModel.setSelectedTaskType(it) },
                                    onOpenNewTypeDialog = { viewModel.openNewTaskTypeDialog() },
                                    onConfirmDeleteType = { viewModel.confirmDeleteTaskType(it) },
                                    onSelectGroupingMode = { viewModel.setGroupingMode(it) },
                                    onToggleStatusFilter = { viewModel.toggleStatusFilter(it) },
                                    onToggleTaskComplete = { viewModel.toggleTaskComplete(it) },
                                    onToggleTaskStar = { viewModel.toggleTaskStar(it) },
                                    onInspectTask = { viewModel.inspectTask(it) },
                                    onConsumeCompletions = { viewModel.consumeCompletions(it) },
                                    // 从「待办截止」通知进来时定位并高亮那一条。
                                    highlightedTaskId = state.highlightedTaskId,
                                    highlightRequest = state.taskHighlightRequest
                                )
                            }

                            NavigationTab.SETTINGS -> {
                                SettingsScreen(
                                    onOpenTransferDialog = { viewModel.openTransferDialog() },
                                    onOpenCategoryManageDialog = { viewModel.openTaskCategoryManageDialog() },
                                    onOpenWallpaperDialog = { viewModel.openWallpaperDialog() },
                                    onOpenOnboardingGuide = { viewModel.openOnboardingGuide() },
                                    onOpenNotificationDialog = { viewModel.openNotificationSettingsDialog() },
                                    // 「完成待办前要不要确认」：改完立刻生效，
                                    // 不用重启也不用等下一次进设置页。
                                    taskCompleteConfirmEnabled = state.isTaskCompleteConfirmEnabled,
                                    onTaskCompleteConfirmChange = { viewModel.setTaskCompleteConfirmEnabled(it) },
                                    // AQI 口径 / 天气源 / 城市都收进「天气」弹层。
                                    onOpenWeatherDialog = { viewModel.openWeatherDialog() },
                                    weatherCityName = state.weatherLocation.name,
                                    // 「检查更新」：只有手动点才会联网。
                                    appVersion = BuildConfig.VERSION_NAME,
                                    isCheckingAppUpdate = state.isCheckingAppUpdate,
                                    onCheckAppUpdate = { viewModel.checkAppUpdate() },
                                    onOpenWebDavDialog = {
                                        // 打开前重读一次：上一次同步可能是几分钟前、
                                        // 也可能是后台作业刚跑完。
                                        webDavViewModel?.refresh()
                                        viewModel.openWebDavDialog()
                                    },
                                    webDavStatusText = webDavSubtitle(webDavStatus)
                                )
                            }
                        }
                    }
                }
            }
            }

            // 顶栏抽屉在 Scaffold **之外**（见下面的兄弟节点）：topBar 是在 body
            // 之上绘制的，抽屉放进 body 会被顶栏压住——面板里的标题和关闭按钮
            // 正好落在顶栏那一行的位置，结果只剩顶栏的 chip 浮在面板上。

            // 底部浮岛导航：悬浮在内容之上，不占布局高度。
            // 抽屉开着时不画：它在抽屉之下会成为「透过毛玻璃看见的一颗岛」，
            // 既点不到，又在面板底部多出一块不该有的重量。
            if (!moreDrawerVisible) {
                FloatingIslandNav(
                    current = state.currentTab,
                    onSelect = viewModel::setNavigationTab,
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            }

            // FAB 抬到浮岛之上，别和岛叠在一起
            val fabVisible = !moreDrawerVisible && (state.currentTab == NavigationTab.CHECKLIST || state.currentTab == NavigationTab.SCHEDULE)
            // FAB 贴在**内容列**的右下角，不是整屏的右下角：
            // 宽屏上内容收进居中的内容列，FAB 却还贴着屏幕右边，就飘到内容之外去了。
            //
            // 外层这里必须用 BottomCenter：内层是一个限宽后的 Box，
            // 外层若写 BottomEnd，会把那个 Box 整个推到屏幕右边，
            // 里面再 BottomEnd 也只是「屏幕右边缘再右移 24dp」——实测 800dp 屏上
            // FAB 就是这么飘到内容列外面去的。外层居中、内层靠右，才是列内右下角。
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth(),
                contentAlignment = Alignment.BottomCenter
            ) {
                Box(
                    modifier = Modifier
                        .widthIn(max = contentMaxWidth)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.BottomEnd
                ) {
                    AnimatedVisibility(
                        visible = fabVisible,
                        enter = fadeIn(tween(150, easing = LinearOutSlowInEasing)) + scaleIn(initialScale = 0.82f, animationSpec = tween(150, easing = LinearOutSlowInEasing)),
                        exit = fadeOut(tween(100, easing = FastOutLinearInEasing)) + scaleOut(targetScale = 0.82f, animationSpec = tween(100, easing = FastOutLinearInEasing)),
                        modifier = Modifier
                            .navigationBarsPadding()
                            // 底部跟着 islandBottomInset 走，别写死数字：
                            // 岛一改高度，这里写死的值就会悄悄和岛错开。
                            .padding(end = 24.dp, bottom = islandBottomInset())
                    ) {
                        FloatingActionButton(
                            onClick = { viewModel.openTaskEditor() },
                            shape = RoundedCornerShape(20.dp),
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            elevation = androidx.compose.material3.FloatingActionButtonDefaults.elevation(
                                defaultElevation = 6.dp,
                                pressedElevation = 10.dp
                            ),
                            modifier = Modifier.testTag("fab_add_task")
                        ) {
                            Icon(imageVector = Icons.Outlined.Add, contentDescription = "添加待办")
                        }
                    }
                }
            }
        }
    }

        // 顶栏抽屉：Scaffold 的兄弟节点，因此画在顶栏**之上**。
        // 它仍然是 hazeEffect 节点——排在 body 之后就能读到已完成的纹理，
        // 把底下的卡片真糊掉（和浮岛同一套做法与同一套参数）。
        //
        // 抽屉里的弹层**不再先收抽屉**，弹层是叠在抽屉之上的第二层：
        // 关掉它应该退回第一层（抽屉），而不是掉回底下那张内容页。
        // 早先的做法是「先 moreDrawerVisible = false 再开弹层」，理由是
        // 免得弹层背后铺着面板——但那个理由只对半幅抽屉成立（半幅时背后
        // 还看得见页面，弹层像是浮在页面中间），全屏之后背后本来就是一整块
        // 毛玻璃，没什么可挡的，而代价很实：校历改完只剩两张卡的设置页、
        // 或者总览页摆在那儿，用户得重新点一次顶栏才能接着改下一门课。
        // 唯一仍然先收抽屉的是「设置」那一行——它要切页，切页就该把抽屉收掉。
        MoreDrawer(
            visible = moreDrawerVisible,
            state = state,
            onDismiss = { moreDrawerVisible = false },
            // 下面这些都只是「在抽屉之上再开一层弹层」，所以不收抽屉：
            // 关掉弹层回到抽屉，接着还能点下一行。
            onOpenCloudAccount = { viewModel.openCloudAccountDialog() },
            onOpenZjuConfig = { viewModel.openZjuConfigDialog() },
            onOpenUsx = { viewModel.openUsxDialog() },
            onOpenAddTimetable = { viewModel.openAddTimetableDialog() },
            onOpenWidgetPin = { viewModel.openWidgetPinDialog() },
            onOpenAcademicCalendar = { viewModel.openAcademicCalendarDialog() },
            onOpenCourseCategory = { viewModel.openCourseCategoryDialog() },
            onOpenCategoryRules = { viewModel.openCategoryRulesDialog() },
            onOpenTaskRules = { viewModel.openTaskRulesDialog() },
            // 「一键生成待办」的开关。抽屉里那两行规则随它显隐。
            onSetQuickGenerateEnabled = { viewModel.setQuickGenerateEnabled(it) },
            onOpenAddCourse = { viewModel.openAddCourseDialog() },
            onEditCourse = { viewModel.openEditCourseDialog(it) },
            onDeleteCourse = { viewModel.confirmDeleteCourse(it) },
            // 「网页同步」是叠在抽屉之上的第二层：不收抽屉，
            // 关掉弹层回到抽屉，接着还能点下一行。
            onOpenWebSync = {
                webSyncViewModel?.refresh()
                webSyncVisible = true
            },
            // 「设置」是切页不是叠层：切页由 LaunchedEffect(currentTab) 统一收抽屉。
            //
            // 但**已经在设置页上时**（从设置页打开抽屉再点「设置」）要自己收：
            // 这时切页没发生，LaunchedEffect(currentTab) 不会重新触发，
            // 抽屉就留在屏幕上把设置页整个盖住 —— 用户点了「设置」却什么都没发生，
            // 而设置页里的入口（包括「使用引导」）全被挡在抽屉底下。
            onOpenSettings = {
                viewModel.setNavigationTab(NavigationTab.SETTINGS)
                if (state.currentTab == NavigationTab.SETTINGS) {
                    moreDrawerVisible = false
                }
            }
        )
        }
    }

    // 所有同窗口 overlay 与 SnackbarHost 放在同一个 Box 里，SnackbarHost 排在最后：
    // 同窗口 overlay 是靠**绘制顺序**决定谁压谁，而不是靠 zIndex。
    // SnackbarHost 留在 Scaffold 里的话会被上面每一层满屏 overlay 整个盖住，
    // 于是所有「在弹层里点的按钮」的结果提示都看不见 —— 保存、检查更新、删除课程全是。
    Box(modifier = Modifier.fillMaxSize()) {
        // 上手引导。放在这一摞 overlay 的**最下面**：
        // 它是入口层的东西，Snackbar 与别的弹层都该画在它上面，
        // 而不是被它盖住。引导的「去看看」是把引导**暂停**、去开目标功能，
        // 目标做完关掉之后引导自己接回来，所以两者不会同时在场
        // （同时在场的话遮罩压两遍、面板也糊成一堆）。
        if (state.isOnboardingGuideOpen) {
            OnboardingGuide(
                step = state.onboardingTarget,
                // 引导走几步取决于这个开关：关着是轻量三步，开着是完整五步。
                quickGenerateEnabled = state.isQuickGenerateEnabled,
                resumed = state.onboardingResumed,
                onDismiss = { viewModel.closeOnboardingGuide() },
                onNext = { viewModel.advanceOnboardingStep() },
                onOpenTarget = { viewModel.openOnboardingTarget(it) }
            )
        }

        // Inspect Course Linkage Sheet (课表课程详情与关联待办弹层：待办详情与编辑弹层置于其上层)
        state.inspectingCourse?.let { courseWithSlots ->
            val linkedTasks = state.tasks.filter { it.courseId == courseWithSlots.course.id }
            CourseLinkageSheet(
                courseWithSlots = courseWithSlots,
                linkedTasks = linkedTasks,
                customTypes = state.customTaskTypes,
                periodTable = state.periodTable,
                slotWeeks = state.slotWeeks,
                totalWeeks = state.totalWeeks,
                onDismiss = { viewModel.inspectCourse(null) },
                onToggleTaskComplete = { viewModel.toggleTaskComplete(it) },
                onToggleTaskStar = { viewModel.toggleTaskStar(it) },
                onInspectTask = { viewModel.inspectTask(it) },
                onAddNewTaskForCourse = {
                    val cId = courseWithSlots.course.id
                    viewModel.inspectCourse(null)
                    viewModel.openTaskEditor(cId)
                },
                onEditCourse = {
                    viewModel.inspectCourse(null)
                    viewModel.openEditCourseDialog(courseWithSlots)
                },
                onDeleteCourse = {
                    // 只开确认弹层，不在这一层就删：课程详情弹层留在这儿当背景，
                    // 用户点「取消」还能回到这门课的关联待办接着看。
                    viewModel.confirmDeleteCourse(courseWithSlots)
                }
            )
        }

        // 删除课程的二次确认。位置在课程详情弹层**之后**：兄弟节点里排得靠后的画在上面，
        // 所以它同时压在课程详情弹层和（更早绘制的）更多抽屉之上，两个入口共用这一份。
        state.deletingCourse?.let { course ->
            DeleteCourseConfirmDialog(
                courseName = course.course.name,
                slotCount = course.slots.size,
                // 待办数在这里数而不是存进状态：它是这一刻界面上已有的数据，
                // 存一份进 state 就多一个会和真实待办漂移的副本。
                linkedTaskCount = state.tasks.count { it.courseId == course.course.id },
                onDismiss = { viewModel.cancelDeleteCourse() },
                onConfirm = { viewModel.deleteCourse(course.course.id, course.course.name) }
            )
        }

        // 待办编辑弹层：卡片上点一下待办，进来的就是这一层。
        //
        // 这里是**唯一**的待办编辑入口 —— 原来的「详情弹层（只读）+ 编辑弹窗（表单）」
        // 两层已经合成这一层：标题、备注常驻可输入，分类 / 截止 / 课程就地可改，
        // 保存按钮固定在底部。
        state.taskEditor?.let { editor ->
            TaskEditorSheet(
                initialTask = editor.task,
                courses = state.courses,
                customTypes = state.customTaskTypes,
                preselectedCourseId = editor.preselectedCourseId,
                initialRecurringRule = editor.recurringRule,
                totalWeeks = state.totalWeeks,
                hasSemester = state.semester != null,
                onDismiss = { viewModel.closeTaskEditor() },
                onCreateTaskType = { viewModel.openNewTaskTypeDialog() },
                // 删完就把弹层收掉，否则它会停在一个已经不存在的待办上
                onDelete = { task ->
                    viewModel.closeTaskEditor()
                    viewModel.deleteTask(task)
                },
                onSave = { task, rule -> viewModel.saveTask(task, rule) }
            )
        }

        if (state.isTaskCategoryManageDialogOpen) {
            TaskCategoryManageDialog(
                customTypes = state.customTaskTypes,
                tasks = state.tasks,
                onDismiss = { viewModel.closeTaskCategoryManageDialog() },
                onDeleteCustomType = { viewModel.confirmDeleteTaskType(it) },
                onOpenNewTypeDialog = { viewModel.openNewTaskTypeDialog() }
            )
        }

        // 新建待办类型。放在编辑弹层与待办分类管理弹层**之上**：
        // 1. 类型可以在「给一条待办选类型」时新增，建完回到编辑弹层；
        // 2. 也可以在「待办分类管理」中新建分类，建完回到分类管理。
        // 因为 GlassOverlayHost 是同窗口 overlay，兄弟节点里排得靠后的画在上面，
        // 必须放在它们俩之后绘制，否则会被下层弹层遮罩与面板盖住导致无法交互。
        if (state.isNewTaskTypeDialogOpen) {
            NewTaskTypeDialog(
                onDismiss = { viewModel.closeNewTaskTypeDialog() },
                onCreate = { label, paletteIndex -> viewModel.createTaskType(label, paletteIndex) }
            )
        }

        state.deletingTaskType?.let { type ->
            val taskCount = remember(state.tasks, type.key) {
                state.tasks.count { it.taskType == type.key }
            }
            DeleteTaskTypeConfirmDialog(
                typeLabel = type.label,
                taskCount = taskCount,
                onDismiss = { viewModel.cancelDeleteTaskType() },
                onConfirm = { viewModel.deleteTaskType(type) }
            )
        }

        // 课程分类弹层（给所有课程逐门定类别）。
        //
        // 位置在**课程编辑弹层之前**：分类弹层的空态里有一个「去添加课程」，
        // 那个弹层要压在它上面（兄弟节点里排得靠后的画在上面）。
        // 顺序反过来就会变成「添加课程」被分类弹层盖住。
        if (state.isCourseCategoryDialogOpen) {
            CourseCategoryDialog(
                courses = state.coursesWithSlots,
                onSelectCategory = { course, category ->
                    viewModel.updateCourseCategory(course, category)
                },
                onAddCourse = { viewModel.openAddCourseDialog() },
                onDismiss = { viewModel.closeCourseCategoryDialog() }
            )
        }

        // Course Edit/Add Dialog (supports multi-slot, data-driven periods and week sets)
        if (state.isAddCourseDialogOpen) {
            CourseEditDialog(
                initialCourseWithSlots = state.editingCourseWithSlots,
                periodTable = state.periodTable,
                initialSlotWeeks = state.editingCourseWithSlots?.slots
                    ?.associate { it.id to (state.slotWeeks[it.id] ?: emptySet()) }
                    ?: emptyMap(),
                totalWeeks = state.totalWeeks,
                onDismiss = { viewModel.closeCourseDialog() },
                onSave = { course, slots -> viewModel.saveCourseWithSlots(course, slots) }
            )
        }

        // 考试编辑弹层：本地可改考场 / 座位 / 时刻，但教务网同步会整表覆盖回来。
        state.editingExam?.let { exam ->
            ExamEditDialog(
                entry = exam,
                onDismiss = { viewModel.closeExamEditor() },
                onSave = { classroom, seat, startMinute, endMinute ->
                    viewModel.saveExamEdit(exam, classroom, seat, startMinute, endMinute)
                }
            )
        }

        // 课表导入 / 导出
        if (state.isTransferDialogOpen) {
            val contentResolver = LocalContext.current.contentResolver
            ScheduleTransferDialog(
                strategy = state.importStrategy,
                preview = state.importPreview,
                issues = state.importIssues,
                errorMessage = state.importError,
                isBusy = state.isImporting,
                report = state.importReport,
                onStrategyChange = { viewModel.setImportStrategy(it) },
                onExport = { uri -> viewModel.exportSchedule(uri, contentResolver) },
                onImportUri = { uri -> viewModel.importFromUri(uri, contentResolver) },
                onCommit = { viewModel.commitImport() },
                onDismissReport = { viewModel.dismissImportReport() },
                onDismiss = { viewModel.closeTransferDialog() }
            )
        }

        // 「添加课程表」：课表 PDF / 截图 → OCR → 预览 → 写入。
        // 与下面那个整机备份弹层共用 importPreview / importReport，但不会同时打开。
        if (state.isAddTimetableDialogOpen) {
            val contentResolver = LocalContext.current.contentResolver
            AddTimetableDialog(
                strategy = state.importStrategy,
                preview = state.importPreview,
                issues = state.importIssues,
                recognitionNote = state.timetableRecognitionNote,
                errorMessage = state.importError,
                isBusy = state.isImporting,
                report = state.importReport,
                onStrategyChange = { viewModel.setImportStrategy(it) },
                onPickDocument = { uri -> viewModel.importFromDocumentUri(uri, contentResolver) },
                onCommit = { viewModel.commitImport() },
                // 「完成」与「取消」都直接收起这一层：这一层只服务「这一次识别」，
                // 留着空壳弹层等用户再点一次「关闭」是多一步无意义的动作。
                onDismissReport = { viewModel.closeAddTimetableDialog() },
                onDismiss = { viewModel.closeAddTimetableDialog() }
            )
        }

        // 「添加到桌面」：应用内一键钉小组件。
        //
        // 走 `requestPinAppWidget` 而不是引导去桌面的小组件面板 ——
        // HyperOS / MIUI 的面板会把第三方应用筛掉，那条路在这台机器上走不通。
        // 请求发出后由桌面自己弹确认框，所以这里**不关弹层**：
        // 用户可能想把两块都加上，一次点两次比关掉再进来省事。
        // 成没成由弹层自己回头看（小米桌面失败时是静默的，见 WidgetPinDialog）。
        if (state.isWidgetPinDialogOpen) {
            WidgetPinDialog(
                supported = WidgetPin.isSupported(LocalContext.current),
                onDismiss = { viewModel.closeWidgetPinDialog() }
            )
        }

        // WebDAV 同步。表单自己持有输入状态（地址 / 账号 / 密码），
        // 这里只把「已有的配置 + 当前同步状态 + 动作」递进去。
        if (state.isWebDavDialogOpen && webDavViewModel != null) {
            WebDavDialog(
                initialUrl = webDavViewModel.url,
                initialUsername = webDavViewModel.username,
                initialFileName = webDavViewModel.fileName,
                initialAutoSync = webDavViewModel.autoSync,
                hasSavedPassword = webDavViewModel.hasPassword,
                status = webDavStatus,
                running = webDavRunning,
                message = webDavMessage?.text,
                messageIsError = webDavMessage?.isError == true,
                onSaveAndTest = { url, user, password, autoSync, fileName ->
                    webDavViewModel.saveAndTest(url, user, password, autoSync, fileName)
                },
                onSyncNow = { webDavViewModel.syncNow() },
                onAutoSyncChange = { webDavViewModel.setAutoSync(it) },
                onDismiss = { viewModel.closeWebDavDialog() }
            )
        }

        // 本地提醒设置。和设置页里其它数据操作一样是一层弹层：
        // 设置页那一列只负责「点进来」，具体几项在这里摆开。
        if (state.isNotificationSettingsDialogOpen) {
            NotificationSettingsDialog(
                settings = state.notificationSettings,
                onDismiss = { viewModel.closeNotificationSettingsDialog() },
                onMasterEnabledChange = { viewModel.setNotificationsEnabled(it) },
                onDailyEnabledChange = { viewModel.setDailyBriefingEnabled(it) },
                onDailyMinuteChange = { viewModel.setDailyBriefingMinute(it) },
                onClassEnabledChange = { viewModel.setClassReminderEnabled(it) },
                onClassLeadChange = { viewModel.setClassLeadMinutes(it) },
                onTodoEnabledChange = { viewModel.setTodoReminderEnabled(it) },
                onTodoLeadChange = { viewModel.setTodoLeadMinutes(it) }
            )
        }

        // 自定义壁纸设置
        if (state.isWallpaperDialogOpen) {
            val contentResolver = LocalContext.current.contentResolver
            WallpaperSettingDialog(
                currentConfig = state.wallpaperConfig,
                onDismiss = { viewModel.closeWallpaperDialog() },
                onSelectPreset = { presetId -> viewModel.applyPresetWallpaper(presetId) },
                onSelectCustom = { uri -> viewModel.applyCustomWallpaper(uri, contentResolver) },
                onResetDefault = { viewModel.resetToDefaultWallpaper() },
                onUpdateDimOpacity = { opacity -> viewModel.setWallpaperDimOpacity(opacity) },
                onUpdateSoftFocus = { value -> viewModel.setWallpaperSoftFocus(value) }
            )
        }

        // 「天气」设置弹层：AQI 口径 / 天气源 / 所在城市。
        if (state.isWeatherDialogOpen) {
            WeatherSettingsDialog(
                aqiStandard = state.aqiStandard,
                onAqiStandardChange = { viewModel.setAqiStandard(it) },
                sourceKind = state.weatherSourceKind,
                onSourceKindChange = { viewModel.setWeatherSourceKind(it) },
                location = state.weatherLocation,
                onCityChange = { viewModel.setWeatherCity(it) },
                onDismiss = { viewModel.setWeatherDialogOpen(false) }
            )
        }

        // 「学在浙大」配置弹层：账号绑定入口与两个界面开关都收在这里。
        if (state.isZjuConfigDialogOpen) {
            ZjuConfigDialog(
                boundStudentId = state.boundStudentId,
                loginPromptSuppressed = state.isQuickLoginPromptSuppressed,
                dashboardCardVisible = state.isCoursesTodoDashboardVisible,
                onDismiss = { viewModel.setZjuConfigDialogOpen(false) },
                onOpenAccount = { viewModel.openCloudAccountDialog() },
                onLoginPromptSuppressedChange = { viewModel.setZjuSuppressLoginPrompt(it) },
                onDashboardCardVisibleChange = { viewModel.setShowDashboardCourseTodo(it) }
            )
        }

        // 「学在绍大」弹层：读学校校历网页 → 选学期导入。
        if (state.isUsxDialogOpen) {
            UsxDialog(
                url = state.usxUrl,
                isLoading = state.isUsxLoading,
                error = state.usxError,
                calendar = state.usxCalendar,
                onUrlChange = { viewModel.setUsxUrl(it) },
                onFetch = { viewModel.fetchUsxCalendar() },
                onImport = { viewModel.importUsxTerm(it) },
                onDismiss = { viewModel.closeUsxDialog() }
            )
        }

        // 教务网账户与云端同步弹层
        if (state.isCloudAccountDialogOpen) {
            CloudAccountDialog(
                boundStudentId = state.boundStudentId,
                isRememberCredentials = state.isRememberCredentials,
                lastSyncTimestamp = state.lastSyncTimestamp,
                lastSyncAttemptTime = state.lastSyncAttemptTime,
                lastSyncFailureKind = state.lastSyncFailureKind,
                isSyncing = state.isSyncing,
                zjuTermOptions = state.zjuTermOptions,
                syncFailure = state.syncFailure,
                errorMessage = state.zjuError,
                onLoadTerms = { viewModel.loadZjuTerms() },
                onSyncWithCredentials = { id, pass, option, remember ->
                    viewModel.syncFromCloud(id, pass, option, remember)
                },
                onQuickSync = { viewModel.syncWithSavedCredentials() },
                onClearAccount = { viewModel.clearSavedAccount() },
                onDismiss = { viewModel.closeCloudAccountDialog() }
            )
        }

        // 快速绑定浙大账号弹窗（从总览页翻面卡触发）
        if (state.isQuickZjuLoginDialogOpen) {
            QuickZjuLoginDialog(
                initialStudentId = state.boundStudentId ?: "",
                onConfirm = { id, pass ->
                    viewModel.saveZjuCredentialsAndSyncTodos(id, pass)
                },
                onDismiss = { viewModel.setQuickZjuLoginDialogOpen(false) }
            )
        }

        // 学在浙大待办详情弹窗（点总览页主卡背面的作业小卡进来）
        //
        // 位置在「快速绑定浙大账号」之后、「本学期校历」之前：
        // 它是从那张小卡直接点出来的，层级上属于同一条链路。
        state.inspectingCoursesTodo?.let { todo ->
            CoursesTodoDetailDialog(
                item = todo,
                detail = state.coursesTodoDetail,
                isLoading = state.isCoursesTodoDetailLoading,
                error = state.coursesTodoDetailError,
                isAdded = todo.id in state.coursesTodoAddedIds,
                // 弹层里要显示「这条作业会挂到哪门课上」，所以这里先算一次匹配。
                //
                // 用 remember 记着：弹层的进出场动画每帧都会重组一次标题与正文，
                // 现算就是每帧都把整张课表拿去比一遍。
                matchedCourse = remember(todo.id, state.courses) {
                    matchCourse(todo.courseName, state.courses)?.course
                },
                onAddToMiuList = { viewModel.addCoursesTodoToMiuList(todo) },
                onDismiss = { viewModel.closeCoursesTodoDetail() }
            )
        }

        // 本学期校历
        if (state.isAcademicCalendarDialogOpen) {
            val calendarResolver = LocalContext.current.contentResolver
            AcademicCalendarDialog(
                semester = state.semester,
                periodTable = state.periodTable,
                existingNoClass = state.noClassDays,
                existingMakeup = state.makeupDays,
                // 官方那份与用户自己那份分两块摆，所以这两项与 semester 无关、各自独立。
                preset = state.zjuPreset,
                isPresetLoading = state.isZjuPresetLoading,
                isCheckingUpdate = state.isCheckingCalendarUpdate,
                pendingPreset = state.pendingPreset,
                availableTerms = state.zjuAvailableTerms,
                onPreviewTerm = { term -> viewModel.previewZjuTerm(term) },
                calendarDiff = state.calendarDiff,
                isDiffOpen = state.isCalendarDiffOpen,
                onCheckUpdate = { viewModel.checkCalendarUpdate() },
                onPreviewDiff = { viewModel.previewPendingPreset() },
                onDismissDiff = { viewModel.dismissCalendarDiff() },
                onConfirmApply = { viewModel.confirmApplyPreset() },
                onSave = { sem, periods, noClass, makeup ->
                    viewModel.saveAcademicCalendar(sem, periods, noClass, makeup)
                },
                draft = state.calendarOcrDraft,
                isDraftImporting = state.isCalendarImporting,
                draftError = state.calendarImportError,
                onCalendarDocument = { uri -> viewModel.importCalendarFromUri(uri, calendarResolver) },
                onDismiss = {
                    viewModel.clearCalendarOcrDraft()
                    viewModel.closeAcademicCalendarDialog()
                }
            )
        }

        // Quick Generate Dialog
        if (state.isQuickGenerateDialogOpen) {
            QuickGenerateDialog(
                candidateTasks = state.candidateTasksForPreview,
                week = state.quickGenerateWeek ?: state.currentWeek,
                preStudyLastWeek = state.quickGeneratePreStudyLastWeek
                    ?: state.quickGenerateWeek
                    ?: state.currentWeek,
                customTypes = state.customTaskTypes,
                onDismiss = { viewModel.closeQuickGenerateDialog() },
                onConfirm = { viewModel.confirmGenerateTasks(it) }
            )
        }

        // Category Rules Configuration Dialog
        if (state.isCategoryRulesDialogOpen) {
            CategoryRulesDialog(
                rules = state.categoryRules,
                // 批量设置的波及范围要显式告诉用户：改的不是这一行，而是这一类下的每一门课。
                courseCountByCategory = state.courses.groupingBy { it.category }.eachCount(),
                onDismiss = { viewModel.closeCategoryRulesDialog() },
                onApply = { viewModel.applyCategoryRules(it) }
            )
        }

        // 课程 × 类型的生成规则
        if (state.isTaskRulesDialogOpen) {
            TaskRulesDialog(
                courses = state.courses,
                taskRules = state.taskRules,
                onDismiss = { viewModel.closeTaskRulesDialog() },
                onSaveRule = { courseId, type, spec ->
                    viewModel.saveTaskRule(courseId, type, spec)
                },
                onToggleEnabled = { courseId, type, enabled ->
                    viewModel.setCourseTaskEnabled(courseId, type, enabled)
                }
            )
        }

        // Week Picker Dialog
        if (state.isWeekPickerDialogOpen) {
            WeekPickerDialog(
                currentWeek = state.currentWeek,
                selectedWeek = state.selectedWeek,
                totalWeeks = state.totalWeeks,
                onDismiss = { viewModel.closeWeekPicker() },
                onSelectWeek = { viewModel.selectWeek(it) }
            )
        }

        // 网页同步。放在 Snackbar **之前**：Snackbar 要画在它上面，
        // 否则「已允许，网页端会自己连上」那句话会被弹层挡住。
        if (webSyncVisible && webSyncViewModel != null) {
            WebSyncDialog(
                running = webSyncState.running,
                addresses = webSyncState.addresses,
                port = webSyncState.port,
                pairedDevices = webSyncState.pairedDevices,
                pendingPairings = webSyncState.pendingPairings,
                hasPasscode = webSyncState.hasPasscode,
                localLatestEditAt = webSyncState.localLatestEditAt,
                remoteLatestEditAt = webSyncState.remoteLatestEditAt,
                onToggleService = { enabled -> webSyncViewModel.setServiceEnabled(enabled) },
                onApprove = { requestId -> webSyncViewModel.approve(requestId) },
                onDeny = { requestId -> webSyncViewModel.deny(requestId) },
                onRevoke = { deviceId -> webSyncViewModel.revoke(deviceId) },
                onRequestSync = { direction -> webSyncViewModel.requestSync(direction) },
                onSetPasscode = { passcode -> webSyncViewModel.setPasscode(passcode) },
                onDismiss = { webSyncVisible = false }
            )
        }

        // 勾掉待办前的二次确认。
        //
        // 位置在**所有弹层之后**：勾选入口有三个（总览 / 清单 / 课程详情弹层），
        // 确认弹层必须压在那三个之上 —— 否则从课程详情弹层里点圆圈时，
        // 确认框会被课程详情面板的遮罩盖住，用户只看到「点了一下没反应」。
        //
        // 它是**同窗口 overlay**：兄弟节点里排得靠后的画在上面，
        // 所以放在这一摞的最后（Snackbar 之前）就对。
        state.confirmingTaskComplete?.let { task ->
            TaskCompleteConfirmDialog(
                task = task,
                onDismiss = { viewModel.cancelTaskCompleteConfirm() },
                onConfirm = { viewModel.confirmTaskComplete() }
            )
        }

        // 「发现新版本」弹层。
        //
        // 位置在**其他弹层之后**：检查是在设置页点的，但用户可能已经翻到别的页面，
        // 提示必须压在那上面 —— 否则会被课程详情这类面板的遮罩盖住，
        // 看着像「点了没反应」。
        state.appUpdateAvailable?.let { update ->
            AppUpdateDialog(
                latestVersion = update.latestVersion,
                currentVersion = BuildConfig.VERSION_NAME,
                onOpenReleasePage = {
                    viewModel.dismissAppUpdate()
                    try {
                        uriHandler.openUri(update.releasePageUrl)
                    } catch (_: Exception) {}
                },
                onDismiss = { viewModel.dismissAppUpdate() }
            )
        }

        // 贴底 + 让开导航栏和浮岛导航。
        //
        // 原来只避让了导航栏，浮岛导航（总览/课表/清单）就压在 Snackbar 上面：
        // 窄屏上 Snackbar 那一行正好被浮岛盖住，文字读不出来（实测截图里
        // 「第 6 周作业与实验报告，预习取至第 7 周末…」被浮岛切成两半）。
        // 浮岛是 64dp 高 + 上下 14dp 留白，这里用 [islandBottomInset] 让开整块。
        SnackbarHost(
            snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = islandBottomInset())
                .navigationBarsPadding()
        )
    }
}
