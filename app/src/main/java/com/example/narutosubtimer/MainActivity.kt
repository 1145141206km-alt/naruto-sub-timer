package com.example.narutosubtimer

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.AnimationDrawable
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

class MainActivity : Activity(), TimerCore.Listener {

    private lateinit var timeText: TextView
    private lateinit var statusText: TextView
    private lateinit var autoStatus: TextView
    private lateinit var startButton: Button
    private lateinit var overlayButton: Button
    private lateinit var autoButton: Button
    private lateinit var sizeLabel: TextView
    private lateinit var sizeSeek: SeekBar
    private lateinit var sideStatus: TextView
    private lateinit var nameInput: EditText
    private var shotBitmap: Bitmap? = null
    private var shotBandTop = 0
    private var shotBandH = 0
    private var shotFullH = 0
    private lateinit var shotView: BoxSelectImageView
    private lateinit var shotStatus: TextView
    private lateinit var shotAnalyzeButton: Button
    private var roiLeft: FloatArray? = null
    private var roiRight: FloatArray? = null
    private var shotBusy = false
    private val sensButtons = arrayOfNulls<Button>(3)
    private val colorButtons = ArrayList<Pair<Button, Int>>()
    private val pageTabs = ArrayList<Button>()
    private val pages = ArrayList<ScrollView>()
    private var currentPage = 0
    private lateinit var prefs: SharedPreferences

    private val handler = Handler(Looper.getMainLooper())
    private var sensLevel = SmokeDetector.SENS_MID
    private var overlayPermAsked = false
    private var overlaySize = FloatingTimerService.DEFAULT_SIZE
    private var overlayColor = FloatingTimerService.DEFAULT_COLOR
    private var myName = ""
    private var manualSide = -1
    private var calibrating = false

