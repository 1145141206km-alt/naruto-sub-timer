package com.example.narutosubtimer

import android.graphics.Bitmap

/**
 * 查克拉（替身豆）识别，参考开源项目 fangxiaobaiqaq1/naruto-substitute-timer 的做法：
 * - 按 4 个豆位采样小菱形区域，而不是对整块区域统计亮像素；
 * - 每颗豆分三态：亮(可用) / 暗(冷却中) / 未知；
 * - 亮豆必须是从第 1 颗起的连续前缀（充能规则），否则整侧判未知。
 */
object ChakraCounter {

    // 在「游戏画面带」内的相对位置：血条下方左右各 4 颗查克拉菱形所在的横条
    // (横屏 16:9 画面带 = 整张图时使用)
    val DEFAULT_LEFT = floatArrayOf(0.043f, 0.085f, 0.093f, 0.130f)
    val DEFAULT_RIGHT = floatArrayOf(0.884f, 0.085f, 0.946f, 0.135f)

    /** 把游戏画面带内的 ROI 映射成整张图（含黑边/竖屏）的归一化 ROI。 */
    fun mapBandToFull(roi: FloatArray, bandTop: Int, bandH: Int, fullH: Int): FloatArray {
        if (fullH <= 0) return roi
        return floatArrayOf(
            roi[0],
            (bandTop + roi[1] * bandH) / fullH.toFloat(),
            roi[2],
            (bandTop + roi[3] * bandH) / fullH.toFloat()
        )
    }

    /** 把整张图的归一化 ROI 映射回游戏画面带内的坐标。 */
    fun mapFullToBand(roi: FloatArray, bandTop: Int, bandH: Int, fullH: Int): FloatArray {
        if (fullH <= 0 || bandH <= 0) return roi
        return floatArrayOf(
            roi[0],
            (roi[1] * fullH - bandTop) / bandH.toFloat(),
            roi[2],
            (roi[3] * fullH - bandTop) / bandH.toFloat()
        )
    }

    /** 检测竖屏截图里中间的游戏画面带，返回 [top, bottom]；找不到返回 null。 */
    fun detectBand(bitmap: Bitmap): IntArray? {
        val w = bitmap.width
        val h = bitmap.height
        if (h <= w) return null
        val step = kotlin.math.max(1, w / 120)
        val need = (w / step) / 20 + 1
        var bestLen = 0
        var bestStart = -1
        var runStart = -1
        var y = 0
        while (y < h) {
            var cnt = 0
            var x = 0
            while (x < w) {
                val p = bitmap.getPixel(x, y)
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                if (r > 24 || g > 24 || b > 24) cnt++
                x += step
            }
            if (cnt >= need) {
                if (runStart < 0) runStart = y
                val len = y - runStart + 1
                if (len > bestLen) { bestLen = len; bestStart = runStart }
            } else {
                runStart = -1
            }
            y += 2
        }
        if (bestLen < 8 || bestLen >= h * 0.8) return null
        return intArrayOf(bestStart, bestStart + bestLen)
    }

    const val KEY_ROI_LEFT = "chakra_roi_left"
    const val KEY_ROI_RIGHT = "chakra_roi_right"

    const val STATE_UNKNOWN = 0
    const val STATE_DARK = 1
    const val STATE_LIGHT = 2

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

    /**
     * 单像素三态分类（阈值来自开源替身计时器标定的 RGB 区间）：
     * 金色/亮蓝 = 亮（替身可用），暗青 = 暗（冷却中），接近纯白 = 未知。
     */
    fun classify(r: Int, g: Int, b: Int): Int {
        if (r >= 245 && g >= 245 && b >= 245) return STATE_UNKNOWN
        // 金色豆（真决斗场右侧通常为金色）
        if (r >= 185 && g >= 135 && b <= 95 && g - b >= 85 && r - g <= 75) return STATE_LIGHT
        // 亮蓝豆
        if (b >= 111 && g >= 86 && ((b >= g - 10 && b >= r - 10) || (g >= r && g >= 110))) {
            return STATE_LIGHT
        }
        // 暗青豆（冷却中）
        if (r in 4..74 && g in 0..94 && b in 0..134) return STATE_DARK
        return STATE_UNKNOWN
    }

    /**
     * 读左右框选区域 4 颗豆的三态。rightSide=true 时 slot 0 在最右边。
     */
    fun readStates(bitmap: Bitmap, roi: FloatArray, rightSide: Boolean): IntArray {
        val out = IntArray(4) { STATE_UNKNOWN }
        if (roi.size < 4) return out
        val x0 = (roi[0] * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
        val y0 = (roi[1] * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
        val x1 = (roi[2] * bitmap.width).toInt().coerceIn(x0 + 1, bitmap.width)
        val y1 = (roi[3] * bitmap.height).toInt().coerceIn(y0 + 1, bitmap.height)
        val w = x1 - x0
        val h = y1 - y0
        if (w < 8 || h < 2) return out
        val slotW = w / 4f
        val cy = (y0 + y1) / 2f
        val hw = (slotW * 0.30f).coerceAtLeast(1f)
        val hh = (h * 0.34f).coerceAtLeast(1f)
        for (i in 0 until 4) {
            val slot = if (rightSide) 3 - i else i
            val cx = x0 + slotW * (slot + 0.5f)
            var light = 0
            var dark = 0
            var total = 0
            for (y in (cy - hh).toInt()..(cy + hh).toInt()) {
                if (y < 0 || y >= bitmap.height) continue
                for (x in (cx - hw).toInt()..(cx + hw).toInt()) {
                    if (x < 0 || x >= bitmap.width) continue
                    if (kotlin.math.abs(x - cx) / hw + kotlin.math.abs(y - cy) / hh > 1.0f) continue
                    val p = bitmap.getPixel(x, y)
                    when (classify((p shr 16) and 0xFF, (p shr 8) and 0xFF, p and 0xFF)) {
                        STATE_LIGHT -> light++
                        STATE_DARK -> dark++
                    }
                    total++
                }
            }
            if (total <= 0) continue
            val lightFrac = light.toFloat() / total
            val darkFrac = dark.toFloat() / total
            out[i] = when {
                lightFrac >= 0.25f -> STATE_LIGHT
                darkFrac >= 0.25f -> STATE_DARK
                else -> STATE_UNKNOWN
            }
        }
        return out
    }

    /**
     * 亮豆必须是从第 1 颗起的连续前缀；出现「暗之后又亮」判整侧不可信，返回 -1。
     */
    fun countLit(states: IntArray): Int {
        var seenDark = false
        var lit = 0
        for (s in states) {
            when (s) {
                STATE_LIGHT -> {
                    if (seenDark) return -1
                    lit++
                }
                STATE_DARK -> seenDark = true
                else -> {}
            }
        }
        return lit
    }

    /** 兼容旧接口：返回 0..4；不可信时按 0 处理。 */
    fun countSlots(bitmap: Bitmap, roi: FloatArray): Int {
        if (roi.size < 4) return 0
        val right = (roi[0] + roi[2]) / 2f > 0.5f
        val n = countLit(readStates(bitmap, roi, right))
        return if (n < 0) 0 else n
    }
}
