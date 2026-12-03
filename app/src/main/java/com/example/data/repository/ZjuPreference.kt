package com.example.data.repository

import android.content.Context

/**
 * 「学在浙大」这一块的界面偏好。
 *
 * 与 [QuickGeneratePreference]、[TaskCompleteConfirmPreference] 同类：是用户的一个
 * **界面开关**，不是一条业务数据 —— 没有表、没有行、没有 JOIN，也不参与整机快照导出。
 *
 * 两个开关互相独立：
 *
 * - [suppressLoginPrompt]：未绑定凭据时，刷新学在浙大待办不再主动弹出快速登录弹窗。
 *   默认关闭（照常提示）：没绑定的人第一次进来应当被引导去绑定；有些人不打算用这个
 *   功能，提示就是打扰，可以在这里关掉。
 *
 * - [showDashboardCard]：总览主卡背面的「学在浙大待交作业」那一列显不显示。
 *   默认开启。关掉之后总览主卡只剩正面（日期 + 天气），也不再能翻到背面。
 */
class ZjuPreference(
    context: Context,
    prefName: String = PREFS_NAME
) {

    private val prefs = context.applicationContext
        .getSharedPreferences(prefName, Context.MODE_PRIVATE)

    /** 未绑定凭据时，是否不再主动弹出快速登录提示。默认 false（照常提示）。 */
    var suppressLoginPrompt: Boolean
        get() = prefs.getBoolean(KEY_SUPPRESS_LOGIN, DEFAULT_SUPPRESS_LOGIN)
        set(value) {
            prefs.edit().putBoolean(KEY_SUPPRESS_LOGIN, value).apply()
        }

    /** 总览主卡背面是否显示学在浙大待办卡片。默认 true（显示）。 */
    var showDashboardCard: Boolean
        get() = prefs.getBoolean(KEY_SHOW_DASHBOARD_CARD, DEFAULT_SHOW_DASHBOARD_CARD)
        set(value) {
            prefs.edit().putBoolean(KEY_SHOW_DASHBOARD_CARD, value).apply()
        }

    companion object {
        const val DEFAULT_SUPPRESS_LOGIN = false
        const val DEFAULT_SHOW_DASHBOARD_CARD = true

        private const val PREFS_NAME = "miulist_zju_prefs"
        private const val KEY_SUPPRESS_LOGIN = "zju_suppress_login_prompt"
        private const val KEY_SHOW_DASHBOARD_CARD = "zju_show_dashboard_card"
    }
}
