package com.example.data.source.local

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import com.example.data.codec.AutomationBundle
import com.example.data.codec.CourseBundle
import com.example.data.codec.JsonScheduleCodec
import com.example.data.codec.ProvenanceBundle
import com.example.data.codec.ScheduleBundle
import com.example.data.codec.SlotBundle
import com.example.data.codec.TimetableBlockBundle
import com.example.data.model.COURSE_PALETTE
import com.example.data.model.CourseKeys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

/** 本地文档导入失败时抛出，消息直接进导入预览的错误条。 */
class LocalImportException(message: String) : Exception(message)

/**
 * 一次识别的过程摘要。**给用户看的**，不是日志：
 * 「无法识别」四个字什么都没说明，用户既不知道是文件坏了、页是白的，
 * 还是文字认出来了但排不出课表 —— 而这三种的处理办法完全不同。
 */
data class RecognitionSummary(
    /** PDF 页数；图片恒为 1。 */
    val pageCount: Int,
    /** 真正吐出文字块的页数。 */
    val pagesWithText: Int,
    /** 渲染出来几乎是一张白纸的页数。 */
    val blankPages: Int,
    val textBlocks: Int,
    val courses: Int,
    /** 正文样本，出错时回显，让用户自己看一眼「它读到的是不是我的课表」。 */
    val sampleLines: List<String> = emptyList()
) {
    /** 一行人话摘要。 */
    fun describe(): String = buildString {
        if (pageCount > 1) append("$pageCount 页 · ")
        if (blankPages > 0) append("$blankPages 页空白 · ")
        append("$textBlocks 段文字 · $courses 门课")
    }
}

/** [LocalDocumentImporter.import] 的返回：JSON 正文 + 过程摘要。 */
data class LocalDocumentImport(
    val json: String,
    val summary: RecognitionSummary
)

/**
 * 「PDF / 图片课表」导入源。
 *
 * 与 [com.example.data.source.zju.ZjuImportService] 平行：那条链路登录教务网拿 JSON，
 * 这条链路把本地 PDF 页面或课表截图渲染成位图 → ML Kit 离线 OCR → [TimetableParser]
 * 解析成课程，最后折成同一个 [ScheduleBundle]，交给既有
 * 「解码 → 校验 → 预览 → 提交」管线落库，不另开一条写库的路。
 *
 * 一次调用只产一份 v2 JSON 文本，形状与文件导入、浙大同步完全同构。
 *
 * ## 为什么两条路都收
 *
 * 教务系统导出的课表 PDF 有矢量的（Word / Excel 打印），也有整页扫描的；
 * 而用户手上更常见的其实是一张网页截图。矢量 PDF 渲染出来比截屏清晰，
 * 但字体没嵌入时 Android 会画出一张白纸；截图则不会有这个问题。
 * 所以两条路都留着，由 [recognizeDocument] 按 mime 分流，失败文案里
 * 明确告诉用户「另一种更可能成功」。
 *
 * ## 为什么错误信息要分三种
 *
 * 同一份文件认不出，可能是「整页渲染成白纸」（字体没嵌入）、
 * 「一个字都认不出」、「字认出来了但排不出表格」。三种情况用户能做的
 * 补救完全不同，所以 [failureMessage] 分开说，并把「读到了哪几段字」
 * 回显出去，让用户自己判断它读的是不是他那张课表。
 */
