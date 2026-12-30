package com.example.narutosubtimer

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 敌方替身多信号识别：
 * 1. 敌方血条下的查克拉（4 颗菱形）减少 1 颗；
 * 2. 画面冒出白烟（由 SmokeDetector 判定）；
 * 3. 红圈（敌方）瞬移，并出现在蓝圈（我方）身后附近；
 * 4. 短暂出现木头/道具块（棕色紧凑块）。
 *
 * 只有「敌方查克拉 -1」并且有其他敌方替身信号（白烟 / 红圈瞬移 / 道具 / 靠近我方）
 * 同时出现时才判定为敌方替身，避免技能白光、奥义等误触发。
 */
class EnemyDetector {

    companion object {
        const val SIDE_LEFT = 0
        const val SIDE_RIGHT = 1
        private const val EVENT_WINDOW_MS = 1500L
        private const val TRIGGER_SCORE = 55
        private const val COOLDOWN_MS = 2600L
        private const val NEVER = -1_000_000_000L
        private const val DS_MAX = 360
    }

    class Result(
        val valid: Boolean,
        val triggered: Boolean,
        val reason: String,
        val chakraLeft: Int,
        val chakraRight: Int,
        val score: Int,
        val redX: Float,
        val redY: Float,
        val blueX: Float,
        val blueY: Float
    )

    /** 我方在 HUD 的哪一边：SIDE_LEFT / SIDE_RIGHT。由顶部名字 OCR 判定，敌方在另一边。 */
    var mySide: Int = SIDE_RIGHT
        private set
    /** 是否已经从名字判断出我方方位。 */
    var sideDetected: Boolean = false
        private set

    fun setMySideFromName(side: Int) {
        if (side != SIDE_LEFT && side != SIDE_RIGHT) return
        mySide = side
        sideDetected = true
    }

    /** 设置用户框选的查克拉区域（归一化到游戏画面带：x,y 相对游戏带左上角）。 */
    fun setChakraRoi(left: FloatArray?, right: FloatArray?) {
        customRoiL = if (left != null && left.size == 4) left.copyOf() else null
        customRoiR = if (right != null && right.size == 4) right.copyOf() else null
        candL = -1; candR = -1; stableL = -1; stableR = -1
        candCountL = 0; candCountR = 0
    }

    /** 名字尚未识别出来时关闭按颜色猜方位的查克拉判定，避免误触发。 */
    fun setMySide(side: Int) {
        if (side == SIDE_LEFT || side == SIDE_RIGHT) {
            mySide = side
            sideDetected = true
        } else {
            sideDetected = false
        }
    }

    private var lastSmokeAt = NEVER
    private var lastChakraDropLAt = NEVER
    private var lastChakraDropRAt = NEVER
    private var lastRedTeleportAt = NEVER
    private var lastBlueTeleportAt = NEVER
    private var lastLogAt = NEVER
    private var lastNearAllyAt = NEVER
    private var lastTriggerAt = NEVER

    private var stableL = -1
    private var stableR = -1
    private var candL = -1
    private var candR = -1
    private var candCountL = 0
    private var candCountR = 0

    private var lastRedX = -1f
    private var lastRedY = -1f
    private var lastRedAt = NEVER
    private var lastBlueX = -1f
    private var lastBlueY = -1f
    private var lastBlueAt = NEVER

    var chakraLeft = 0
        private set
    var chakraRight = 0
        private set
    var lastReason = ""
        private set
    var lastScore = 0
        private set

    private var hudValidFrames = 0
    private var frameCount = 0
    private var customRoiL: FloatArray? = null
    private var customRoiR: FloatArray? = null
    private var rBuf = IntArray(0)
    private var gBuf = IntArray(0)
    private var bBuf = IntArray(0)

    private class Comp(
        var area: Int = 0,
        var minX: Int = 0,
        var maxX: Int = 0,
        var minY: Int = 0,
        var maxY: Int = 0,
        var sumX: Long = 0,
        var sumY: Long = 0
    ) {
        val bw: Int get() = maxX - minX + 1
        val bh: Int get() = maxY - minY + 1
        val cx: Float get() = if (area > 0) sumX.toFloat() / area else 0f
        val cy: Float get() = if (area > 0) sumY.toFloat() / area else 0f
        val fill: Float get() = area.toFloat() / (bw * bh).coerceAtLeast(1)
    }

