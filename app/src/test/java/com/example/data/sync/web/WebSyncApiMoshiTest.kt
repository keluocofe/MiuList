package com.example.data.sync.web

import com.example.data.calendar.TweakKind
import com.example.data.codec.CalendarDto
import com.example.data.codec.ScheduleMoshi
import com.example.data.codec.TweakDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * 钉住网页同步的 JSON 编解码实例。
 *
 * ## 这段测试是为了防止一个真出现过的崩溃复现
 *
 * 瘦身包（R8）里，`WebSyncApi` 曾自己 `Moshi.Builder().build()` 解析
 * [WebSnapshotDto]。这个 DTO 嵌着 [CalendarDto]，里面的 `TweakDto.tweakType`
 * 是枚举 [TweakKind]，没注册自定义适配器时 Moshi 会生成反射枚举适配器，
 * 在 R8 包里构造时就抛 `NoSuchFieldException: CLEAR` —— 用户点「网页同步」开关
 * 当场闪退。修法只有一条：和 `JsonScheduleCodec` 共用带 TweakKind 适配器的
 * [ScheduleMoshi]。任何一处改回裸 Moshi，这个测试就会红。
 */
class WebSyncApiMoshiTest {

    @Test
    fun `网页同步用的是带 TweakKind 适配器的共用 Moshi`() {
        assertSame(
            "网页同步的 Moshi 必须是 ScheduleMoshi.instance（否则 R8 包里会崩）",
            ScheduleMoshi.instance,
            webSyncMoshi(),
        )
    }

    @Test
    fun `快照里的校历调休能正常编解码为字符串`() {
        val adapter = webSyncMoshi().adapter(WebSnapshotDto::class.java)
        val snapshot = WebSnapshotDto(
            revision = 7,
            calendar = CalendarDto(
                tweaks = listOf(
                    TweakDto(tweakType = TweakKind.CLEAR, description = "国庆", from = 20261001, to = 20261007),
                    TweakDto(tweakType = TweakKind.MOVE, description = "调休补课", from = 20261002, to = 20261017),
                )
            ),
        )

        val json = adapter.toJson(snapshot)
        val back = adapter.fromJson(json)!!

        assertEquals("Clear", back.calendar?.tweaks?.get(0)?.tweakType?.label)
        assertEquals(TweakKind.CLEAR, back.calendar?.tweaks?.get(0)?.tweakType)
        assertEquals(TweakKind.MOVE, back.calendar?.tweaks?.get(1)?.tweakType)
    }
}
