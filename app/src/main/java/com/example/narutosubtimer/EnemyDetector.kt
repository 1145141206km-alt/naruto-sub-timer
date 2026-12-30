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
        val blueY: Float,
        /** 掉豆事件发生的帧时间；用它可以抵消确认延迟，让倒计时更准时。 */
        val eventAtMs: Long = 0L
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
        hasPrevL = false; hasPrevR = false
        lastReadyL = -1; lastReadyR = -1
        pendingReadyL = -1; pendingReadyR = -1
        pendingHitsL = 0; pendingHitsR = 0
        validAtL = NEVER; validAtR = NEVER
        gapFromL = NEVER; gapFromR = NEVER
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

    // 查克拉（替身豆）三态状态机，参考开源项目 naruto-substitute-timer 的 SideClock 思路：
    // 未知帧不推断、掉豆需连续确认、掉多颗视为大招不开始计时、长间隔后重新同步基线。
    private var hasPrevL = false
    private var hasPrevR = false
    private var lastReadyL = -1
    private var lastReadyR = -1
    private var pendingReadyL = -1
    private var pendingReadyR = -1
    private var pendingHitsL = 0
    private var pendingHitsR = 0
    private var pendingFirstAtL = NEVER
    private var pendingFirstAtR = NEVER
    private var validAtL = NEVER
    private var validAtR = NEVER
    private var gapFromL = NEVER
    private var gapFromR = NEVER
    private var lastReadableCountL = -1
    private var lastReadableCountR = -1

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
        hasPrevL = false
        hasPrevR = false
        lastReadyL = -1
        lastReadyR = -1
        pendingReadyL = -1
        pendingReadyR = -1
        pendingHitsL = 0
        pendingHitsR = 0
        pendingFirstAtL = NEVER
        pendingFirstAtR = NEVER
        validAtL = NEVER
        validAtR = NEVER
        gapFromL = NEVER
        gapFromR = NEVER
        lastReadableCountL = -1
        lastReadableCountR = -1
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
            return Result(false, false, "", chakraLeft, chakraRight, 0, -1f, -1f, -1f, -1f, 0L)
        }
        val ds = Math.max(1, Math.round(width / DS_MAX.toFloat()))
        val gw = width / ds
        val bandH = bottom - top
        val gh = bandH / ds
        if (gw < 32 || gh < 16) {
            return Result(false, false, "", chakraLeft, chakraRight, 0, -1f, -1f, -1f, -1f, 0L)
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
            return Result(false, false, "buf", chakraLeft, chakraRight, 0, -1f, -1f, -1f, -1f, 0L)
        }
        return process(buf, rowStride, pixelStride, gw, gh, ds, width, height, top, nowMs, smokeTriggered)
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
        buf: ByteBuffer,
        rowStride: Int,
        pixelStride: Int,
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
        // 默认使用按实机截图校准过的左右查克拉横条（4 槽亮色检测），用户框选时用框选区域
        // 用原始采集分辨率 + 游戏内容区采样查克拉豆，避免降采样把小菱形糊掉
        val statesL = ChakraCounter.readStates(
            buf, width, height, rowStride, pixelStride,
            customRoiL ?: ChakraCounter.DEFAULT_LEFT, rightSide = false
        )
        val statesR = ChakraCounter.readStates(
            buf, width, height, rowStride, pixelStride,
            customRoiR ?: ChakraCounter.DEFAULT_RIGHT, rightSide = true
        )
        cL = ChakraCounter.countLit(statesL)
        cR = ChakraCounter.countLit(statesR)
        // cL/cR == -1 表示这一帧该侧不可读（有未知格或亮暗顺序不可能），不能当成掉豆
        val readL = cL in 0..4
        val readR = cR in 0..4
        if (readL || readR) hudValidFrames++
        if (readL) lastReadableCountL = cL
        if (readR) lastReadableCountR = cR
        chakraLeft = if (readL) cL else lastReadableCountL
        chakraRight = if (readR) cR else lastReadableCountR
        observeChakraSide(true, if (readL) cL else -1, readL, nowMs)
        observeChakraSide(false, if (readR) cR else -1, readR, nowMs)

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
        // 参考开源替身计时器：读豆可靠时「敌方查克拉掉 1 颗」本身就是替身信号，
        // 不再强制同时出现白烟/瞬移等第二信号（那会漏掉很多正常替身）。
        // 只有确认了我方名字所在侧，才知道哪一边是敌方。
        val enemyDropAt = if (!sideDetected) NEVER
            else if (mySide == SIDE_RIGHT) lastChakraDropLAt else lastChakraDropRAt
        val recent = { ts: Long -> nowMs - ts <= EVENT_WINDOW_MS }
        val enemyDrop = recent(enemyDropAt)
        val smoke = recent(lastSmokeAt)
        val redTele = recent(lastRedTeleportAt)
        val nearAlly = recent(lastNearAllyAt)
        val log = recent(lastLogAt)

        var score = 0
        if (enemyDrop) score += 30
        if (redTele) score += 30
        if (smoke) score += 20
        if (log) score += 15
        if (nearAlly) score += 10
        lastScore = score

        val hudKnown = hudValidFrames > 2 && frameCount > 10
        // 查克拉不可读时，才退回到白烟兜底（且要求白烟集中）
        val fallbackSmoke = smoke && !hudKnown && nowMs - lastSmokeAt <= 400L && nowMs - lastRedTeleportAt > 900L
        val triggered = (enemyDrop || fallbackSmoke) && nowMs - lastTriggerAt >= COOLDOWN_MS

        var reason = ""
        var eventAt = 0L
        if (triggered) {
            eventAt = if (enemyDrop) enemyDropAt else lastSmokeAt
            lastTriggerAt = nowMs
            val sb = StringBuilder()
            if (enemyDrop) sb.append("敌方查克拉-1 ")
            else if (fallbackSmoke) sb.append("白烟兜底 ")
            if (smoke && enemyDrop) sb.append("白烟 ")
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
        return Result(true, triggered, reason, cL, cR, score, redX, redY, blueX, blueY, eventAt)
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

    private fun observeChakraSide(isLeft: Boolean, ready: Int, readable: Boolean, nowMs: Long) {
        val maxGap = 1500L
        // 读取上次状态
        var hasPrev = if (isLeft) hasPrevL else hasPrevR
        var lastReady = if (isLeft) lastReadyL else lastReadyR
        var pendingReady = if (isLeft) pendingReadyL else pendingReadyR
        var pendingHits = if (isLeft) pendingHitsL else pendingHitsR
        var pendingFirstAt = if (isLeft) pendingFirstAtL else pendingFirstAtR
        var validAt = if (isLeft) validAtL else validAtR
        var gapFrom = if (isLeft) gapFromL else gapFromR

        if (!readable) {
            if (gapFrom == NEVER) gapFrom = nowMs
            if (validAt != NEVER && nowMs - validAt > maxGap) {
                // 太长不可读：下一次可读重新建立基线
                hasPrev = false
                pendingReady = -1
                pendingHits = 0
            }
            return storeSide(isLeft, hasPrev, lastReady, pendingReady, pendingHits, pendingFirstAt, validAt, gapFrom)
        }

        gapFrom = NEVER
        validAt = nowMs
        if (!hasPrev) {
            hasPrev = true
            lastReady = ready
            pendingReady = -1
            pendingHits = 0
            return storeSide(isLeft, hasPrev, lastReady, pendingReady, pendingHits, pendingFirstAt, validAt, gapFrom)
        }
        if (ready == lastReady) {
            pendingReady = -1
            pendingHits = 0
            return storeSide(isLeft, hasPrev, lastReady, pendingReady, pendingHits, pendingFirstAt, validAt, gapFrom)
        }
        if (pendingHits == 0 || pendingReady != ready) {
            pendingReady = ready
            pendingHits = 1
            pendingFirstAt = nowMs
        } else {
            pendingHits++
        }
        if (pendingHits < 2) {
            return storeSide(isLeft, hasPrev, lastReady, pendingReady, pendingHits, pendingFirstAt, validAt, gapFrom)
        }
        // 连续 2 帧确认了变化
        // 掉 1 颗 = 替身；掉 2 颗以上（大招/换人）只重同步基线，不开始倒计时
        if (ready == lastReady - 1) {
            val dropAt = pendingFirstAt
            if (isLeft) lastChakraDropLAt = dropAt else lastChakraDropRAt = dropAt
        }
        // 其他变化（回豆、掉多颗/大招/换人）只更新基线，不开始计时
        lastReady = ready
        pendingReady = -1
        pendingHits = 0
        storeSide(isLeft, hasPrev, lastReady, pendingReady, pendingHits, pendingFirstAt, validAt, gapFrom)
    }

    private fun storeSide(
        isLeft: Boolean, hasPrev: Boolean, lastReady: Int, pendingReady: Int,
        pendingHits: Int, pendingFirstAt: Long, validAt: Long, gapFrom: Long
    ) {
        if (isLeft) {
            hasPrevL = hasPrev; lastReadyL = lastReady; pendingReadyL = pendingReady
            pendingHitsL = pendingHits; pendingFirstAtL = pendingFirstAt
            validAtL = validAt; gapFromL = gapFrom
        } else {
            hasPrevR = hasPrev; lastReadyR = lastReady; pendingReadyR = pendingReady
            pendingHitsR = pendingHits; pendingFirstAtR = pendingFirstAt
            validAtR = validAt; gapFromR = gapFrom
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
