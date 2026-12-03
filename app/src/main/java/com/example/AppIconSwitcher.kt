package com.example

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.annotation.DrawableRes

/**
 * 两套可切换的桌面图标，各自对应 [com.example.MainActivity] 的一个 activity-alias（见 Manifest）。
 *
 * [preview] 必须用 `drawable-nodpi` 下的独立 PNG，不能直接用 `R.mipmap.ic_launcher_*`：
 * API 26+ 上那个名字会被 `mipmap-anydpi-v26` 的 adaptive-icon XML 覆盖，
 * `painterResource` 解析到 XML 会抛 `Only VectorDrawables and rasterized asset types are supported`。
 */
enum class AppIconStyle(
    val alias: String,
    val label: String,
    @DrawableRes val preview: Int
) {
    V("LauncherIconV", "完成", R.drawable.app_icon_preview_v),
    UMBRELLA("LauncherIconUmbrella", "缪", R.drawable.app_icon_preview_umbrella)
}

/**
 * 应用内切换桌面图标。
 *
 * Android 没有「运行时替换 application icon」的 API：图标挂在**启动器入口组件**上，
 * 所以用多个 [activity-alias][AppIconStyle.alias] 指向同一个 Activity，
 * 由 [PackageManager.setComponentEnabledSetting] 决定哪个入口有效。
 *
 * 界面显示**以 PackageManager 的实际状态为准**（[current]）；SharedPreferences 里只记
 * 「用户想要哪一套」，用于进程启动时校正 —— 切换过程被系统回滚、或清数据后组件状态
 * 与用户选择不一致时，[reconcile] 会把两者拉回一致。
 */
object AppIconSwitcher {

    private const val TAG = "AppIconSwitcher"
    private const val PREFS = "app_icon"
    private const val KEY_DESIRED = "desired_alias"

    /**
     * 别名类的包名来自**源码包**（[MainActivity] 所在包），不是 `context.packageName`。
     *
     * Manifest 里 `<activity-alias android:name=".LauncherIconV">` 的相对名由构建期
     * `namespace`（`com.example`）展开，而运行时 `packageName` 是 `applicationId`
     * （`com.aistudio.scheduletodo.unmq`）。两者本工程并不相同，用 `packageName`
     * 拼类名会得到 `com.aistudio.scheduletodo.unmq.LauncherIconV` —— 组件不存在，
     * `setComponentEnabledSetting` 抛 IllegalArgumentException，切换永远失败。
     */
    private val aliasPackage: String = MainActivity::class.java.name.substringBeforeLast('.')

    private fun component(context: Context, style: AppIconStyle): ComponentName =
        ComponentName(context.packageName, "$aliasPackage.${style.alias}")

    private fun isEnabled(context: Context, style: AppIconStyle): Boolean =
        when (context.packageManager.getComponentEnabledSetting(component(context, style))) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED -> false
            // 从未被动过：按 Manifest 的 android:enabled 判断，只有 V 是 true。
            else -> style == AppIconStyle.V
        }

    /** 当前生效的图标。两个别名同时启用/禁用属于异常状态，一律回退到 V。 */
    fun current(context: Context): AppIconStyle =
        if (isEnabled(context, AppIconStyle.UMBRELLA) && !isEnabled(context, AppIconStyle.V)) {
            AppIconStyle.UMBRELLA
        } else {
            AppIconStyle.V
        }

    /**
     * 切到 [style]：**先启用目标、再禁用其余**，保证任何时刻都至少有一个启动器入口。
     *
     * 两步分别捕获异常，最后再读一次系统状态确认结果 —— 不只依赖「调用没抛异常」判断成功。
     *
     * @return `null` 表示已完全生效；否则是给界面展示的未完成原因（目标可能已启用，
     *   只是旧图标没隐藏掉，此时界面应显示目标为选中态）。
     */
    fun apply(context: Context, style: AppIconStyle): String? {
        val manager = context.packageManager
        try {
            manager.setComponentEnabledSetting(
                component(context, style),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )
        } catch (error: Exception) {
            Log.w(TAG, "enable alias ${style.alias} rejected", error)
            return "启用「${style.label}」被系统拒绝：${describe(error)}"
        }

        val leftover = mutableListOf<AppIconStyle>()
        AppIconStyle.entries.filter { it != style }.forEach { other ->
            try {
                manager.setComponentEnabledSetting(
                    component(context, other),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP
                )
            } catch (error: Exception) {
                Log.w(TAG, "disable alias ${other.alias} rejected", error)
                leftover += other
            }
        }

        if (!isEnabled(context, style)) {
            return "系统未接受切换：目标图标仍处于禁用状态"
        }
        writeDesired(context, style)
        if (leftover.isNotEmpty()) {
            val names = leftover.joinToString("、") { it.label }
            return "「${style.label}」已启用，但旧图标「$names」未能隐藏（系统限制）"
        }
        return null
    }

    /** 进程启动时校正图标状态，确保用户选的与系统里生效的一致。 */
    fun reconcile(context: Context) {
        val desired = readDesired(context) ?: return
        if (current(context) == desired) return
        Log.i(TAG, "reconciling launcher icon to ${desired.alias}")
        apply(context, desired)
    }

    private fun describe(error: Exception): String =
        "${error.javaClass.simpleName}: ${error.message ?: "系统未说明原因"}"

    private fun writeDesired(context: Context, style: AppIconStyle) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_DESIRED, style.alias)
            .apply()
    }

    private fun readDesired(context: Context): AppIconStyle? {
        val alias = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_DESIRED, null) ?: return null
        return AppIconStyle.entries.firstOrNull { it.alias == alias }
    }
}
