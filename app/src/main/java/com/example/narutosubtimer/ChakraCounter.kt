package com.example.narutosubtimer

import android.graphics.Bitmap

/**
 * 在用户框选的查克拉区域里统计亮着的查克拉菱形：
 * 把区域按横向 4 等分（4 颗查克拉），每格统计亮且高饱和像素比例，
 * 超过阈值就算这一颗亮着。比原来整屏找连通块更不容易被背景干扰。
 */
object ChakraCounter {

    // 按 2460x1080 实机截图校准：血条下方左右各 4 颗查克拉菱形所在的横条
    val DEFAULT_LEFT = floatArrayOf(0.118f, 0.095f, 0.174f, 0.138f)
    val DEFAULT_RIGHT = floatArrayOf(0.824f, 0.114f, 0.882f, 0.160f)

    const val KEY_ROI_LEFT = "chakra_roi_left"
    const val KEY_ROI_RIGHT = "chakra_roi_right"

    /** 保存 4 个浮点数为逗号分隔字符串。 */
    fun encode(roi: FloatArray?): String =
        if (roi == null || roi.size < 4) "" else roi.joinToString(",") { it.toString() }

    fun decode(text: String?): FloatArray? {
        if (text.isNullOrBlank()) return null
        val parts = text.split(",").mapNotNull { it.trim().toFloatOrNull() }
        if (parts.size != 4) return null
        if (parts.any { it.isNaN() || it < 0f || it > 1f }) return null
        return floatArrayOf(parts[0], parts[1], parts[2], parts[3])
    }

    /** 返回 0..4；roi = [x0,y0,x1,y1]，归一化到 bitmap。 */
    fun countSlots(bitmap: Bitmap, roi: FloatArray): Int {
        if (roi.size < 4) return 0
        val x0 = (roi[0] * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
        val y0 = (roi[1] * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
        val x1 = (roi[2] * bitmap.width).toInt().coerceIn(x0 + 1, bitmap.width)
        val y1 = (roi[3] * bitmap.height).toInt().coerceIn(y0 + 1, bitmap.height)
        val w = x1 - x0
        if (w < 8 || y1 - y0 < 2) return 0
        var lit = 0
        for (i in 0 until 4) {
            val sx0 = x0 + w * i / 4
            val sx1 = x0 + w * (i + 1) / 4
            var bright = 0
            var total = 0
            for (y in y0 until y1) {
                for (x in sx0 until sx1) {
                    val p = bitmap.getPixel(x, y)
                    val r = (p shr 16) and 0xFF
                    val g = (p shr 8) and 0xFF
                    val b = p and 0xFF
                    val mx = maxOf(r, g, b)
                    val mn = minOf(r, g, b)
                    val sat = mx - mn
                    val lum = (r * 299 + g * 587 + b * 114) / 1000
                    if (sat > 50 && lum > 130) bright++
                    total++
                }
            }
            if (total > 0 && bright.toFloat() / total >= 0.10f) lit++
        }
        return lit
    }

    /** 按游戏画面带（横屏截图/竖屏录屏中间区域）算默认框的归一化坐标。 */
    fun defaultsInBand(bandW: Int, bandH: Int): Pair<FloatArray, FloatArray> {
        return DEFAULT_LEFT to DEFAULT_RIGHT
    }
}
