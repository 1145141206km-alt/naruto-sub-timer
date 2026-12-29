package com.example.narutosubtimer

import java.nio.ByteBuffer
import java.util.Arrays

/**
 * 替身烟雾检测：统计游戏区域里「近白」像素占比，短时间内突然变多、且是一整块白雾，就判定有人用了替身。
 * 只做像素统计，不依赖任何 Android 类，方便离线用录屏帧验证。
 *
 * 这套阈值和判定逻辑来自真实对局录像的校准（见此前「替身CD」项目）：
 * - 近白且低饱和（灰白烟雾），不是纯白爆闪
 * - 冒烟前画面白占比不能太高（排除技能/奥义自带的白光）
 * - 最大白色连通块要紧凑、大小适中，且需要连续两帧确认
 */
class SmokeDetector {

    companion object {
        const val SENS_LOW = 0
        const val SENS_MID = 1
        const val SENS_HIGH = 2

        private const val BLACK_T = 24
        private const val WHITE_MIN = 185
        private const val WHITE_SAT = 50
        private const val HOT_MIN = 250
        private const val TOP_SKIP = 0.18f
        private const val WINDOW_MS = 150L
        private const val LOCKOUT_MS = 2000L
        private const val HIST = 16
        private const val NEVER = -1_000_000_000L
    }

    class Result(
        val valid: Boolean,
        val white: Float,
        val blob: Float,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val triggered: Boolean
    )

    private var riseThr = 0.024f
    private var levelThr = 0.020f
    private var blobMin = 0.012f
    private var blobMax = 0.16f
    private var fillMin = 0.30f
    private var aspectMax = 3.0f
    private var hotMax = 0.30f
    private var baseMax = 0.09f

    private val histW = FloatArray(HIST)
    private val histT = LongArray(HIST)
    private var histN = 0
    private var histHead = 0
    private var pending = false
    private var confirm = 0
    private var confirmBase = -1f
    private var lastTrigger = NEVER

    var lastWhite = 0f
        private set
    var lastBlob = 0f
        private set
    private var lastFill = 0f
    private var lastAspect = 0f
    private var lastHot = 0f
    private var lastLum = 0f

    private var mask = BooleanArray(0)
    private var seen = BooleanArray(0)
    private var stack = IntArray(0)

    fun setSensitivity(level: Int) {
        if (level == SENS_LOW) {
            riseThr = 0.032f
            levelThr = 0.028f
            blobMin = 0.025f
            blobMax = 0.12f
            fillMin = 0.31f
            aspectMax = 1.8f
            hotMax = 0.42f
            baseMax = 0.075f
        } else if (level == SENS_HIGH) {
            riseThr = 0.016f
            levelThr = 0.014f
            blobMin = 0.014f
            blobMax = 0.22f
            fillMin = 0.22f
            aspectMax = 2.6f
            hotMax = 0.68f
            baseMax = 0.11f
        } else {
            riseThr = 0.024f
            levelThr = 0.020f
            blobMin = 0.020f
            blobMax = 0.16f
            fillMin = 0.30f
            aspectMax = 2.0f
            hotMax = 0.48f
            baseMax = 0.09f
        }
    }

    fun reset() {
        histN = 0
        histHead = 0
        pending = false
        confirm = 0
        confirmBase = -1f
        lastTrigger = NEVER
        lastWhite = 0f
        lastBlob = 0f
        lastFill = 0f
        lastAspect = 0f
        lastHot = 0f
    }