    fun reset() {
        lastSmokeAt = NEVER
        lastChakraDropLAt = NEVER
        lastChakraDropRAt = NEVER
        lastRedTeleportAt = NEVER
        lastBlueTeleportAt = NEVER
        lastLogAt = NEVER
        lastNearAllyAt = NEVER
        lastTriggerAt = NEVER
        stableL = -1
        stableR = -1
        candL = -1
        candR = -1
        candCountL = 0
        candCountR = 0
        lastRedX = -1f
        lastRedY = -1f
        lastRedAt = NEVER
        lastBlueX = -1f
        lastBlueY = -1f
        lastBlueAt = NEVER
        hudValidFrames = 0
        frameCount = 0
        sideDetected = false
        mySide = SIDE_RIGHT
        lastReason = ""
        lastScore = 0
    }

    /**
     * @param top/bottom SmokeDetector 定位到的游戏画面上下边（采集像素坐标）
     * @param smokeTriggered 这一帧 SmokeDetector 是否判断有白烟
     */
    fun analyze(
        buf: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        nowMs: Long,
        top: Int,
        bottom: Int,
        smokeTriggered: Boolean
    ): Result {
        if (width < 64 || height < 64 || bottom <= top || pixelStride < 3) {
            return Result(false, false, "", chakraLeft, chakraRight, 0, -1f, -1f, -1f, -1f)
        }
        val ds = Math.max(1, Math.round(width / DS_MAX.toFloat()))
        val gw = width / ds
        val bandH = bottom - top
        val gh = bandH / ds
        if (gw < 32 || gh < 16) {
            return Result(false, false, "", chakraLeft, chakraRight, 0, -1f, -1f, -1f, -1f)
        }
        val n = gw * gh
        if (rBuf.size < n) {
            rBuf = IntArray(n)
            gBuf = IntArray(n)
            bBuf = IntArray(n)
        }
        try {
            loadBuffer(buf, width, height, rowStride, pixelStride, ds, gw, gh, top)
        } catch (e: Exception) {
            return Result(false, false, "buf", chakraLeft, chakraRight, 0, -1f, -1f, -1f, -1f)
        }
        return process(gw, gh, ds, width, height, top, nowMs, smokeTriggered)
    }

    private fun loadBuffer(
        buf: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        ds: Int,
        gw: Int,
        gh: Int,
        top: Int
    ) {
        for (gy in 0 until gh) {
            val y = (top + gy * ds).coerceAtMost(height - 1)
            val base = y * rowStride
            val off = gy * gw
            for (gx in 0 until gw) {
                val x = (gx * ds).coerceAtMost(width - 1)
                val i = base + x * pixelStride
                rBuf[off + gx] = buf.get(i).toInt() and 0xFF
                gBuf[off + gx] = buf.get(i + 1).toInt() and 0xFF
                bBuf[off + gx] = buf.get(i + 2).toInt() and 0xFF
            }
        }
    }

