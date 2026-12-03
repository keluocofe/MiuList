package com.example.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast

/**
 * 应用内「一键添加到桌面」。
 *
 * **为什么需要这条路**：小组件只能由桌面去添加，正常入口是「桌面长按 → 小组件」面板。
 * 但 HyperOS / MIUI 的桌面面板**只列它认可的应用**（实测：逐屏扫完 39 个应用，
 * MiuList 在两个应用之间那一格都没有出现），provider 注册、`previewImage`、
 * 改名全都改过也不进列表。面板这条路在用户的机器上就是走不通的。
 *
 * `AppWidgetManager.requestPinAppWidget` 绕开了那个面板：它把「请把这块 provider
 * 钉到桌面」直接交给桌面的 `AppWidgetHost`，桌面自己弹一个确认框，成功后直接落在
 * 当前屏。列表怎么筛都不影响这一条 —— 因为这里没有列表。
 *
 * 桌面不支持（`isRequestPinAppWidgetSupported` 为 false，或系统低于 8.0）时
 * **不静默失败**：调用方据此改文案，让用户去面板里找，而不是按了没反应。
 */
enum class WidgetKind(val label: String, val providerClass: Class<*>) {
    /** 课程表：2×3，今天的课与节次。 */
    SCHEDULE("课程表", ScheduleWidgetProvider::class.java),

    /** 待办清单：2×2，可横向 / 纵向拉伸。 */
    TODO("待办清单", TodoWidgetProvider::class.java)
}

object WidgetPin {

    /** 桌面是否实现了「应用内请求添加」。 */
    fun isSupported(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        return AppWidgetManager.getInstance(context).isRequestPinAppWidgetSupported
    }

    /**
     * 当前已经钉在桌面上的 [kind] 小组件数量。
     *
     * 用来判断一次 `requestPinAppWidget` 到底成没成：桌面会把小组件绑到这个
     * provider 上，绑成功后 `getAppWidgetIds` 就会多一条。**这是唯一可靠的判据** ——
     * 小米桌面失败时既不弹提示也不发成功回调，界面上完全看不出发生过什么。
     */
    fun boundCount(context: Context, kind: WidgetKind): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return 0
        return runCatching {
            AppWidgetManager.getInstance(context)
                .getAppWidgetIds(ComponentName(context, kind.providerClass))
                .size
        }.getOrDefault(0)
    }

    /**
     * 把 [kind] 这块 provider 交给桌面去钉。
     *
     * @return true = 请求已经交给桌面（桌面随后会自己弹确认框），
     *         false = 这台设备的桌面不支持，调用方要给出替代路径。
     */
    fun request(context: Context, kind: WidgetKind): Boolean {
        if (!isSupported(context)) return false
        val manager = AppWidgetManager.getInstance(context)
        val provider = ComponentName(context, kind.providerClass)

        // 成功回调走**自己**的 PendingIntent：桌面发广播时用的是我们（创建者）的身份，
        // 所以这个 receiver 可以继续 `exported=false`。
        // requestCode 用 ordinal —— 两个 provider 各挂一个，别互相覆盖。
        val callback = PendingIntent.getBroadcast(
            context,
            kind.ordinal,
            Intent(context, WidgetPinResultReceiver::class.java).apply {
                action = WidgetPinResultReceiver.ACTION_PINNED
                putExtra(WidgetPinResultReceiver.EXTRA_LABEL, kind.label)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return runCatching {
            manager.requestPinAppWidget(provider, null, callback)
        }.getOrElse { false }
    }
}

/**
 * 钉成功之后弹一句「已添加到桌面」。
 *
 * 桌面自己也会提示，但不同桌面的提示时长、位置都不一样（有的只在底部闪一下），
 * 用户按完按钮回到桌面时未必看得到。这一句是**在这个 App 的语义里**的确认，
 * 也让「按了没反应」和「按了但桌面拒绝了」这两种情况区分得开。
 */
class WidgetPinResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_PINNED) return
        val label = intent.getStringExtra(EXTRA_LABEL) ?: "小组件"
        Toast.makeText(context, "$label 已添加到桌面", Toast.LENGTH_SHORT).show()
    }

    companion object {
        const val ACTION_PINNED = "com.example.widget.action.WIDGET_PINNED"
        const val EXTRA_LABEL = "label"
    }
}