class LocalDocumentImporter(
    private val recognizer: LocalTextRecognizer = MlKitChineseTextRecognizer(),
    private val codec: com.example.data.codec.ScheduleCodec = JsonScheduleCodec()
) {

    /**
     * 最长边超过这个值时降采样，避免手机拍的原图把 OCR 内存顶爆。
     *
     * 取 2600 而不是更保守的 1600：课表格子里的字（`(5-8节)`、`1-17周(单)`、教师名）
     * 只有十几个像素高，降得太狠就只剩一团灰 —— 识别失败的主要原因就在这里。
     * 2600 长边的位图约 27MB，仍在单页 OCR 的安全范围内。
     */
    private val maxBitmapSide = 2600

    /**
     * 读取 [uri] 指向的 PDF 或图片，识别出课表并产出 v2 JSON 文本。
     *
     * @throws LocalImportException 读不到文件、渲染失败或一页课程都没识别出来。
     */
    suspend fun import(uri: Uri, contentResolver: ContentResolver): LocalDocumentImport =
        withContext(Dispatchers.IO) {
            val pages = recognizeDocument(uri, contentResolver)
            if (pages.isEmpty()) {
                throw LocalImportException("这份文件一页也没读到，可能已经损坏")
            }

            dumpBlocksForDebug(pages)

            val outcomes = pages.map { TimetableParser.parse(it.blocks, it.width, it.height) }
            val parsed = outcomes.flatMap { it.courses }
            val merged = mergeCourses(parsed)

            val allBlocks = pages.flatMap { it.blocks }
            val blankPages = pages.count { it.blank }
            val textBlocks = allBlocks.size
            val summary = RecognitionSummary(
                pageCount = pages.size,
                pagesWithText = pages.count { it.blocks.isNotEmpty() },
                blankPages = blankPages,
                textBlocks = textBlocks,
                courses = merged.size,
                sampleLines = allBlocks.map { it.text }.filter { it.length >= 2 }.take(12)
            )

            if (merged.isEmpty()) {
                throw LocalImportException(failureMessage(summary, outcomes.mapNotNull { it.skipReason }))
            }

            LocalDocumentImport(codec.encode(buildBundle(merged)), summary)
        }

    /**
     * debug 包把识别出的每个文本块（含坐标）打到 logcat，标签 `TTDUMP`。
     *
     * 解析错的时候光看「识别到 N 段文字」猜不出错在哪：不知道 OCR 是把它切成了
     * 词还是行、坐标有没有串列。把原始输入导出来才能对着版面调规则。
     * release 包不输出（BuildConfig.DEBUG 为 false 时整段被短路）。
     */
    private fun dumpBlocksForDebug(pages: List<RecognizedPage>) {
        if (!com.example.BuildConfig.DEBUG) return
        pages.forEachIndexed { pageIndex, page ->
            android.util.Log.d(
                "TTDUMP",
                "page=$pageIndex size=${page.width.toInt()}x${page.height.toInt()} " +
                    "blocks=${page.blocks.size} blank=${page.blank}"
            )
            page.blocks
                .sortedWith(compareBy({ it.top }, { it.left }))
                .forEach { b ->
                    android.util.Log.d(
                        "TTDUMP",
                        "%d,%d-%d,%d | %s".format(
                            b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt(), b.text
                        )
                    )
                }
        }
    }

    /**
     * 认不出课时到底卡在哪一步 —— 这三种原因的处理办法完全不同，
     * 所以必须分开说，而不是统一回一句「无法读取这份文件」。
     */
    private fun failureMessage(summary: RecognitionSummary, skipReasons: List<String>): String {
        val multiPage = summary.pageCount > 1
        return when {
            // 整份都渲染成白纸：字体没嵌入 / 用了 Android 解不了的图像压缩。
            summary.blankPages >= summary.pageCount && summary.pageCount > 0 ->
                if (multiPage) {
                    "这份 PDF 共 ${summary.pageCount} 页，但渲染出来几乎全是白纸 —— 正文多半是" +
                        "没有嵌入字体的矢量文字，手机端画不出字形。改用同一页的截图（PNG / JPG）再识别一次。"
                } else {
                    "这一页渲染出来几乎是一张白纸 —— 正文多半是没有嵌入字体的矢量文字，" +
                        "手机端画不出字形。改用同一页的截图（PNG / JPG）再识别一次。"
                }

            summary.textBlocks == 0 ->
                if (multiPage) {
                    "这份 PDF 共 ${summary.pageCount} 页，一个字也没认出来。请确认是课表页面，" +
                        "或换一张更清晰、表格完整的截图。"
                } else {
                    "这一页一个字也没认出来。请确认是课表页面，或换一张更清晰、表格完整的截图。"
                }

            else -> {
                val where = if (multiPage) "这份 PDF 的 ${summary.pageCount} 页里" else "这一页里"
                val sample = summary.sampleLines.take(6).joinToString("、") { "「$it」" }
                val reason = skipReasons.joinToString("；").take(120)
                buildString {
                    append("${where}认出了 ${summary.textBlocks} 段文字，但没能判断出「星期 × 节次」的表格结构。")
                    if (sample.isNotBlank()) append("读到的是：$sample。")
                    if (reason.isNotBlank()) append("原因：$reason。")
                    append("可以换用教务系统导出的标准课表 PDF，或截一张带「星期一…星期日」表头的完整表格图。")
                }
            }
        }
    }

    /**
     * 只做「读图 → OCR」，不做课表解析。供校历导入等其他识别场景复用同一份
     * PDF / 图片解码与 ML Kit 识别管线。返回跨页拼到一起的文本块。
     */
    suspend fun recognizePlainText(
        uri: Uri,
        contentResolver: ContentResolver
    ): List<OcrTextBlock> = withContext(Dispatchers.IO) {
        recognizeDocument(uri, contentResolver).flatMap { it.blocks }
    }

    // ------------------------------------------------------------ 文档读取

    /** 一页的识别结果：文本块 + 渲染尺寸 + 是否「几乎是白纸」。 */
    private data class RecognizedPage(
        val blocks: List<OcrTextBlock>,
        val width: Float,
        val height: Float,
        val blank: Boolean = false
    )

    private suspend fun recognizeDocument(
        uri: Uri,
        contentResolver: ContentResolver
    ): List<RecognizedPage> {
        val mime = contentResolver.getType(uri).orEmpty()
        val name = uri.lastPathSegment.orEmpty()
        val isPdf = mime.startsWith("application/pdf") || name.endsWith(".pdf", ignoreCase = true)
        val isImage = mime.startsWith("image/") || IMAGE_EXTENSIONS.any { name.endsWith(it, true) }

        // 选择器不限类型（见 AddTimetableDialog 的「为什么选择器不限类型」），
        // 所以用户可能选到 docx / zip。这里拦一句人话，而不是让它掉进
        // BitmapFactory 里报「无法解码这张图片」——那会让人以为文件坏了。
        if (!isPdf && !isImage) {
            throw LocalImportException(
                buildString {
                    append("这个文件不是 PDF 也不是图片")
                    if (mime.isNotBlank()) append("（$mime）")
                    append("，换一份课表 PDF 或截图再试。")
                }
            )
        }

        return if (isPdf) recognizePdf(uri, contentResolver) else listOf(recognizeImage(uri, contentResolver))
    }

    private suspend fun recognizePdf(
        uri: Uri,
        contentResolver: ContentResolver
    ): List<RecognizedPage> {
        val fd = contentResolver.openFileDescriptor(uri, "r")
            ?: throw LocalImportException("打不开这份 PDF（可能不是可读取的本地文件）")

        return fd.use { pfd ->
            val renderer = PdfRenderer(pfd)
            val results = ArrayList<RecognizedPage>()
            try {
                for (index in 0 until renderer.pageCount) {
                    renderer.openPage(index).use { page ->
                        val (bitmap, w, h) = renderPageBitmap(page)
                        var blocks = recognizer.recognize(bitmap)
                        val blank = isNearlyBlank(bitmap)
                        // 一页什么都没认出来、而画面里明显有墨迹（不是白纸）时，
                        // 多半是小字号在降采样后糊掉了：放大一档再试一次。
                        if (blocks.isEmpty() && !blank) {
                            val up = scaleUp(bitmap)
                            blocks = recognizer.recognize(up)
                            if (up !== bitmap) up.recycle()
                        }
                        bitmap.recycle()
                        results += RecognizedPage(blocks, w, h, blank)
                    }
                }
            } finally {
                renderer.close()
            }
            results
        }
    }

    private suspend fun recognizeImage(
        uri: Uri,
        contentResolver: ContentResolver
    ): RecognizedPage {
        val bitmap = decodeSampledBitmap(uri, contentResolver)
            ?: throw LocalImportException("无法解码这张图片，请确认文件没有损坏")
        return try {
            val blank = isNearlyBlank(bitmap)
            var blocks = recognizer.recognize(bitmap)
            // 一个字都没认出来、而画面里明显有墨迹（不是白纸）时，多半是
            // 小字号被降采样糊掉了：放大一档再试一次。
            if (blocks.isEmpty() && !blank) {
                val up = scaleUp(bitmap)
                blocks = recognizer.recognize(up)
                if (up !== bitmap) up.recycle()
            }
            RecognizedPage(blocks, bitmap.width.toFloat(), bitmap.height.toFloat(), blank)
        } finally {
            bitmap.recycle()
        }
    }

    /** 按「短边 ≥ 1500px、长边 ≤ 2600px」定渲染倍率：表格小字比固定 2× 更稳妥。 */
    private fun renderScaleFor(pageWidth: Int, pageHeight: Int): Float {
        val shortSide = min(pageWidth, pageHeight).coerceAtLeast(1)
        val longSide = max(pageWidth, pageHeight).coerceAtLeast(1)
        val byShort = 1500f / shortSide
        val byLong = 2600f / longSide
        return min(byShort, byLong).coerceIn(1.6f, 3.0f)
    }

    private fun renderPageBitmap(page: PdfRenderer.Page): Triple<Bitmap, Float, Float> {
        val scale = renderScaleFor(page.width, page.height)
        val width = (page.width * scale).toInt().coerceAtLeast(1)
        val height = (page.height * scale).toInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        // 白底：PDF 语义里页面默认是白的，直接画到透明位图上会让 OCR 把
        // 深色字压在透明背景里判不清对比度。
        bitmap.eraseColor(android.graphics.Color.WHITE)
        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        return Triple(bitmap, width.toFloat(), height.toFloat())
    }

    /** 等比放大 1.5 倍（上限 3600px），给「小字号糊成一团」的页再一次机会。 */
    private fun scaleUp(source: Bitmap): Bitmap {
        val longest = max(source.width, source.height)
        val factor = if (longest * 1.5f > 3600f) 3600f / longest else 1.5f
        val target = Bitmap.createScaledBitmap(
            source,
            (source.width * factor).toInt().coerceAtLeast(1),
            (source.height * factor).toInt().coerceAtLeast(1),
            true
        )
        return target
    }

    /** 抽样看墨迹比例：低于 0.2% 就当白纸（渲染不出字形的 PDF 会走到这里）。 */
    private fun isNearlyBlank(bitmap: Bitmap): Boolean {
        val stepX = max(1, bitmap.width / 120)
        val stepY = max(1, bitmap.height / 120)
        var sampled = 0
        var ink = 0
        var y = 0
        while (y < bitmap.height) {
            var x = 0
            while (x < bitmap.width) {
                val pixel = bitmap.getPixel(x, y)
                val r = (pixel shr 16) and 0xFF
                val g = (pixel shr 8) and 0xFF
                val b = pixel and 0xFF
                if ((r + g + b) / 3 < 200) ink++
                sampled++
                x += stepX
            }
            y += stepY
        }
        return sampled > 0 && ink.toFloat() / sampled < 0.002f
    }

    private fun decodeSampledBitmap(uri: Uri, resolver: ContentResolver): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }

        var sample = 1
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        while (longest / sample > maxBitmapSide) sample *= 2

        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        }
    }

    // ------------------------------------------------------------ 组 Bundle

    /** 跨页合并同一门课：自然键相同就把时段并到一起。 */
    private fun mergeCourses(courses: List<LocalCourse>): List<LocalCourse> {
        val slotsByKey = LinkedHashMap<String, MutableList<LocalSlot>>()
        val metaByKey = LinkedHashMap<String, LocalCourse>()
        for (course in courses) {
            val key = CourseKeys.compute(course.code ?: "", course.name, course.teacher ?: "")
            slotsByKey.getOrPut(key) { mutableListOf() } += course.slots
            metaByKey.putIfAbsent(key, course)
        }
        return metaByKey.map { (_, course) ->
            course.copy(slots = slotsByKey[CourseKeys.compute(
                course.code ?: "", course.name, course.teacher ?: ""
            )].orEmpty())
        }
    }

    private fun buildBundle(courses: List<LocalCourse>): ScheduleBundle {
        val bundles = courses.mapIndexed { index, course ->
            CourseBundle(
                key = CourseKeys.compute(course.code ?: "", course.name, course.teacher ?: ""),
                name = course.name,
                code = course.code,
                teacher = course.teacher,
                // 本地文档没有「类别」与「颜色」的权威信息：类别留 null，由提交层按本机
                // 已有类别或名称推断；颜色按出现顺序取调色板，与浙大同步同口径。
                category = null,
                classroom = "",
                colorHex = COURSE_PALETTE[index % COURSE_PALETTE.size],
                automation = AutomationBundle(
                    preStudy = true,
                    postHomework = true,
                    labReport = false,
                    review = false,
                    defaultPostDueDays = 6,
                    preStudyMinutes = 30,
                    postHomeworkMinutes = 60,
                    labReportMinutes = 90
                ),
                slots = course.slots.map { slot ->
                    SlotBundle(
                        dayOfWeek = slot.dayOfWeek,
                        startPeriod = slot.startPeriod,
                        endPeriod = slot.endPeriod,
                        classroom = slot.classroom,
                        weeks = slot.weeks
                    )
                }
            )
        }

        return ScheduleBundle(
            provenance = ProvenanceBundle(
                source = SOURCE,
                generator = "MiuList 本地 PDF / 图片导入"
            ),
            // 不带校历：沿用本机当前学期。校验器对「只有课表、没有 calendar」是合法降级。
            timetable = TimetableBlockBundle(termRef = null, courses = bundles)
        )
    }

    companion object {
        /**
         * 这份 JSON 的来源标识。
         *
         * 落库时会被用来判断「这次替换要不要连校历一起换」：本地识别只产出课程，
         * 学期与作息是用户自己的，不能被一次课表导入清掉。改这个值要和
         * [com.example.data.transfer.ScheduleImportService] 一起改。
         */
        const val SOURCE = "local-doc-ocr"

        /** 有些 provider 不给 mime（getType 返回 null），退回扩展名判断。 */
        private val IMAGE_EXTENSIONS =
            listOf(".png", ".jpg", ".jpeg", ".webp", ".bmp", ".heic", ".heif")
    }
}
