package com.example.narutosubtimer

import android.graphics.Bitmap
import java.nio.ByteBuffer

/**
 * 查克拉（替身豆）识别，参考开源项目 fangxiaobaiqaq1/naruto-substitute-timer 的三态豆位法：
 * - 按 4 个豆位采样小菱形区域，不按整块区域粗略统计；
 * - 每颗豆分三态：亮(可用) / 暗(冷却中) / 未知；
 * - 亮豆必须是从第 1 颗起的连续前缀，否则整侧判未知。
 *
 * 坐标都以「游戏内容区」归一化：竖屏录屏的 16:9 游戏画面两侧有花纹边，
 * 只找真正的内容区，才能在不同分辨率下都对齐血条下方的查克拉菱形。
 */
object ChakraCounter {

    // 游戏内容区内的相对坐标（血条下方左右 4 颗菱形的横条）
    // 在用户 844x1920 竖屏画面（内容区 92..751 x 775..1145）和 1280x720 截图上一致
    // 按用户实际 844x1920 录屏（内容区 92..751 x 775..1145）校准：
    // 左侧 4 颗蓝色菱形 x≈104..144、y≈808..828；右侧 4 颗金色菱形 x≈668..745、y≈810..845
    val DEFAULT_LEFT = floatArrayOf(0.018f, 0.088f, 0.082f, 0.145f)
    val DEFAULT_RIGHT = floatArrayOf(0.873f, 0.092f, 0.993f, 0.195f)

    const val KEY_ROI_LEFT = "chakra_roi_left"
    const val KEY_ROI_RIGHT = "chakra_roi_right"

    const val STATE_UNKNOWN = 0
    const val STATE_DARK = 1
    const val STATE_LIGHT = 2