    private fun process(
        gw: Int,
        gh: Int,
        ds: Int,
        width: Int,
        height: Int,
        top: Int,
        nowMs: Long,
        smokeTriggered: Boolean
    ): Result {
        frameCount++

        // ---------- 1. 查克拉菱形计数（血条下方的小菱形） ----------
        val chBottom = (gh * 0.34f).toInt().coerceAtMost(gh)
        var cL = 0
        var cR = 0
        if (customRoiL != null || customRoiR != null) {
            // 用户框选了查克拉区域：按横向 4 槽统计亮色菱形
            if (customRoiL != null) cL = countChakraSlots(customRoiL!!, gw, gh)
            if (customRoiR != null) cR = countChakraSlots(customRoiR!!, gw, gh)
            if (customRoiL == null || customRoiR == null) {
                // 只框了一边时，另一边仍用通用检测兜底
                val fallback = countChakraComponents(gw, gh, chBottom)
                if (customRoiL == null) cL = fallback.first
                if (customRoiR == null) cR = fallback.second
            }
        } else {
            val fallback = countChakraComponents(gw, gh, chBottom)
            cL = fallback.first
            cR = fallback.second
        }
        val chakraOk = (cL in 1..4 || cR in 1..4)
        if (chakraOk) hudValidFrames++
        chakraLeft = cL
        chakraRight = cR
        updateChakraStability(cL, cR, nowMs)

        // ---------- 2. 地面红圈（敌方）/蓝圈（我方） ----------
        val playY0 = (gh * 0.30f).toInt().coerceAtLeast(chBottom)
        val playY1 = gh
        val redMask = BooleanArray(gw * gh)
        val blueMask = BooleanArray(gw * gh)
        for (gy in playY0 until playY1) {
            val off = gy * gw
            for (gx in 0 until gw) {
                val r = rBuf[off + gx]
                val g = gBuf[off + gx]
                val b = bBuf[off + gx]
                val red = r > 140 && r - g > 60 && r - b > 60
                val blue = b > 140 && b - r > 60 && g - r > 30
                redMask[off + gx] = red
                blueMask[off + gx] = blue
            }
        }
        val redComp = pickRing(label(redMask, gw, gh, playY0, playY1, 14), gw)
        val blueComp = pickRing(label(blueMask, gw, gh, playY0, playY1, 14), gw)

        val redX = if (redComp != null) redComp.cx * ds else -1f
        val redY = if (redComp != null) top + redComp.cy * ds else -1f
        val blueX = if (blueComp != null) blueComp.cx * ds else -1f
        val blueY = if (blueComp != null) top + blueComp.cy * ds else -1f
        val redOk = redComp != null && redComp.area >= 20
        val blueOk = blueComp != null && blueComp.area >= 20

        // 敌我方位由顶部名字 OCR（NameSideDetector）决定；红蓝圈只用于瞬移/位移辅助线索

        if (redOk) {
            if (lastRedAt > NEVER && nowMs - lastRedAt <= 900L) {
                val dist = hypot((redX - lastRedX).toDouble(), (redY - lastRedY).toDouble())
                if (dist > width * 0.16) {
                    lastRedTeleportAt = nowMs
                    if (blueOk) {
                        val dNear = hypot((redX - blueX).toDouble(), (redY - blueY).toDouble())
                        val oldSide = lastRedX - blueX
                        val newSide = redX - blueX
                        // 瞬移后靠近我方，并且在蓝圈另一侧（身后）
                        if (dNear < width * 0.45 && oldSide * newSide < 0f) {
                            lastNearAllyAt = nowMs
                        }
                    }
                }
            }
            lastRedX = redX
            lastRedY = redY
            lastRedAt = nowMs
        }
        if (blueOk) {
            if (lastBlueAt > NEVER && nowMs - lastBlueAt <= 900L) {
                val dist = hypot((blueX - lastBlueX).toDouble(), (blueY - lastBlueY).toDouble())
                if (dist > width * 0.16) lastBlueTeleportAt = nowMs
            }
            lastBlueX = blueX
            lastBlueY = blueY
            lastBlueAt = nowMs
        }

        // ---------- 3. 道具/木头（棕色紧凑块，出现在红圈附近） ----------
        val searchCx = if (lastRedX > 0) lastRedX else if (redX > 0) redX else width / 2f
        val searchCy = if (lastRedY > 0) lastRedY else if (redY > 0) redY else top + gh * ds * 0.6f
        val searchHalfW = width * 0.18f
        val searchHalfH = height * 0.22f
        val logMask = BooleanArray(gw * gh)
        var logPixels = 0
        for (gy in playY0 until playY1) {
            val y = top + gy * ds
            if (abs(y - searchCy) > searchHalfH) continue
            val off = gy * gw
            for (gx in 0 until gw) {
                val x = gx * ds
                if (abs(x - searchCx) > searchHalfW) continue
                val r = rBuf[off + gx]
                val g = gBuf[off + gx]
                val b = bBuf[off + gx]
                val brown = r > 110 && g > 65 && b < 115 && r - b > 40 && r - g > 8 && r - g < 90
                if (brown) {
                    logMask[off + gx] = true
                    logPixels++
                }
            }
        }
        if (logPixels >= 10) {
            val logComps = label(logMask, gw, gh, playY0, playY1, 10)
            for (c in logComps) {
                val bw = c.bw
                val bh = c.bh
                if (bw < gw * 0.012f || bw > gw * 0.10f) continue
                if (bh < gw * 0.010f || bh > gw * 0.16f) continue
                if (c.fill < 0.32f) continue
                val aspect = bw.toFloat() / bh.coerceAtLeast(1)
                if (aspect < 0.35f || aspect > 3.0f) continue
                // 只有近期有白烟或瞬移时才把棕色块当替身木头，避免皮肤/头发误判
                val recentCue = nowMs - lastSmokeAt <= 800L || nowMs - lastRedTeleportAt <= 800L
                if (recentCue) {
                    lastLogAt = nowMs
                }
                break
            }
        }

        // ---------- 4. 白烟 ----------
        if (smokeTriggered) lastSmokeAt = nowMs

        // ---------- 5. 融合判断 ----------
        // 只有确认了我方名字所在侧，才把「查克拉 -1」算到敌方头上
        val enemyDropAt = if (!sideDetected) NEVER
            else if (mySide == SIDE_RIGHT) lastChakraDropLAt else lastChakraDropRAt
        val recent = { ts: Long -> nowMs - ts <= EVENT_WINDOW_MS }
        val enemyDrop = recent(enemyDropAt)
        val smoke = recent(lastSmokeAt)
        val redTele = recent(lastRedTeleportAt)
        val nearAlly = recent(lastNearAllyAt)
        val log = recent(lastLogAt)
        val allyOnly = recent(lastBlueTeleportAt) && !redTele

        var score = 0
        if (enemyDrop) score += 30
        if (redTele) score += 30
        if (smoke) score += 20
        if (log) score += 15
        if (nearAlly) score += 10
        lastScore = score

        val hudKnown = hudValidFrames > 2 && frameCount > 10
        val anyEnemyCue = redTele || smoke || log || nearAlly
        val fallbackSmoke = smoke && !hudKnown && nowMs - lastSmokeAt <= 400L && nowMs - lastRedTeleportAt > 900L
        val triggered = if (hudKnown) {
            enemyDrop && anyEnemyCue && score >= TRIGGER_SCORE && !allyOnly
        } else {
            fallbackSmoke
        } && nowMs - lastTriggerAt >= COOLDOWN_MS

        var reason = ""
        if (triggered) {
            lastTriggerAt = nowMs
            val sb = StringBuilder()
            if (enemyDrop) sb.append("敌方查克拉-1 ")
            if (smoke) sb.append("白烟 ")
            if (redTele) sb.append("红圈瞬移 ")
            if (nearAlly) sb.append("到我方身后 ")
            if (log) sb.append("替身道具 ")
            reason = sb.toString().trim()
            lastReason = reason
            // 触发后清空会导致重复触发的信号
            lastChakraDropLAt = NEVER
            lastChakraDropRAt = NEVER
            lastRedTeleportAt = NEVER
            lastNearAllyAt = NEVER
            lastSmokeAt = NEVER
            lastLogAt = NEVER
        }
        return Result(true, triggered, reason, cL, cR, score, redX, redY, blueX, blueY)
    }

