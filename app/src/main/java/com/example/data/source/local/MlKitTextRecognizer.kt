package com.example.data.source.local

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * 文本识别抽象。把 ML Kit 藏在实现类后面，解析器与导入服务只认 [OcrTextBlock]，
 * 单测里可以换成喂固定文本块的替身。
 */
interface LocalTextRecognizer {
    /** 识别一张位图，返回带坐标的文本行；识别不到返回空列表。 */
    suspend fun recognize(bitmap: Bitmap): List<OcrTextBlock>
}

/**
 * ML Kit 中文离线识别（模型随 APK 打包，不依赖 Google Play 服务、不出网）。
 *
 * 选中文模型而不是通用拉丁文模型：浙大课表的课程名、教师、教室都是中文。
 * Task 用 [suspendCancellableCoroutine] 接成挂起函数，避免再引入
 * `kotlinx-coroutines-play-services` 这个额外依赖。
 */
class MlKitChineseTextRecognizer : LocalTextRecognizer {

    private val recognizer = TextRecognition.getClient(
        ChineseTextRecognizerOptions.Builder().build()
    )

    override suspend fun recognize(bitmap: Bitmap): List<OcrTextBlock> {
        val image = InputImage.fromBitmap(bitmap, 0)
        val text: Text? = suspendCancellableCoroutine { cont ->
            recognizer.process(image)
                .addOnSuccessListener { cont.resume(it) }
                .addOnFailureListener { cont.resume(null) }
        }
        if (text == null) return emptyList()

        return text.textBlocks
            // 下钻到词元素而不是整行：相邻两列的词被 ML Kit 并到同一行块时，
            // 各自仍带独立坐标，能按 x 中心归回正确的列；整行块会把两列内容糊在一起。
            .flatMap { block -> block.lines.flatMap { line -> line.elements } }
            .mapNotNull { element ->
                val box = element.boundingBox ?: return@mapNotNull null
                OcrTextBlock(
                    text = element.text.trim(),
                    left = box.left.toFloat(),
                    top = box.top.toFloat(),
                    right = box.right.toFloat(),
                    bottom = box.bottom.toFloat()
                )
            }
            .filter { it.text.isNotEmpty() }
    }
}
