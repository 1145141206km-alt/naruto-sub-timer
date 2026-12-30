package com.example.narutosubtimer

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions

/** 对用户选择的游戏截图做离线 OCR + 查克拉统计。 */
object ScreenshotAnalyzer {

    private val recognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    class OcrResult(val left: String, val right: String, val side: Int, val matched: Boolean)

    fun analyzeOcr(bitmap: Bitmap, myName: String, callback: (OcrResult) -> Unit) {
        val top = (bitmap.height * 0.18f).toInt().coerceAtLeast(24)
        val scale = (900f / bitmap.width).coerceIn(1.0f, 2.5f)
        val ow = (bitmap.width * scale).toInt().coerceAtLeast(64)
        val oh = (top * scale).toInt().coerceAtLeast(24)
        val crop = Bitmap.createScaledBitmap(
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, top.coerceAtMost(bitmap.height)),
            ow, oh, true
        )
        recognizer.process(InputImage.fromBitmap(crop, 0))
            .addOnSuccessListener { res ->
                val sbL = StringBuilder()
                val sbR = StringBuilder()
                for (block in res.textBlocks) {
                    for (line in block.lines) {
                        val text = line.text
                        if (text.isBlank()) continue
                        val cx = line.boundingBox?.centerX()?.toFloat() ?: (ow / 2f)
                        if (cx < ow / 2f) sbL.append(text).append(' ')
                        else sbR.append(text).append(' ')
                    }
                }
                val left = sbL.toString().trim()
                val right = sbR.toString().trim()
                val lScore = matchScore(normalize(left), myName)
                val rScore = matchScore(normalize(right), myName)
                val side = when {
                    lScore <= 0f && rScore <= 0f -> -1
                    lScore >= rScore -> EnemyDetector.SIDE_LEFT
                    else -> EnemyDetector.SIDE_RIGHT
                }
                crop.recycle()
                callback(OcrResult(left, right, side, side >= 0))
            }
            .addOnFailureListener {
                crop.recycle()
                callback(OcrResult("", "", -1, false))
            }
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