    private val refresher = object : Runnable {
        override fun run() {
            refreshAutoStatus()
            handler.postDelayed(this, 500L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = TimerCore.prefs(this)
        TimerCore.attach(this)
        sensLevel = prefs.getInt(AutoDetector.KEY_SENS, SmokeDetector.SENS_MID)
        overlaySize = prefs.getInt(FloatingTimerService.KEY_SIZE, FloatingTimerService.DEFAULT_SIZE)
            .coerceIn(FloatingTimerService.MIN_SIZE, FloatingTimerService.MAX_SIZE)
        overlayColor = prefs.getInt(FloatingTimerService.KEY_COLOR, FloatingTimerService.DEFAULT_COLOR)
        myName = prefs.getString(AutoDetector.KEY_MY_NAME, "") ?: ""
        manualSide = prefs.getInt("manual_side", -1)
        roiLeft = ChakraCounter.decode(prefs.getString(ChakraCounter.KEY_ROI_LEFT, null))
        roiRight = ChakraCounter.decode(prefs.getString(ChakraCounter.KEY_ROI_RIGHT, null))
        buildUi()
        // 注意：必须在 buildUi() 之后注册监听，addListener 会立刻回调 onTimerChanged()
        TimerCore.addListener(this)
        requestNotificationPermissionIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        refreshButtons()
        refreshAutoStatus()
        handler.removeCallbacks(refresher)
        handler.post(refresher)
        onTimerChanged()
        // 用户刚从“允许悬浮窗”页面返回：自动打开悬浮窗
        if (overlayPermAsked && Settings.canDrawOverlays(this) && !FloatingTimerService.isRunning) {
            overlayPermAsked = false
            val intent = Intent(this, FloatingTimerService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
                else startService(intent)
            } catch (_: Exception) {
            }
            handler.postDelayed({ refreshButtons() }, 300)
        }
    }

    override fun onPause() {
        handler.removeCallbacks(refresher)
        super.onPause()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = getDrawable(R.drawable.bg_ocean)
            setPadding(dp(10), dp(24), dp(10), dp(8))
        }

        // 顶部页面切换栏
        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val tabLabels = arrayOf("计时", "识别", "悬浮窗", "截图", "主题")
        for (i in tabLabels.indices) {
            val tab = Button(this).apply {
                text = tabLabels[i]
                textSize = 14f
                setOnClickListener { showPage(i) }
            }
            pageTabs.add(tab)
            tabRow.addView(tab, LinearLayout.LayoutParams(0, dp(42), 1f).apply {
                setMargins(dp(3), 0, dp(3), 0)
            })
        }
        root.addView(tabRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        val content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1f
        ))

        // 第 1 页：计时（含我方名字输入）
        // 第 2 页：自动识别
        // 第 3 页：悬浮窗设置
        // 第 4 页：主题说明
        for (i in 0 until 5) {
            val page = ScrollView(this).apply { isFillViewport = true }
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(16), dp(10), dp(16), dp(24))
            }
            when (i) {
                0 -> buildTimerPage(box)
                1 -> buildDetectPage(box)
                2 -> buildOverlayPage(box)
                3 -> buildScreenshotPage(box)
                else -> buildThemePage(box)
            }
            page.addView(box)
            content.addView(page, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ))
            pages.add(page)
        }

        setContentView(root)
        showPage(0)
    }

    private fun buildTimerPage(box: LinearLayout) {
        val banner = ImageView(this).apply {
            setImageResource(R.drawable.whale_girl_banner)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        box.addView(banner, LinearLayout.LayoutParams(dp(220), dp(92)).apply { bottomMargin = dp(2) })

        // 会动的大肥鱼（官方鲸娘像素动画 8 帧）
        val whaleAnim = ImageView(this).apply {
            setBackgroundResource(R.drawable.whale_girl_anim)
            scaleType = ImageView.ScaleType.FIT_CENTER
            post {
                (background as? AnimationDrawable)?.let { if (!it.isRunning) it.start() }
            }
        }
        box.addView(whaleAnim, LinearLayout.LayoutParams(dp(96), dp(94)).apply { bottomMargin = dp(2) })

        box.addView(TextView(this).apply {
            text = "大肥鱼 · 鲸娘替身计时"
            setTextColor(C_FOAM)
            textSize = 22f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            gravity = Gravity.CENTER
        })

        box.addView(TextView(this).apply {
            setTextColor(C_MUTED)
            textSize = 13f
            gravity = Gravity.CENTER
            text = "我方游戏名字（按名字判断敌我，不靠红蓝圈）"
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })

        val nameRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        nameInput = EditText(this).apply {
            setText(myName)
            hint = "例如：干饭人"
            textSize = 15f
            setTextColor(C_TEXT)
            setHintTextColor(C_MUTED)
            isSingleLine = true
            background = roundedBackground(C_CARD, 10f)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        val saveNameBtn = Button(this).apply {
            text = "保存"
            textSize = 14f
            setOnClickListener { saveMyName() }
        }
        nameRow.addView(nameInput, LinearLayout.LayoutParams(0, dp(48), 1f))
        nameRow.addView(saveNameBtn, LinearLayout.LayoutParams(dp(72), dp(48)))
        box.addView(nameRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })

        timeText = TextView(this).apply {
            setTextColor(C_ACCENT)
            textSize = 72f
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        box.addView(timeText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(18) })

        statusText = TextView(this).apply {
            setTextColor(C_MUTED)
            textSize = 16f
            gravity = Gravity.CENTER
        }
        box.addView(statusText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        startButton = Button(this).apply {
            text = "开始"
            setTextColor(Color.WHITE)
            textSize = 18f
            background = roundedBackground(C_ACCENT, 14f)
            setOnClickListener { toggleTimer() }
        }
        box.addView(startButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(56)
        ).apply { topMargin = dp(22) })

        val shortcutRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val detectShortcut = Button(this).apply {
            text = "识别设置"
            textSize = 14f
            setTextColor(C_TEXT)
            background = roundedBackground(C_CARD, 12f)
            setOnClickListener { showPage(1) }
        }
        val overlayShortcut = Button(this).apply {
            text = "悬浮窗设置"
            textSize = 14f
            setTextColor(C_TEXT)
            background = roundedBackground(C_CARD, 12f)
            setOnClickListener { showPage(2) }
        }
        shortcutRow.addView(detectShortcut, LinearLayout.LayoutParams(0, dp(44), 1f).apply {
            setMargins(dp(3), 0, dp(3), 0)
        })
        shortcutRow.addView(overlayShortcut, LinearLayout.LayoutParams(0, dp(44), 1f).apply {
            setMargins(dp(3), 0, dp(3), 0)
        })
        box.addView(shortcutRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })
    }

    private fun buildDetectPage(box: LinearLayout) {
        box.addView(pageTitle("自动识别敌方替身"))
        box.addView(pageHint("先用名字判断我方在哪一侧，再判断敌方替身冷却。\n若名字识别不准，可手动选「我方在左 / 我方在右」；再点「重新校准查克拉」用当前画面校准。"))

        autoButton = Button(this).apply {
            text = "开启自动识别敌方替身"
            setTextColor(Color.WHITE)
            textSize = 18f
            background = roundedBackground(C_AUTO, 14f)
            setOnClickListener { toggleAutoDetect() }
        }
        box.addView(autoButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(56)
        ).apply { topMargin = dp(12) })

        // 手动指定我方方位（OCR 认不准时的兜底，优先级高于 OCR）
        val sideRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val myLeftBtn = Button(this).apply {
            text = "我方在左"
            textSize = 13f
            setOnClickListener { setManualSide(EnemyDetector.SIDE_LEFT) }
        }
        val myRightBtn = Button(this).apply {
            text = "我方在右"
            textSize = 13f
            setOnClickListener { setManualSide(EnemyDetector.SIDE_RIGHT) }
        }
        val myAutoBtn = Button(this).apply {
            text = "按名字自动"
            textSize = 13f
            setOnClickListener { setManualSide(-1) }
        }
        for (b in arrayOf(myLeftBtn, myRightBtn, myAutoBtn)) {
            sideRow.addView(b, LinearLayout.LayoutParams(0, dp(42), 1f).apply {
                setMargins(dp(2), 0, dp(2), 0)
            })
        }
        box.addView(sideRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        val calibrateBtn = Button(this).apply {
            text = "用当前画面重新校准查克拉"
            textSize = 13f
            setOnClickListener { calibrateChakraFromLive() }
        }
        box.addView(calibrateBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(42)
        ).apply { topMargin = dp(6) })

        box.addView(TextView(this).apply {
            setTextColor(C_MUTED)
            textSize = 13f
            gravity = Gravity.CENTER
            text = "识别灵敏度"
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(14) })

        val sensRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val labels = arrayOf("低", "中", "高")
        for (i in 0 until 3) {
            val b = Button(this).apply {
                text = labels[i]
                textSize = 16f
                setOnClickListener { setSensitivity(i) }
            }
            sensButtons[i] = b
            sensRow.addView(b, LinearLayout.LayoutParams(0, dp(44), 1f).apply {
                setMargins(dp(3), 0, dp(3), 0)
            })
        }
        box.addView(sensRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })

        sideStatus = TextView(this).apply {
            setTextColor(C_MUTED)
            textSize = 13f
            gravity = Gravity.CENTER
            text = "我方方位：等待名字识别"
        }
        box.addView(sideStatus, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) })

        autoStatus = TextView(this).apply {
            setTextColor(C_MUTED)
            textSize = 13f
            gravity = Gravity.CENTER
            text = "自动识别未开启"
        }
        box.addView(autoStatus, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })

        box.addView(TextView(this).apply {
            setTextColor(C_MUTED)
            textSize = 12f
            gravity = Gravity.CENTER
            text = "提示：自动识别需要先在上方「计时」页填好我方名字并保存；\n识别名字时保持游戏画面顶部名字栏可见。"
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(14) })
    }

    private fun buildOverlayPage(box: LinearLayout) {
        box.addView(pageTitle("悬浮条设置"))
        box.addView(pageHint("在游戏画面上显示替身剩余时间，可调大小和颜色。"))

        overlayButton = Button(this).apply {
            text = "开启悬浮窗"
            setTextColor(C_TEXT)
            textSize = 18f
            background = roundedBackground(C_CARD, 14f)
            setOnClickListener { toggleOverlay() }
        }
        box.addView(overlayButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(56)
        ).apply { topMargin = dp(16) })

        sizeLabel = TextView(this).apply {
            setTextColor(C_MUTED)
            textSize = 14f
            gravity = Gravity.CENTER
            text = "悬浮条高度：${overlaySize}dp"
        }
        box.addView(sizeLabel, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(16) })

        sizeSeek = SeekBar(this).apply {
            max = FloatingTimerService.MAX_SIZE - FloatingTimerService.MIN_SIZE
            progress = overlaySize - FloatingTimerService.MIN_SIZE
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    overlaySize = progress + FloatingTimerService.MIN_SIZE
                    sizeLabel.text = "悬浮条高度：${overlaySize}dp"
                    if (fromUser) saveOverlayStyle()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        box.addView(sizeSeek, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        box.addView(TextView(this).apply {
            setTextColor(C_MUTED)
            textSize = 13f
            gravity = Gravity.CENTER
            text = "悬浮窗颜色"
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })

        val colorRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val palette = intArrayOf(
            0xFF8FB8FF.toInt(), // 鲸娘浅蓝
            0xFF3B5BDB.toInt(), // 鲸娘蓝
            0xFFFFFFFF.toInt(), // 女仆白
            0xFFB8CCFF.toInt(), // 海雾蓝
            0xFF6FA8FF.toInt(), // 海水蓝
            0xFF173A6B.toInt(), // 深海蓝
            0xFF0B1B3A.toInt(), // 夜空蓝
            0xFFFF9BB8.toInt()  // 鲸娘粉
        )
        for (c in palette) {
            val b = Button(this).apply {
                text = ""
                background = roundedBackground(c, 18f)
                setOnClickListener {
                    overlayColor = c
                    saveOverlayStyle()
                    refreshButtons()
                }
            }
            colorButtons.add(b to c)
            colorRow.addView(b, LinearLayout.LayoutParams(0, dp(40), 1f).apply {
                setMargins(dp(2), 0, dp(2), 0)
            })
        }
        box.addView(colorRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })
    }

    private fun buildScreenshotPage(box: LinearLayout) {
        box.addView(pageTitle("截图识别测试"))
        box.addView(pageHint("选一张游戏截图，自动识别顶部左右名字和查克拉；\n也可在图上拖动框选左右查克拉区域，框选会保存并用于实机识别。"))

        val pickBtn = Button(this).apply {
            text = "选择游戏截图"
            setTextColor(Color.WHITE)
            textSize = 16f
            background = roundedBackground(C_AUTO, 12f)
            setOnClickListener { pickScreenshot() }
        }
        box.addView(pickBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(50)
        ).apply { topMargin = dp(12) })

        // 从实机录屏里直接截取当前游戏画面（需先开启自动识别）
        val liveShotBtn = Button(this).apply {
            text = "截取当前游戏画面"
            setTextColor(Color.WHITE)
            textSize = 16f
            background = roundedBackground(C_ACCENT, 12f)
            setOnClickListener { captureLiveScreenshot() }
        }
        box.addView(liveShotBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(50)
        ).apply { topMargin = dp(8) })

        shotView = BoxSelectImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            minimumHeight = dp(200)
            onBoxSelected = { side, norm ->
                val bandH = if (shotBandH > 0) shotBandH else (shotBitmap?.height ?: 1)
                val fullH = if (shotFullH > 0) shotFullH else (shotBitmap?.height ?: bandH)
                val bandNorm = ChakraCounter.mapFullToBand(norm, shotBandTop, bandH, fullH)
                if (side == 0) roiLeft = bandNorm else roiRight = bandNorm
                saveChakraRoi()
                refreshShotStatus()
            }
        }
        box.addView(shotView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(260)
        ).apply { topMargin = dp(10) })

        val boxRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val leftBtn = Button(this).apply {
            text = "框选左查克拉"
            textSize = 13f
            setOnClickListener { startBoxSelect(0) }
        }
        val rightBtn = Button(this).apply {
            text = "框选右查克拉"
            textSize = 13f
            setOnClickListener { startBoxSelect(1) }
        }
        boxRow.addView(leftBtn, LinearLayout.LayoutParams(0, dp(44), 1f).apply {
            setMargins(dp(2), 0, dp(2), 0)
        })
        boxRow.addView(rightBtn, LinearLayout.LayoutParams(0, dp(44), 1f).apply {
            setMargins(dp(2), 0, dp(2), 0)
        })
        box.addView(boxRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        val clearBtn = Button(this).apply {
            text = "清除框选（用默认查克拉区域）"
            textSize = 13f
            setOnClickListener {
                roiLeft = null
                roiRight = null
                val bandH = if (shotBandH > 0) shotBandH else (shotBitmap?.height ?: 1)
                val fullH = if (shotFullH > 0) shotFullH else (shotBitmap?.height ?: bandH)
                shotView.boxLeft = ChakraCounter.mapBandToFull(ChakraCounter.DEFAULT_LEFT, shotBandTop, bandH, fullH)
                shotView.boxRight = ChakraCounter.mapBandToFull(ChakraCounter.DEFAULT_RIGHT, shotBandTop, bandH, fullH)
                saveChakraRoi()
                refreshShotStatus()
            }
        }
        box.addView(clearBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(42)
        ).apply { topMargin = dp(6) })

        shotAnalyzeButton = Button(this).apply {
            text = "识别这张图"
            setTextColor(Color.WHITE)
            textSize = 16f
            background = roundedBackground(C_ACCENT, 12f)
            setOnClickListener { analyzeScreenshot() }
        }
        box.addView(shotAnalyzeButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(50)
        ).apply { topMargin = dp(10) })

        shotStatus = TextView(this).apply {
            setTextColor(C_MUTED)
            textSize = 13f
            gravity = Gravity.CENTER
            text = "请先选择一张游戏截图"
        }
        box.addView(shotStatus, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })

    }

    private fun pickScreenshot() {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "image/*"
            addCategory(Intent.CATEGORY_OPENABLE)
        }
        try {
            startActivityForResult(Intent.createChooser(intent, "选择游戏截图"), REQ_PICK_IMAGE)
        } catch (e: Exception) {
            Toast.makeText(this, "打不开图片选择器", Toast.LENGTH_SHORT).show()
        }
    }

    private fun startBoxSelect(side: Int) {
        if (shotBitmap == null) {
            Toast.makeText(this, "请先选择游戏截图", Toast.LENGTH_SHORT).show()
            return
        }
        shotView.selectSide = side
        Toast.makeText(
            this,
            if (side == 0) "在图上按住拖动，框出左边查克拉 4 颗菱形所在的横条"
            else "在图上按住拖动，框出右边查克拉 4 颗菱形所在的横条",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun saveChakraRoi() {
        prefs.edit()
            .putString(ChakraCounter.KEY_ROI_LEFT, ChakraCounter.encode(roiLeft))
            .putString(ChakraCounter.KEY_ROI_RIGHT, ChakraCounter.encode(roiRight))
            .apply()
        AutoDetector.setChakraRoi(roiLeft, roiRight)
    }

    private fun loadScreenshot(uri: Uri) {
        try {
            val raw = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            if (raw == null) {
                Toast.makeText(this, "图片打不开", Toast.LENGTH_SHORT).show()
                return
            }
            val maxSide = 1600
            val scaled = if (raw.width > maxSide || raw.height > maxSide) {
                val ratio = maxSide.toFloat() / maxOf(raw.width, raw.height)
                Bitmap.createScaledBitmap(
                    raw,
                    (raw.width * ratio).toInt().coerceAtLeast(1),
                    (raw.height * ratio).toInt().coerceAtLeast(1),
                    true
                )
            } else raw
            shotBitmap = scaled
            val band = ChakraCounter.detectBand(scaled)
            shotBandTop = band?.get(0) ?: 0
            shotBandH = band?.let { it[1] - it[0] } ?: scaled.height
            shotFullH = scaled.height
            shotView.setImageBitmap(scaled)
            shotView.boxLeft = ChakraCounter.mapBandToFull(roiLeft ?: ChakraCounter.DEFAULT_LEFT, shotBandTop, shotBandH, shotFullH)
            shotView.boxRight = ChakraCounter.mapBandToFull(roiRight ?: ChakraCounter.DEFAULT_RIGHT, shotBandTop, shotBandH, shotFullH)
            refreshShotStatus()
        } catch (e: Exception) {
            Toast.makeText(this, "读取图片失败：" + e.javaClass.simpleName, Toast.LENGTH_SHORT).show()
        }
    }

    private fun captureLiveScreenshot() {
        if (!AutoDetector.isRunning()) {
            Toast.makeText(this, "请先到「识别」页开启自动识别（需要录屏授权），再截取游戏画面", Toast.LENGTH_LONG).show()
            showPage(1)
            return
        }
        if (shotBusy) return
        shotBusy = true
        shotAnalyzeButton.text = "截取中…"
        shotStatus.text = "正在截取当前游戏画面…"
        AutoDetector.requestScreenshot { bmp ->
            runOnUiThread {
                shotBusy = false
                shotAnalyzeButton.text = "识别这张图"
                if (bmp == null) {
                    shotStatus.text = "截取失败：自动识别未在运行或这一帧还没准备好"
                    return@runOnUiThread
                }
                shotBitmap = bmp
                val band = ChakraCounter.detectBand(bmp)
                shotBandTop = band?.get(0) ?: 0
                shotBandH = band?.let { it[1] - it[0] } ?: bmp.height
                shotFullH = bmp.height
                shotView.setImageBitmap(bmp)
                shotView.boxLeft = ChakraCounter.mapBandToFull(roiLeft ?: ChakraCounter.DEFAULT_LEFT, shotBandTop, shotBandH, shotFullH)
                shotView.boxRight = ChakraCounter.mapBandToFull(roiRight ?: ChakraCounter.DEFAULT_RIGHT, shotBandTop, shotBandH, shotFullH)
                shotStatus.text = "已截取当前画面 ${bmp.width}x${bmp.height}，正在识别名字和查克拉…"
                analyzeScreenshot()
            }
        }
    }

    private fun analyzeScreenshot() {
        val bmp = shotBitmap
        if (bmp == null) {
            Toast.makeText(this, "请先选择游戏截图", Toast.LENGTH_SHORT).show()
            return
        }
        if (shotBusy) return
        shotBusy = true
        shotAnalyzeButton.text = "识别中…"
        shotStatus.text = "正在识别名字和查克拉…"
        val bandTop = shotBandTop
        val bandH = if (shotBandH > 0) shotBandH else bmp.height
        val fullH = if (shotFullH > 0) shotFullH else bmp.height
        val lBand = roiLeft ?: ChakraCounter.DEFAULT_LEFT
        val rBand = roiRight ?: ChakraCounter.DEFAULT_RIGHT
        val l = ChakraCounter.mapBandToFull(lBand, bandTop, bandH, fullH)
        val r = ChakraCounter.mapBandToFull(rBand, bandTop, bandH, fullH)
        val stL = ChakraCounter.readStates(bmp, l, false)
        val stR = ChakraCounter.readStates(bmp, r, true)
        val cL = ChakraCounter.countLit(stL)
        val cR = ChakraCounter.countLit(stR)
        val chakraLText = if (cL < 0) "不可判定" else "$cL / 4"
        val chakraRText = if (cR < 0) "不可判定" else "$cR / 4"
        ScreenshotAnalyzer.analyzeOcr(bmp, myName) { res ->
            runOnUiThread {
                shotBusy = false
                shotAnalyzeButton.text = "识别这张图"
                val sideText = when {
                    myName.isEmpty() -> "未填我方名字（请先到「计时」页填名字）"
                    res.side == EnemyDetector.SIDE_LEFT -> "名字「$myName」在左 → 我方在左，敌方在右"
                    res.side == EnemyDetector.SIDE_RIGHT -> "名字「$myName」在右 → 我方在右，敌方在左"
                    else -> "没识别到我方名字「$myName」（看下面 OCR 原文）"
                }
                shotStatus.text = "OCR 左：${res.left.ifEmpty { "-" }}\n" +
                    "OCR 右：${res.right.ifEmpty { "-" }}\n" +
                    "识别我方：$sideText\n" +
                    "查克拉：左 $chakraLText（${if (roiLeft != null) "已框选" else "默认区域"}）  右 $chakraRText（${if (roiRight != null) "已框选" else "默认区域"}）"
            }
        }
    }

    private fun refreshShotStatus() {
        if (!::shotStatus.isInitialized) return
        val bmp = shotBitmap
        if (bmp == null) {
            shotStatus.text = "请先选择一张游戏截图"
            return
        }
        val bandTop = shotBandTop
        val bandH = if (shotBandH > 0) shotBandH else bmp.height
        val fullH = if (shotFullH > 0) shotFullH else bmp.height
        val l = ChakraCounter.mapBandToFull(roiLeft ?: ChakraCounter.DEFAULT_LEFT, bandTop, bandH, fullH)
        val r = ChakraCounter.mapBandToFull(roiRight ?: ChakraCounter.DEFAULT_RIGHT, bandTop, bandH, fullH)
        val cL = ChakraCounter.countLit(ChakraCounter.readStates(bmp, l, false))
        val cR = ChakraCounter.countLit(ChakraCounter.readStates(bmp, r, true))
        val cLT = if (cL < 0) "不可判定" else "$cL / 4"
        val cRT = if (cR < 0) "不可判定" else "$cR / 4"
        shotStatus.text = "已选图 ${bmp.width}x${bmp.height}；点「识别这张图」识别名字和查克拉\n" +
            "当前查克拉：左 $cLT（${if (roiLeft != null) "已框选" else "默认区域"}）  右 $cRT（${if (roiRight != null) "已框选" else "默认区域"}）"
    }

    private fun buildThemePage(box: LinearLayout) {
        box.addView(pageTitle("鲸娘 · 大肥鱼主题"))

        val banner = ImageView(this).apply {
            setImageResource(R.drawable.whale_girl_banner)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        box.addView(banner, LinearLayout.LayoutParams(dp(240), dp(100)).apply { topMargin = dp(10) })

        val whaleAnim = ImageView(this).apply {
            setBackgroundResource(R.drawable.whale_girl_anim)
            scaleType = ImageView.ScaleType.FIT_CENTER
            post {
                (background as? AnimationDrawable)?.let { if (!it.isRunning) it.start() }
            }
        }
        box.addView(whaleAnim, LinearLayout.LayoutParams(dp(110), dp(108)).apply { topMargin = dp(8) })

        box.addView(TextView(this).apply {
            setTextColor(C_TEXT)
            textSize = 14f
            gravity = Gravity.CENTER
            setLineSpacing(dp(4).toFloat(), 1f)
            text = "主题：蓝发鲸娘（大肥鱼）像素女仆\n" +
                "颜色：鲸娘蓝 / 鲸娘浅蓝 / 海雾蓝 / 女仆粉\n\n" +
                "使用步骤：\n" +
                "1. 「计时」页填写我方游戏名字并保存\n" +
                "2. 「识别」页开启自动识别并授权录屏\n" +
                "3. 「悬浮窗」页开启悬浮条并调大小颜色\n" +
                "4. 回到游戏，画面顶部名字栏保持可见\n\n" +
                "版本：2.8"
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) })
    }

    private fun pageTitle(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(C_FOAM)
        textSize = 22f
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        gravity = Gravity.CENTER
    }

    private fun pageHint(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(C_MUTED)
        textSize = 13f
        gravity = Gravity.CENTER
    }

    private fun showPage(index: Int) {
        currentPage = index.coerceIn(0, pages.size - 1)
        for (i in pages.indices) {
            pages[i].visibility = if (i == currentPage) ScrollView.VISIBLE else ScrollView.GONE
        }
        refreshTabs()
    }

    private fun refreshTabs() {
        for (i in pageTabs.indices) {
            val b = pageTabs[i]
            val sel = i == currentPage
            b.setTextColor(if (sel) Color.WHITE else C_TEXT)
            b.background = roundedBackground(if (sel) C_AUTO else C_CARD, 12f)
        }
    }

    private fun setManualSide(side: Int) {
        manualSide = side
        prefs.edit().putInt("manual_side", side).apply()
        AutoDetector.setManualSide(side)
        Toast.makeText(
            this,
            when (side) {
                EnemyDetector.SIDE_LEFT -> "已手动设为我方在左，敌方在右"
                EnemyDetector.SIDE_RIGHT -> "已手动设为我方在右，敌方在左"
                else -> "已恢复按名字自动识别敌我"
            },
            Toast.LENGTH_SHORT
        ).show()
        refreshAutoStatus()
    }

    private fun calibrateChakraFromLive() {
        if (!AutoDetector.isRunning()) {
            Toast.makeText(this, "请先开启自动识别并进入对战画面", Toast.LENGTH_SHORT).show()
            return
        }
        if (calibrating) return
        calibrating = true
        Toast.makeText(this, "正在用当前画面校准查克拉位置…", Toast.LENGTH_SHORT).show()
        AutoDetector.requestScreenshot { bmp ->
            runOnUiThread {
                calibrating = false
                if (bmp == null) {
                    Toast.makeText(this, "校准失败，画面还没准备好", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                val roi = ChakraCounter.autoDetectRoi(bmp)
                if (roi == null) {
                    Toast.makeText(this, "没找到清晰的查克拉菱形，请在双方血条都可见时再校准", Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                roiLeft = roi.first
                roiRight = roi.second
                saveChakraRoi()
                Toast.makeText(this, "已校准查克拉位置，可到「截图」页核对框选", Toast.LENGTH_LONG).show()
                refreshAutoStatus()
            }
        }
    }

    private fun saveOverlayStyle() {
        prefs.edit()
            .putInt(FloatingTimerService.KEY_SIZE, overlaySize)
            .putInt(FloatingTimerService.KEY_COLOR, overlayColor)
            .apply()
        FloatingTimerService.reloadStyle(this)
    }

    private fun toggleTimer() {
        if (TimerCore.mode() == TimerCore.RUNNING) {
            TimerCore.cancel()
        } else {
            TimerCore.start(byAuto = false)
        }
    }

    private fun toggleOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            overlayPermAsked = true
            Toast.makeText(this, "请先允许悬浮窗权限", Toast.LENGTH_SHORT).show()
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
            return
        }
        val intent = Intent(this, FloatingTimerService::class.java)
        if (FloatingTimerService.isRunning) {
            stopService(intent)
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        }
        refreshButtons()
    }

    private fun toggleAutoDetect() {
        if (AutoDetectService.isRunning) {
            val i = Intent(this, AutoDetectService::class.java)
            i.action = AutoDetectService.ACTION_AUTO_STOP
            startService(i)
            refreshButtons()
            return
        }
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (mpm == null) {
            Toast.makeText(this, "这台手机不支持录屏识别", Toast.LENGTH_LONG).show()
            return
        }
        try {
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_PROJECTION)
        } catch (e: Exception) {
            Toast.makeText(this, "打不开录屏授权页", Toast.LENGTH_LONG).show()
        }
    }

    private fun saveMyName() {
        myName = nameInput.text?.toString()?.trim() ?: ""
        prefs.edit().putString(AutoDetector.KEY_MY_NAME, myName).apply()
        AutoDetector.setMyName(myName)
        NameSideDetector.reset()
        Toast.makeText(
            this,
            if (myName.isEmpty()) "已清空名字，请先填写我方名字" else "已保存我方名字：$myName",
            Toast.LENGTH_SHORT
        ).show()
        refreshAutoStatus()
    }

    private fun setSensitivity(level: Int) {
        sensLevel = level
        prefs.edit().putInt(AutoDetector.KEY_SENS, level).apply()
        AutoDetector.setSensitivity(level)
        refreshButtons()
        Toast.makeText(this, "灵敏度已设为" + arrayOf("低", "中", "高")[level], Toast.LENGTH_SHORT).show()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK_IMAGE) {
            if (resultCode == RESULT_OK && data?.data != null) {
                loadScreenshot(data.data!!)
            }
            return
        }
        if (requestCode != REQ_PROJECTION) return
        if (resultCode != RESULT_OK || data == null) {
            Toast.makeText(this, "没有授权录屏，自动识别没开启", Toast.LENGTH_SHORT).show()
            refreshButtons()
            return
        }
        val i = Intent(this, AutoDetectService::class.java).apply {
            action = AutoDetectService.ACTION_AUTO_START
            putExtra(AutoDetectService.EXTRA_RESULT_CODE, resultCode)
            putExtra(AutoDetectService.EXTRA_RESULT_DATA, data)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i)
            else startService(i)
            Toast.makeText(this, "自动识别已开启，回游戏里打吧", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "启动失败：" + e.message, Toast.LENGTH_LONG).show()
        }
        // 自动识别开启后，顺便打开屏幕悬浮窗显示替身剩余时间
        if (Settings.canDrawOverlays(this) && !FloatingTimerService.isRunning) {
            val overlayIntent = Intent(this, FloatingTimerService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(overlayIntent)
                else startService(overlayIntent)
            } catch (_: Exception) {
            }
        } else if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "建议允许悬浮窗权限，才能在游戏画面上看到剩余时间", Toast.LENGTH_LONG).show()
        }
        handler.postDelayed({ refreshButtons(); refreshAutoStatus() }, 600)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    private fun refreshButtons() {
        overlayButton.text = if (FloatingTimerService.isRunning) "关闭悬浮窗" else "开启悬浮窗"
        autoButton.text =
            if (AutoDetectService.isRunning) "关闭自动识别" else "开启自动识别敌方替身"
        for (i in 0 until 3) {
            val sel = i == sensLevel
            sensButtons[i]?.apply {
                setTextColor(if (sel) Color.WHITE else C_TEXT)
                background = roundedBackground(if (sel) C_ACCENT else C_CARD, 10f)
            }
        }
        if (::sizeLabel.isInitialized) {
            sizeLabel.text = "悬浮条高度：${overlaySize}dp"
        }
        if (::sizeSeek.isInitialized) {
            if (sizeSeek.progress != overlaySize - FloatingTimerService.MIN_SIZE) {
                sizeSeek.progress = overlaySize - FloatingTimerService.MIN_SIZE
            }
        }
        for ((btn, c) in colorButtons) {
            val sel = c == overlayColor
            val d = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(c)
                if (sel) setStroke(dp(3), 0xFFFFFFFF.toInt()) else setStroke(dp(1), 0x55FFFFFF)
            }
            btn.background = d
        }
        refreshTabs()
    }

    private fun refreshAutoStatus() {
        if (!AutoDetectService.isRunning) {
            autoStatus.text = "自动识别未开启（点上方按钮开启录屏识别）"
            return
        }
        val err = AutoDetector.lastError
        val sens = arrayOf("低", "中", "高")[sensLevel]
        if (::sideStatus.isInitialized) {
            val side = if (manualSide >= 0) manualSide else AutoDetector.lastMySide
            sideStatus.text = when {
                manualSide == EnemyDetector.SIDE_RIGHT ->
                    "我方方位：手动指定在右 → 敌方在左（正在监测左侧查克拉）"
                manualSide == EnemyDetector.SIDE_LEFT ->
                    "我方方位：手动指定在左 → 敌方在右（正在监测右侧查克拉）"
                myName.isEmpty() ->
                    "我方方位：请先输入我方游戏名字并保存，或点上方手动选边"
                side < 0 ->
                    "我方方位：等待 OCR 识别名字「$myName」（已识别 ${AutoDetector.lastOcrRuns} 次，可手动选边）"
                side == EnemyDetector.SIDE_RIGHT ->
                    "我方方位：名字「$myName」在右 → 我方在右，敌方在左"
                else ->
                    "我方方位：名字「$myName」在左 → 我方在左，敌方在右"
            }
        }
        autoStatus.text = String.format(
            Locale.US,
            "自动识别中·灵敏度%s | 帧数 %d | 采集 %dx%d\n" +
                "OCR 左：%s | 右：%s\n" +
                "查克拉 左%d 右%d | 敌方信号分 %d %s | 白雾 %.1f%%%s",
            sens,
            AutoDetector.frameCount,
            AutoDetector.captureW,
            AutoDetector.captureH,
            AutoDetector.lastOcrLeft.ifEmpty { "-" },
            AutoDetector.lastOcrRight.ifEmpty { "-" },
            AutoDetector.lastChakraL,
            AutoDetector.lastChakraR,
            AutoDetector.lastEnemyScore,
            AutoDetector.lastEnemyReason,
            AutoDetector.lastWhite * 100f,
            if (err != null) " | 错误 $err" else ""
        )
    }

    override fun onTimerChanged() {
        if (!::timeText.isInitialized || !::statusText.isInitialized || !::startButton.isInitialized) return
        when (TimerCore.mode()) {
            TimerCore.RUNNING -> {
                val left = TimerCore.remainMs()
                timeText.text = String.format(Locale.US, "%.1f", left / 1000.0)
                timeText.setTextColor(if (TimerCore.lastStartByAuto) C_ACCENT else C_TEXT)
                statusText.text =
                    if (TimerCore.lastStartByAuto) "敌方已使用替身，自动倒计时中" else "替身冷却中"
                startButton.text = "停止"
            }
            TimerCore.DONE -> {
                timeText.text = String.format(Locale.US, "%.1f", 0.0)
                timeText.setTextColor(C_GOOD)
                statusText.text = "替身已冷却完毕"
                startButton.text = "开始"
            }
            else -> {
                timeText.text = String.format(Locale.US, "%.0f", TimerCore.cdSeconds().toDouble())
                timeText.setTextColor(C_ACCENT)
                statusText.text = if (TimerCore.lastStartByAuto) "已复位" else "替身可用"
                startButton.text = "开始"
            }
        }
    }

    private fun roundedBackground(color: Int, radiusDp: Float): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radiusDp * resources.displayMetrics.density
        }

    private fun dp(v: Int): Int =
        (v * resources.displayMetrics.density + 0.5f).toInt()

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        TimerCore.removeListener(this)
        super.onDestroy()
    }

    companion object {
        private const val REQ_PROJECTION = 41
        private const val REQ_PICK_IMAGE = 42
        private const val C_BG = 0xFF0B1B3A.toInt()
        private const val C_CARD = 0xFF173A6B.toInt()
        private const val C_ACCENT = 0xFF8FB8FF.toInt()
        private const val C_AUTO = 0xFF3B5BDB.toInt()
        private const val C_TEXT = 0xFFFFFFFF.toInt()
        private const val C_MUTED = 0xFFB8CCFF.toInt()
        private const val C_GOOD = 0xFF8FB8FF.toInt()
        private const val C_FOAM = 0xFFB8CCFF.toInt()
    }
}
