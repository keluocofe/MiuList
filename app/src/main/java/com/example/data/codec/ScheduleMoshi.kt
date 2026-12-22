package com.example.data.codec

import com.example.data.calendar.TweakKind
import com.example.data.calendar.TweakKindJsonAdapter
import com.squareup.moshi.Moshi

/**
 * 课表 / 快照相关 DTO 共用的 Moshi 实例。
 *
 * ## 为什么必须是「共用一个」
 *
 * [TweakKind] 是枚举，而 `TweakDto.tweakType` 直接用它做字段类型。Moshi 的代码生成
 * 只对基本类型向 Moshi 查适配器，枚举默认走 `StandardJsonAdapters.EnumJsonAdapter`
 * —— 它在构造时反射调用 `enumClass.getField(常量名)`。
 *
 * R8 发布包（slim 变体）会改写/裁剪枚举的静态字段，于是这一步抛
 * `NoSuchFieldException: CLEAR`，**第一次构造含 `calendar` 的适配器就直接崩**。
 * 网页同步的 `WebSyncApi` 曾经自己 `Moshi.Builder().build()`（没挂自定义适配器），
 * `WebSnapshotDto` 里嵌着 `CalendarDto`，结果在瘦身包里一点「网页同步」就崩。
 *
 * 注册 [TweakKindJsonAdapter] 后枚举的读写都走显式适配器，不再经过反射查找字段。
 * **任何解析/序列化课表 DTO 的地方都必须从这里拿 Moshi**（`JsonScheduleCodec`、
 * `WebSyncApi`、WebDAV 文档编解码），不要再各自 `Moshi.Builder().build()`。
 */
object ScheduleMoshi {

    val instance: Moshi = Moshi.Builder()
        .add(TweakKind::class.java, TweakKindJsonAdapter())
        .build()
}
