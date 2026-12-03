package com.example.widget

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 「醒后补齐」那条周期作业的注册逻辑。
 *
 * 守两件事：
 *  1. 能挂上去，且是**周期**作业（一次性作业跑完就没了，一夜过去照样不复原）；
 *  2. 反复调用不会重复注册 —— 同 id 再 schedule 一次会把周期计时清零，
 *     而 `onUpdate` 一天会被调很多次，每次都重置等于永不触发。
 *
 * 这两条都是「静默失效」型的错误：作业挂了但没挂上、或者周期被无限推后，
 * 桌面上完全没有可见症状，只会在某天早上发现卡片还是昨天的。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetJobSchedulerTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun scheduler(): JobScheduler = context.getSystemService(JobScheduler::class.java)

    @Test
    fun `挂上去的是一条周期作业`() {
        WidgetJobScheduler.ensure(context)

        val jobs = scheduler().allPendingJobs
        assertEquals(1, jobs.size)

        val info: JobInfo = jobs.first()
        assertTrue("必须是周期作业", info.isPeriodic())
        assertTrue("必须跨重启存活", info.isPersisted())
        assertEquals(WidgetRefreshJobService::class.java.name, info.service.className)
    }

    @Test
    fun `重复调用不会重排周期`() {
        WidgetJobScheduler.ensure(context)
        val first = scheduler().allPendingJobs.first()

        WidgetJobScheduler.ensure(context)
        WidgetJobScheduler.ensure(context)

        val jobs = scheduler().allPendingJobs
        assertEquals("同 id 只该有一条", 1, jobs.size)
        assertEquals(first.id, jobs.first().id)
    }
}
