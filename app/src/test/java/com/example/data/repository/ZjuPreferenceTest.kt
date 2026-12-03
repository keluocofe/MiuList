package com.example.data.repository

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 「学在浙大」偏好的默认值与持久化。
 *
 * - 登录提示默认照常弹出（[ZjuPreference.DEFAULT_SUPPRESS_LOGIN] = false）；
 * - 总览卡片默认显示（[ZjuPreference.DEFAULT_SHOW_DASHBOARD_CARD] = true）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ZjuPreferenceTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun newPrefs(): ZjuPreference =
        ZjuPreference(context, "test_zju_prefs_${System.nanoTime()}")

    @Test
    fun `默认照常提示登录`() {
        assertFalse(newPrefs().suppressLoginPrompt)
    }

    @Test
    fun `默认显示总览待办卡片`() {
        assertTrue(newPrefs().showDashboardCard)
    }

    @Test
    fun `两个开关写进去之后重启仍保留`() {
        val prefName = "test_zju_prefs_${System.nanoTime()}"
        val first = ZjuPreference(context, prefName)
        first.suppressLoginPrompt = true
        first.showDashboardCard = false

        val second = ZjuPreference(context, prefName)
        assertTrue(second.suppressLoginPrompt)
        assertFalse(second.showDashboardCard)

        second.suppressLoginPrompt = false
        second.showDashboardCard = true
        val third = ZjuPreference(context, prefName)
        assertFalse(third.suppressLoginPrompt)
        assertTrue(third.showDashboardCard)
    }
}