    private fun countChakraComponents(gw: Int, gh: Int, chBottom: Int): Pair<Int, Int> {
        val chakraMask = BooleanArray(gw * gh)
        for (gy in 0 until chBottom) {
            val off = gy * gw
            for (gx in 0 until gw) {
                val r = rBuf[off + gx]
                val g = gBuf[off + gx]
                val b = bBuf[off + gx]
                val mx = Math.max(r, Math.max(g, b))
                val mn = Math.min(r, Math.min(g, b))
                val sat = mx - mn
                val lum = (r * 299 + g * 587 + b * 114) / 1000
                chakraMask[off + gx] = sat > 40 && lum > 100
            }
        }
        val comps = label(chakraMask, gw, gh, 0, chBottom, 4)
        var cL = 0
        var cR = 0
        for (c in comps) {
            val bw = c.bw
            val bh = c.bh
            if (bw < gw * 0.006f || bw > gw * 0.06f) continue
            if (bh < gw * 0.006f || bh > gw * 0.10f) continue
            val aspect = bw.toFloat() / bh.coerceAtLeast(1)
            if (aspect < 0.5f || aspect > 2.2f) continue
            if (c.fill < 0.30f) continue
            if (c.cx < gw / 2f) cL++ else cR++
        }
        return cL to cR
    }

