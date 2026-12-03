package com.example.ui.screens

import android.app.job.JobScheduler
import android.content.Context
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 设置页的「小组件刷新」入口。
 *
 * 这条入口是**用户可执行的最后一道兜底**：卡片停更时，应用得有一处能说清
 * 「断在哪一条」，并且当场把两条通路重排一次。所以至少要守住三件事：
 *  1. 这一行在设置里找得到、点得开；
 *  2. 弹层里两条通路的状态都写出来（不是只画个开关）；
 *  3. 点「立即刷新」真的把周期作业排上了 —— 纯文案变化不算修好。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsScreenWidgetRefreshTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun openDialog() {
        composeTestRule.setContent {
            SettingsScreen(
                onOpenTransferDialog = {},
                onOpenCategoryManageDialog = {}
            )
        }
        composeTestRule.onNodeWithTag("settings_list")
            .performScrollToNode(hasText("小组件刷新"))
        composeTestRule.onNodeWithTag("open_widget_refresh_row").performClick()
        // 玻璃弹层有入场动画：不等它跑完，内容的尺寸还是 0，assertIsDisplayed 会失败
        composeTestRule.mainClock.advanceTimeBy(1000)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("widget_refresh_dialog_content", useUnmergedTree = true)
            .assertExists()
    }

    @Test
    fun `设置页有小组件刷新入口且能打开弹层`() {
        openDialog()

        // 两条通路都必须在弹层里如实显示出来
        composeTestRule.onNodeWithText("精确闹钟").assertExists()
        composeTestRule.onNodeWithText("周期作业").assertExists()
    }

    @Test
    fun `立即刷新会把周期作业排上`() {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        // 先清干净，免得别的用例排过之后这条变成「本来就有」的假阳性
        scheduler.cancelAll()

        openDialog()
        composeTestRule.onNodeWithTag("widget_refresh_now_button").performClick()
        composeTestRule.mainClock.advanceTimeBy(500)
        composeTestRule.waitForIdle()

        assertTrue(
            "点完「立即刷新」之后，周期作业必须在系统里挂着",
            scheduler.allPendingJobs.isNotEmpty()
        )
        // 按钮变成「再刷新一次」：用户能看出这一下确实生效了，而不是点了个哑巴按钮
        composeTestRule.onNodeWithText("再刷新一次").assertExists()
    }
}
