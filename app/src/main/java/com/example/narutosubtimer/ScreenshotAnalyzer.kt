package com.example.narutosubtimer

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions

/** 对用户选择的游戏截图做离线 OCR + 查克拉统计。 */
object ScreenshotAnalyzer {

    private val recognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    class OcrResult(val left: String, val right: String, val side: Int, val matched: Boolean)

    /**
     * OCR 名字：只取顶部名字栏（约 3%~12% 高度），左右两半分别放大后识别，
     * 比整张图一起识别更准。
     */
    fun analyzeOcr(bitmap: Bitmap, myName: String, callback: (OcrResult) -> Unit) {
        val w = bitmap.width
        val h = bitmap.height
        // 竖屏截图只有中间一条是游戏画面：先找游戏画面带，名字栏按带内比例裁
        val band = ChakraCounter.detectBand(bitmap)
        val bandTop = band?.get(0) ?: 0
        val bandH = (band?.let { it[1] - it[0] } ?: h).coerceAtLeast(1)
        val y0 = (bandTop + bandH * 0.025f).toInt().coerceIn(0, h - 8)
        val y1 = (bandTop + bandH * 0.135f).toInt().coerceIn(y0 + 8, h)
        val half = w / 2
        val leftBmp = cropAndScale(bitmap, 0, y0, half, y1)
        val rightBmp = cropAndScale(bitmap, half, y0, w, y1)
        var leftText = ""
        var rightText = ""
        var pending = 2

        fun finish() {
            if (pending > 0) return
            val l = normalize(leftText)
            val r = normalize(rightText)
            val lScore = matchScore(l, myName)
            val rScore = matchScore(r, myName)
            val side = when {
                lScore <= 0f && rScore <= 0f -> -1
                lScore >= rScore -> EnemyDetector.SIDE_LEFT
                else -> EnemyDetector.SIDE_RIGHT
            }
            callback(OcrResult(leftText.trim(), rightText.trim(), side, side >= 0))
        }

        recognizer.process(InputImage.fromBitmap(leftBmp, 0))
            .addOnSuccessListener { res ->
                leftText = res.textBlocks.joinToString(" ") { it.text }.replace('\n', ' ')
                leftBmp.recycle()
                pending--
                finish()
            }
            .addOnFailureListener {
                leftBmp.recycle()
                pending--
                finish()
            }
        recognizer.process(InputImage.fromBitmap(rightBmp, 0))
            .addOnSuccessListener { res ->
                rightText = res.textBlocks.joinToString(" ") { it.text }.replace('\n', ' ')
                rightBmp.recycle()
                pending--
                finish()
            }
            .addOnFailureListener {
                rightBmp.recycle()
                pending--
                finish()
            }
    }

    private fun cropAndScale(src: Bitmap, x0: Int, y0: Int, x1: Int, y1: Int): Bitmap {
        val w = (x1 - x0).coerceAtLeast(1)
        val h = (y1 - y0).coerceAtLeast(1)
        val crop = Bitmap.createBitmap(src, x0.coerceIn(0, src.width - 1), y0.coerceIn(0, src.height - 1),
            w.coerceAtMost(src.width - x0), h.coerceAtMost(src.height - y0))
        val targetW = 900
        val scale = (targetW.toFloat() / crop.width).coerceIn(1.0f, 3.0f)
        val sw = (crop.width * scale).toInt().coerceAtLeast(1)
        val sh = (crop.height * scale).toInt().coerceAtLeast(1)
        val out = Bitmap.createScaledBitmap(crop, sw, sh, true)
        if (out !== crop) crop.recycle()
        return out
    }

    fun normalize(s: String): String =
        s.trim().replace(Regex("[\\s()（）\\[\\]【】·、,，。.!！?？_\\-]"), "")

    private fun matchScore(haystack: String, needle: String): Float {
        val n = normalize(needle)
        if (haystack.isEmpty() || n.isEmpty()) return 0f
        if (haystack.contains(n)) return 1f
        if (n.length < 2) return 0f
        var best = 0
        for (i in n.indices) {
            for (j in i + 1..n.length) {
                val sub = n.substring(i, j)
                if (sub.length <= best) continue
                if (haystack.contains(sub)) best = sub.length
            }
        }
        val ratio = best.toFloat() / n.length
        return if (ratio >= 0.7f) ratio else 0f
    }
}