    /** 框选区域按横向 4 等分，每格里亮且高饱和的像素占比 >= 10% 算这一颗亮着。 */
    private fun countChakraSlots(roi: FloatArray, gw: Int, gh: Int): Int {
        val x0 = (roi[0] * gw).toInt().coerceIn(0, gw - 1)
        val x1 = (roi[2] * gw).toInt().coerceIn(x0 + 1, gw)
        val y0 = (roi[1] * gh).toInt().coerceIn(0, gh - 1)
        val y1 = (roi[3] * gh).toInt().coerceIn(y0 + 1, gh)
        val w = x1 - x0
        if (w < 8 || y1 - y0 < 2) return 0
        var lit = 0
        for (i in 0 until 4) {
            val sx0 = x0 + w * i / 4
            val sx1 = x0 + w * (i + 1) / 4
            var bright = 0
            var total = 0
            for (y in y0 until y1) {
                val off = y * gw
                for (x in sx0 until sx1) {
                    val r = rBuf[off + x]
                    val g = gBuf[off + x]
                    val b = bBuf[off + x]
                    val mx = Math.max(r, Math.max(g, b))
                    val mn = Math.min(r, Math.min(g, b))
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

    private fun updateChakraStability(cL: Int, cR: Int, nowMs: Long) {
        if (cL != candL) {
            candL = cL
            candCountL = 1
        } else {
            candCountL++
        }
        if (candCountL >= 2) {
            if (stableL >= 0 && cL == stableL - 1) {
                lastChakraDropLAt = nowMs
            }
            stableL = cL
        }
        if (cR != candR) {
            candR = cR
            candCountR = 1
        } else {
            candCountR++
        }
        if (candCountR >= 2) {
            if (stableR >= 0 && cR == stableR - 1) {
                lastChakraDropRAt = nowMs
            }
            stableR = cR
        }
    }

    private fun pickRing(list: List<Comp>, gw: Int): Comp? {
        var best: Comp? = null
        for (c in list) {
            val bw = c.bw
            val bh = c.bh
            if (bw < gw * 0.035f || bw > gw * 0.33f) continue
            val aspect = bw.toFloat() / bh.coerceAtLeast(1)
            if (aspect < 1.1f || aspect > 8.0f) continue
            if (c.fill < 0.08f || c.fill > 0.85f) continue
            if (best == null || c.area > best.area) best = c
        }
        return best
    }

    /** 4 邻域连通块标记，只在 [y0, y1) 范围内处理。 */
    private fun label(mask: BooleanArray, gw: Int, gh: Int, y0: Int, y1: Int, minArea: Int): List<Comp> {
        val seen = BooleanArray(gw * gh)
        val out = ArrayList<Comp>()
        val stack = IntArray(gw * (y1 - y0).coerceAtLeast(1))
        val yStart = y0.coerceAtLeast(0)
        val yEnd = y1.coerceAtMost(gh)
        for (y in yStart until yEnd) {
            val rowOff = y * gw
            for (x in 0 until gw) {
                val idx = rowOff + x
                if (!mask[idx] || seen[idx]) continue
                var sp = 0
                stack[sp++] = idx
                seen[idx] = true
                var c = Comp()
                c.minX = x; c.maxX = x; c.minY = y; c.maxY = y
                while (sp > 0) {
                    val cur = stack[--sp]
                    val cy = cur / gw
                    val cx = cur - cy * gw
                    c.area++
                    c.sumX += cx
                    c.sumY += cy
                    if (cx < c.minX) c.minX = cx
                    if (cx > c.maxX) c.maxX = cx
                    if (cy < c.minY) c.minY = cy
                    if (cy > c.maxY) c.maxY = cy
                    if (cx > 0) {
                        val n = cur - 1
                        if (mask[n] && !seen[n]) { seen[n] = true; stack[sp++] = n }
                    }
                    if (cx < gw - 1) {
                        val n = cur + 1
                        if (mask[n] && !seen[n]) { seen[n] = true; stack[sp++] = n }
                    }
                    if (cy > yStart) {
                        val n = cur - gw
                        if (mask[n] && !seen[n]) { seen[n] = true; stack[sp++] = n }
                    }
                    if (cy < yEnd - 1) {
                        val n = cur + gw
                        if (mask[n] && !seen[n] && n < mask.size) { seen[n] = true; stack[sp++] = n }
                    }
                }
                if (c.area >= minArea) out.add(c)
            }
        }
        return out
    }
}
