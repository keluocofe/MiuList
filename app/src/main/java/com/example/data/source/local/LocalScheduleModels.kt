package com.example.data.source.local

/**
 * 本地课表截图 / 照片 OCR 导入的中间模型。
 *
 * 与浙大教务网链路平行：那条链路把 `kbList` 行映射成 [com.example.data.codec.CourseBundle]，
 * 这条链路把 OCR 文本块映射成 [LocalCourse]，最后由 [LocalDocumentImporter] 折成同一个
 * [com.example.data.codec.ScheduleBundle]，走既有的「解码 → 校验 → 预览 → 提交」管线。
 *
 * 这里刻意不依赖 Android / Room / 协程，纯 Kotlin，可在普通 JUnit 里直接测。
 */

/**
 * 一条 OCR 文本块（一行或一个词）的归一化结果。坐标系取页面 / 图片像素，原点左上。
 *
 * @param text 识别出的原文，未做字段切分
 * @param left 左边界 x
 * @param top 上边界 y
 * @param right 右边界 x
 * @param bottom 下边界 y
 */
data class OcrTextBlock(
    val text: String,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

/** 一个上课时段。字段口径与 [com.example.data.codec.SlotBundle] 对齐。 */
data class LocalSlot(
    /** 星期几：1 = 周一 … 7 = 周日。 */
    val dayOfWeek: Int,
    /** 起始节次，从 1 开始。 */
    val startPeriod: Int,
    /** 结束节次（含）。 */
    val endPeriod: Int,
    val classroom: String,
    /** 展开后的周号集合；null / 空 = 每周。 */
    val weeks: List<Int>?
)

/** 一门课：同名同学历的多个时段合并到同一条下。 */
data class LocalCourse(
    val name: String,
    val code: String?,
    val teacher: String?,
    val slots: List<LocalSlot>
)

/** 解析结果。被跳过的条目进导入预览的「问题」清单，不静默丢弃。 */
data class LocalScheduleOutcome(
    val courses: List<LocalCourse>,
    val skipped: Int,
    val skipReason: String?
)