    /** 内容区矩形 [left, top, right, bottom]（整图像素坐标）。 */
    class ContentRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val w: Int get() = (right - left).coerceAtLeast(1)
        val h: Int get() = (bottom - top).coerceAtLeast(1)
    }

    fun encode(roi: FloatArray?): String =
        if (roi == null || roi.size < 4) "" else roi.joinToString(",") { it.toString() }

    fun decode(text: String?): FloatArray? {
        if (text.isNullOrBlank()) return null
        val parts = text.split(",").mapNotNull { it.trim().toFloatOrNull() }
        if (parts.size != 4 || parts.any { it.isNaN() || it < 0f || it > 1f }) return null
        return floatArrayOf(parts[0], parts[1], parts[2], parts[3])
    }

    /** 检测竖屏画面里的游戏内容区（去掉上下和左右花纹黑边）。 */
    fun detectContent(bitmap: Bitmap): ContentRect {
        val w = bitmap.width
        val h = bitmap.height
        val band = detectBand(bitmap)
        val bt = band[0]
        val bb = band[1]
        val bh = bb - bt
        // 竖屏时再找左右内容区：花纹边平均亮度很低（约 30），游戏画面明显更亮
        var left = 0
        var right = w - 1
        if (h > w) {
            val step = 2
            val sampleY = bt + bh / 4
            var foundL = -1
            var foundR = -1
            for (x in 0 until w step step) {
                var sum = 0
                var n = 0
                var y = sampleY
                while (y < bb && n < 12) {
                    val p = bitmap.getPixel(x, y)
                    sum += maxOf((p shr 16) and 0xFF, (p shr 8) and 0xFF, p and 0xFF)
                    n++
                    y += maxOf(1, bh / 12)
                }
                if (n > 0 && sum.toFloat() / n > 72f) {
                    if (foundL < 0) foundL = x
                    foundR = x
                }
            }
            if (foundL >= 0 && foundR > foundL + w / 3) {
                left = foundL
                right = foundR
            }
        }
        return ContentRect(left, bt, right + 1, bb)
    }

    /** 检测竖屏截图里中间的游戏画面带，返回 [top, bottom]；找不到返回整图高度。 */
    fun detectBand(bitmap: Bitmap): IntArray {
        val w = bitmap.width
        val h = bitmap.height
        if (h <= w) return intArrayOf(0, h)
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
        if (bestLen < 8 || bestLen >= h * 0.8) return intArrayOf(0, h)
        return intArrayOf(bestStart, bestStart + bestLen)
    }

    /** 从 ByteBuffer 检测内容区（实机录屏用，避免转成 Bitmap）。 */
    fun detectContent(
        buf: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int
    ): ContentRect {
        var top = 0
        var bottom = height
        if (height > width) {
            val step = kotlin.math.max(1, width / 120)
            val need = (width / step) / 20 + 1
            var bestLen = 0
            var bestStart = -1
            var runStart = -1
            var y = 0
            while (y < height) {
                val base = y * rowStride
                var cnt = 0
                var x = 0
                while (x < width) {
                    val i = base + x * pixelStride
                    if (buf.get(i).toInt() > 24 || buf.get(i + 1).toInt() > 24 || buf.get(i + 2).toInt() > 24) cnt++
                    x += step
                }
                if (cnt >= need) {
                    if (runStart < 0) runStart = y
                    val len = y - runStart + 1
                    if (len > bestLen) { bestLen = len; bestStart = runStart }
                } else runStart = -1
                y += 2
            }
            if (bestLen >= 8 && bestLen < height * 0.8) {
                top = bestStart
                bottom = bestStart + bestLen
            }
        }
        val bh = bottom - top
        var left = 0
        var right = width - 1
        if (height > width) {
            val sampleY = top + bh / 4
            var foundL = -1
            var foundR = -1
            var x = 0
            while (x < width) {
                val i = sampleY * rowStride + x * pixelStride
                val lum = maxOf(
                    buf.get(i).toInt() and 0xFF,
                    buf.get(i + 1).toInt() and 0xFF,
                    buf.get(i + 2).toInt() and 0xFF
                )
                if (lum > 72) {
                    if (foundL < 0) foundL = x
                    foundR = x
                }
                x += 2
            }
            if (foundL >= 0 && foundR > foundL + width / 3) {
                left = foundL
                right = foundR
            }
        }
        return ContentRect(left, top, right + 1, bottom)
    }

    /** 单像素三态分类。 */
    fun classify(r: Int, g: Int, b: Int): Int {
        if (r >= 245 && g >= 245 && b >= 245) return STATE_UNKNOWN
        // 金色豆（真决斗场右侧通常为金色）
        if (r >= 170 && g >= 115 && b <= 115 && g - b >= 65 && r - g <= 95) return STATE_LIGHT
        // 亮蓝豆（亮青高光；暗青豆 g/b 明显更低）
        if (b >= 165 && g >= 130 && b - r >= 40) return STATE_LIGHT
        // 暗青豆（冷却中）：不同设备亮度/滤镜下暗豆不一定很暗，只要偏青蓝且不是亮色即可
        if (r in 4..95 && g in 30..150 && b in 45..175 && b - r >= 18 && b >= g - 25 &&
            g <= 145 && b <= 165 && !(g >= 130 && b >= 140)) return STATE_DARK
        return STATE_UNKNOWN
    }

    /** 读 4 颗豆的三态。rightSide=true 时 slot 0 在最右边。 */
    fun readStates(bitmap: Bitmap, roi: FloatArray, rightSide: Boolean): IntArray {
        val out = IntArray(4) { STATE_UNKNOWN }
        if (roi.size < 4) return out
        val c = detectContent(bitmap)
        val x0 = c.left + (roi[0] * c.w).toInt()
        val y0 = c.top + (roi[1] * c.h).toInt()
        val x1 = c.left + (roi[2] * c.w).toInt()
        val y1 = c.top + (roi[3] * c.h).toInt()
        if (x1 <= x0 || y1 <= y0) return out
        return sampleStates(bitmap.width, bitmap.height, x0, y0, x1, y1, rightSide) { x, y ->
            val p = bitmap.getPixel(x, y)
            classify((p shr 16) and 0xFF, (p shr 8) and 0xFF, p and 0xFF)
        }
    }

    /** 从 ByteBuffer 读 4 颗豆的三态（实机录屏）。 */
    fun readStates(
        buf: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int,
        roi: FloatArray, rightSide: Boolean
    ): IntArray {
        val out = IntArray(4) { STATE_UNKNOWN }
        if (roi.size < 4) return out
        val c = detectContent(buf, width, height, rowStride, pixelStride)
        val x0 = c.left + (roi[0] * c.w).toInt()
        val y0 = c.top + (roi[1] * c.h).toInt()
        val x1 = c.left + (roi[2] * c.w).toInt()
        val y1 = c.top + (roi[3] * c.h).toInt()
        if (x1 <= x0 || y1 <= y0) return out
        return sampleStates(width, height, x0, y0, x1, y1, rightSide) { x, y ->
            val i = y * rowStride + x * pixelStride
            classify(buf.get(i).toInt() and 0xFF, buf.get(i + 1).toInt() and 0xFF, buf.get(i + 2).toInt() and 0xFF)
        }
    }

    private inline fun sampleStates(
        fullW: Int, fullH: Int, x0: Int, y0: Int, x1: Int, y1: Int,
        rightSide: Boolean, crossinline at: (Int, Int) -> Int
    ): IntArray {
        val out = IntArray(4) { STATE_UNKNOWN }
        val w = x1 - x0
        val h = y1 - y0
        if (w < 8 || h < 2) return out
        val slotW = w / 4f
        val cy = (y0 + y1) / 2f
        val hw = (slotW * 0.34f).coerceAtLeast(1f)
        val hh = (h * 0.42f).coerceAtLeast(1f)
        for (i in 0 until 4) {
            val slot = if (rightSide) 3 - i else i
            val cx = x0 + slotW * (slot + 0.5f)
            var light = 0
            var dark = 0
            var total = 0
            val sy0 = maxOf(0, (cy - hh).toInt())
            val sy1 = minOf(fullH - 1, (cy + hh).toInt())
            val sx0 = maxOf(0, (cx - hw).toInt())
            val sx1 = minOf(fullW - 1, (cx + hw).toInt())
            for (y in sy0..sy1) {
                for (x in sx0..sx1) {
                    if (kotlin.math.abs(x - cx) / hw + kotlin.math.abs(y - cy) / hh > 1.0f) continue
                    when (at(x, y)) {
                        STATE_LIGHT -> light++
                        STATE_DARK -> dark++
                    }
                    total++
                }
            }
            if (total <= 0) continue
            val lf = light.toFloat() / total
            val df = dark.toFloat() / total
            out[i] = when {
                lf >= 0.22f -> STATE_LIGHT
                df >= 0.22f -> STATE_DARK
                else -> STATE_UNKNOWN
            }
        }
        return out
    }

    /**
     * 自动在画面里找左右查克拉 4 颗菱形的横条，返回内容区归一化 ROI。
     * 用于「用当前画面重新校准查克拉」：不依赖固定坐标，适配不同分辨率/布局。
     */
    fun autoDetectRoi(bitmap: Bitmap): Pair<FloatArray, FloatArray>? {
        val c = detectContent(bitmap)
        val w = c.w
        val h = c.h
        val topH = (h * 0.28f).toInt().coerceAtLeast(24)
        val step = (w / 260f).coerceAtLeast(1f)
        fun find(side: Int): FloatArray? {
            val halfStart = if (side == 0) c.left else c.left + w / 2
            val halfEnd = if (side == 0) c.left + w / 2 else c.right
            val sw = halfEnd - halfStart
            var bestRow = -1
            var bestScore = 0
            var bestMask: BooleanArray? = null
            var bestCols = 0
            for (ry in 0 until topH step 2) {
                val y = c.top + ry
                if (y >= bitmap.height) break
                val cols = (sw / step).toInt().coerceAtLeast(1)
                val mask = BooleanArray(cols)
                var score = 0
                for (i in 0 until cols) {
                    val x = halfStart + (i * step).toInt()
                    if (x < 0 || x >= bitmap.width) continue
                    val p = bitmap.getPixel(x, y)
                    val r = (p shr 16) and 0xFF
                    val g = (p shr 8) and 0xFF
                    val b = p and 0xFF
                    val hit = if (side == 0) {
                        (b > 45 && b - r > 18 && b >= g - 20) ||
                            (b >= 165 && g >= 130 && b - r >= 40)
                    } else {
                        (r > 150 && g > 95 && b < 145 && r - b > 40 && g - b > 20)
                    }
                    if (hit) { mask[i] = true; score++ }
                }
                if (score > bestScore) {
                    bestScore = score
                    bestRow = ry
                    bestMask = mask
                    bestCols = cols
                }
            }
            val m = bestMask ?: return null
            if (bestRow < 0 || bestScore < 12) return null
            // 按列投影找连续高亮段（每颗菱形一段）
            val runs = ArrayList<IntArray>()
            var i = 0
            while (i < bestCols) {
                if (!m[i]) { i++; continue }
                val s = i
                while (i < bestCols && m[i]) i++
                val e = i - 1
                if (e - s + 1 >= 3) runs.add(intArrayOf(s, e))
            }
            if (runs.size < 3) return null
            // 找 3~4 个间距接近的段
            val chosen = ArrayList<IntArray>()
            var bestGap = Float.MAX_VALUE
            for (k in 0 until runs.size - 2) {
                for (len in 3 downTo 2) {
                    if (k + len > runs.size) continue
                    val seg = runs.subList(k, k + len)
                    val centers = seg.map { (it[0] + it[1]) / 2f }
                    val gaps = (0 until centers.size - 1).map { centers[it + 1] - centers[it] }
                    if (gaps.isEmpty() || gaps.minOrNull()!! <= 0f) continue
                    val avg = gaps.average().toFloat()
                    val err = gaps.map { kotlin.math.abs(it - avg) }.average().toFloat() / avg
                    if (err < 0.55f && err < bestGap) {
                        bestGap = err
                        chosen.clear()
                        chosen.addAll(seg)
                    }
                }
            }
            if (chosen.isEmpty()) return null
            val x0 = halfStart + chosen.first()[0] * step
            val x1 = halfStart + (chosen.last()[1] + 1) * step
            val yTop = c.top + bestRow - (h * 0.018f).toInt()
            val yBot = c.top + bestRow + (h * 0.032f).toInt()
            return floatArrayOf(
                ((x0 - c.left) / w.toFloat()).coerceIn(0f, 1f),
                ((yTop - c.top) / h.toFloat()).coerceIn(0f, 1f),
                ((x1 - c.left) / w.toFloat()).coerceIn(0f, 1f),
                ((yBot - c.top) / h.toFloat()).coerceIn(0f, 1f)
            )
        }
        val l = find(0) ?: return null
        val r = find(1) ?: return null
        return l to r
    }

    /** 亮豆必须是从第 1 颗起的连续前缀；不可信返回 -1。 */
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

    fun countSlots(bitmap: Bitmap, roi: FloatArray): Int {
        val right = (roi[0] + roi[2]) / 2f > 0.5f
        val n = countLit(readStates(bitmap, roi, right))
        return if (n < 0) 0 else n
    }
}