    /**
     * @param buf RGBA_8888 像素缓冲（绝对下标读取，不移动 position）
     * @param overlay 悬浮窗在画面里的矩形 [l,t,r,b]（画面像素），可为 null；这块区域不参与统计
     */
    fun analyze(
        buf: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        nowMs: Long,
        overlay: IntArray?
    ): Result {
        if (width <= 0 || height <= 0 || pixelStride < 3 || rowStride < width * pixelStride) {
            return invalid()
        }
        val need = (height - 1).toLong() * rowStride + (width - 1).toLong() * pixelStride + 3
        if (need > buf.limit()) return invalid()

        var top = 0
        var bottom = height
        if (height >= width) {
            // 竖屏画面（录屏把横屏游戏压在中间）：取最长的连续「非黑」行作为游戏区域
            val cs = Math.max(1, Math.round(width / 240f))
            val rows = (height + cs - 1) / cs
            val cols = (width + cs - 1) / cs
            val rowNeed = Math.max(1, Math.round(cols * 0.05f))
            var bestLen = 0
            var bestStart = -1
            var curStart = -1
            for (r in 0 until rows) {
                val base = r * cs * rowStride
                var cnt = 0
                for (c in 0 until cols) {
                    val i = base + c * cs * pixelStride
                    val a = buf.get(i).toInt() and 0xFF
                    val b = buf.get(i + 1).toInt() and 0xFF
                    val d = buf.get(i + 2).toInt() and 0xFF
                    val mx = if (a > b) (if (a > d) a else d) else (if (b > d) b else d)
                    if (mx > BLACK_T) cnt++
                }
                if (cnt >= rowNeed) {
                    if (curStart < 0) curStart = r
                    val len = r - curStart + 1
                    if (len > bestLen) {
                        bestLen = len
                        bestStart = curStart
                    }
                } else {
                    curStart = -1
                }
            }
            if (bestLen < 8) return invalid()
            if (bestLen.toLong() * cs >= (height * 0.80f).toLong()) {
                // 竖屏且整屏都是画面：不是横屏游戏（战斗画面是横屏），不参与识别
                return invalid()
            }
            top = bestStart * cs
            bottom = Math.min(height, (bestStart + bestLen) * cs)
        }
        val boxH = bottom - top
        if (width < 32 || boxH < 32) {
            return Result(false, 0f, 0f, 0, top, width, bottom, false)
        }

        // 统计区域内近白像素（跳过顶部血条带），同时生成掩码找最大连通块
        val s = Math.max(1, Math.round(width / 420f))
        val yStart = top + (boxH * TOP_SKIP).toInt()
        val gw = (width + s - 1) / s
        val gh = (bottom - yStart + s - 1) / s
        val cells = gw * gh
        if (mask.size < cells) {
            mask = BooleanArray(cells)
            seen = BooleanArray(cells)
            stack = IntArray(cells)
        }

        var ox0 = Int.MAX_VALUE
        var oy0 = Int.MAX_VALUE
        var ox1 = -1
        var oy1 = -1
        if (overlay != null && overlay.size >= 4) {
            ox0 = overlay[0]
            oy0 = overlay[1]
            ox1 = overlay[2]
            oy1 = overlay[3]
        }

        var white = 0
        var hot = 0
        var lumSum = 0L
        for (gy in 0 until gh) {
            val y = Math.min(bottom - 1, yStart + gy * s)
            val base = y * rowStride
            val rowOff = gy * gw
            val rowInOv = y >= oy0 && y < oy1
            for (gx in 0 until gw) {
                val x = Math.min(width - 1, gx * s)
                var w = false
                if (!(rowInOv && x >= ox0 && x < ox1)) {
                    val i = base + x * pixelStride
                    val r = buf.get(i).toInt() and 0xFF
                    val g = buf.get(i + 1).toInt() and 0xFF
                    val b = buf.get(i + 2).toInt() and 0xFF
                    val mn = if (r < g) (if (r < b) r else b) else (if (g < b) g else b)
                    val mx = if (r > g) (if (r > b) r else b) else (if (g > b) g else b)
                    w = mn > WHITE_MIN && (mx - mn) < WHITE_SAT
                    if (w) {
                        if (mx >= HOT_MIN) hot++
                        lumSum += (r * 299 + g * 587 + b * 114) / 1000
                    }
                }
                mask[rowOff + gx] = w
                if (w) white++
            }
        }
        val frac = if (cells > 0) white.toFloat() / cells else 0f
        lastHot = if (white > 0) hot.toFloat() / white else 0f
        lastLum = if (white > 0) lumSum.toFloat() / white else 0f

        // 最大连通块的大小、填充率、长宽比一起算，用来区分「烟团」和「射线/闪光」
        val bestSize = largestBlob(gw, gh, cells)
        val blob = if (cells > 0) bestSize.toFloat() / cells else 0f
        val trig = decide(frac, blob, nowMs)
        return Result(true, frac, blob, 0, top, width, bottom, trig)
    }

    private fun invalid(): Result = Result(false, 0f, 0f, 0, 0, 0, 0, false)

    private fun largestBlob(gw: Int, gh: Int, cells: Int): Int {
        // seen 复用：只清空本次用到的部分
        java.util.Arrays.fill(seen, 0, cells, false)
        var best = 0
        var bestMinX = 0
        var bestMaxX = 0
        var bestMinY = 0
        var bestMaxY = 0
        for (start in 0 until cells) {
            if (!mask[start] || seen[start]) continue
            var sp = 0
            stack[sp++] = start
            seen[start] = true
            var size = 0
            var minX = gw
            var maxX = -1
            var minY = gh
            var maxY = -1
            while (sp > 0) {
                val cur = stack[--sp]
                size++
                val cx = cur % gw
                val cy = cur / gw
                if (cx < minX) minX = cx
                if (cx > maxX) maxX = cx
                if (cy < minY) minY = cy
                if (cy > maxY) maxY = cy
                if (cx > 0) {
                    val n = cur - 1
                    if (mask[n] && !seen[n]) {
                        seen[n] = true
                        stack[sp++] = n
                    }
                }
                if (cx < gw - 1) {
                    val n = cur + 1
                    if (mask[n] && !seen[n]) {
                        seen[n] = true
                        stack[sp++] = n
                    }
                }
                if (cy > 0) {
                    val n = cur - gw
                    if (mask[n] && !seen[n]) {
                        seen[n] = true
                        stack[sp++] = n
                    }
                }
                if (cy < gh - 1) {
                    val n = cur + gw
                    if (mask[n] && !seen[n]) {
                        seen[n] = true
                        stack[sp++] = n
                    }
                }
            }
            if (size > best) {
                best = size
                bestMinX = minX
                bestMaxX = maxX
                bestMinY = minY
                bestMaxY = maxY
            }
        }
        if (best > 0) {
            val bw = bestMaxX - bestMinX + 1
            val bh = bestMaxY - bestMinY + 1
            lastFill = best.toFloat() / Math.max(1, bw * bh)
            val longSide = Math.max(bw, bh)
            val shortSide = Math.max(1, Math.min(bw, bh))
            lastAspect = longSide.toFloat() / shortSide
        } else {
            lastFill = 0f
            lastAspect = 0f
        }
        return best
    }

    private fun decide(white: Float, blob: Float, nowMs: Long): Boolean {
        lastWhite = white
        lastBlob = blob
        val shapeOk = white >= levelThr && blob >= blobMin && blob <= blobMax &&
            lastFill >= fillMin && lastAspect <= aspectMax && lastHot <= hotMax
        if (pending) {
            // 已经看到白雾冒头：下一帧形状仍符合、且仍明显高于冒烟前基线才算数（过滤一闪而过的技能白光）
            if (shapeOk && confirmBase >= 0f && white - confirmBase >= riseThr) {
                confirm++
                if (confirm >= 1) {
                    pending = false
                    confirm = 0
                    lastTrigger = nowMs
                    histN = 0
                    histHead = 0
                    pushHist(white, nowMs)
                    return true
                }
            } else {
                pending = false
                confirm = 0
                confirmBase = -1f
            }
        } else if (nowMs - lastTrigger >= LOCKOUT_MS && histN > 0) {
            var minW = Float.MAX_VALUE
            var any = false
            for (k in 0 until histN) {
                val idx = (histHead - 1 - k + HIST * 2) % HIST
                if (nowMs - histT[idx] > WINDOW_MS) break
                if (histW[idx] < minW) minW = histW[idx]
                any = true
            }
            if (any && white - minW >= riseThr && shapeOk && minW <= baseMax) {
                pending = true
                confirm = 0
                confirmBase = minW
            }
        }
        pushHist(white, nowMs)
        return false
    }

    private fun pushHist(white: Float, nowMs: Long) {
        histW[histHead] = white
        histT[histHead] = nowMs
        histHead = (histHead + 1) % HIST
        if (histN < HIST) histN++
    }
}
