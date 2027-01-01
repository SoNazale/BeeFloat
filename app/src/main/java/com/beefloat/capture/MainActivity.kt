package com.beefloat.capture

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.BlurMaskFilter
import android.text.util.Linkify
import android.view.ViewGroup
import android.widget.FrameLayout
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * BeeFloat 设置页（miuix / HyperOS 风格：浅色底 + 白色大圆角卡片 + 悬浮毛玻璃导航栏）：
 * 首页：权限 / 服务状态与悬浮球启停
 * 设置：悬浮球显示方式、检查更新
 * 帮助：使用步骤与常见问题
 */
class MainActivity : Activity() {

    private lateinit var statusRows: LinearLayout
    private lateinit var updateButton: Button
    private lateinit var reattachButton: Button
    private lateinit var halfButton: Button
    private lateinit var fullButton: Button
    private lateinit var homePage: View
    private lateinit var settingsPage: View
    private lateinit var helpPage: View
    private lateinit var navItems: Array<LinearLayout>
    private lateinit var navIcons: Array<NavIconView>
    private lateinit var navLabels: Array<TextView>
    private var pendingContinue = false

    /** 底部导航图标：纯 Canvas 绘制，无外部资源依赖 */
    private inner class NavIconView(context: Context, private val kind: Int) : View(context) {
        var active = false
            set(value) {
                field = value
                invalidate()
            }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f * resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val tint = if (active) Color.rgb(52, 130, 255) else Color.rgb(156, 156, 160)
            strokePaint.color = tint
            fillPaint.color = tint
            val cx = width / 2f
            val cy = height / 2f
            val r = minOf(width, height) * 0.34f
            when (kind) {
                0 -> { // 首页：小房子
                    val path = Path().apply {
                        moveTo(cx - r, cy)
                        lineTo(cx, cy - r)
                        lineTo(cx + r, cy)
                        lineTo(cx + r * 0.78f, cy + r * 0.85f)
                        lineTo(cx - r * 0.78f, cy + r * 0.85f)
                        close()
                    }
                    canvas.drawPath(path, strokePaint)
                    canvas.drawRect(
                        cx - r * 0.22f, cy + r * 0.22f,
                        cx + r * 0.22f, cy + r * 0.85f, strokePaint
                    )
                }
                1 -> { // 设置：三条滑杆
                    val ys = floatArrayOf(cy - r * 0.55f, cy, cy + r * 0.55f)
                    val knobs = floatArrayOf(cx - r * 0.35f, cx + r * 0.45f, cx - r * 0.1f)
                    for (i in 0..2) {
                        canvas.drawLine(cx - r, ys[i], cx + r, ys[i], strokePaint)
                        canvas.drawCircle(knobs[i], ys[i], r * 0.18f, fillPaint)
                    }
                }
                else -> { // 帮助：问号圆
                    canvas.drawCircle(cx, cy, r, strokePaint)
                    fillPaint.textSize = r * 1.55f
                    fillPaint.textAlign = Paint.Align.CENTER
                    val fm = fillPaint.fontMetrics
                    canvas.drawText("?", cx, cy - (fm.ascent + fm.descent) / 2f, fillPaint)
                }
            }
        }
    }

    private fun d(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun card(color: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusDp * resources.displayMetrics.density
    }

    private fun pill(
        bgColor: Int, textColor: Int, label: String,
        size: Float = 15f, padV: Int = 13
    ): Button = Button(this).apply {
        text = label
        textSize = size
        isAllCaps = false
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(textColor)
        background = card(bgColor, 26)
        setPadding(d(6), d(padV), d(6), d(padV))
        stateListAnimator = null
        setOnTouchListener { v, e ->
            v.alpha = if (e.actionMasked == MotionEvent.ACTION_DOWN) 0.82f else 1f
            false
        }
    }

    /** 统一选择条：灰底圆角容器 + 若干选项，全部设置卡片共用同一规格 */
    private fun segmentBar(vararg btns: Button): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = card(colorBtn2, 18)
        setPadding(d(3), d(3), d(3), d(3))
        btns.forEach { addView(it) }
    }

    /** 选项选中态：选中=卡片色底+主题色字，未选=透明底+灰字 */
    private fun segmentSelect(btn: Button, selected: Boolean) {
        btn.background = card(if (selected) colorCard else Color.TRANSPARENT, 16)
        btn.setTextColor(if (selected) colorAccent else colorMuted)
    }

    /** 全宽操作按钮：与选择条同圆角同高度，主操作用主题色淡底 */
    private fun actionButton(label: String): Button = Button(this).apply {
        text = label
        textSize = 12.5f
        isAllCaps = false
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(colorAccent)
        background = card(colorAccentBg, 16)
        setPadding(d(6), d(11), d(6), d(11))
        stateListAnimator = null
        minWidth = 0
        minimumWidth = 0
        setOnTouchListener { v, e ->
            v.alpha = if (e.actionMasked == MotionEvent.ACTION_DOWN) 0.82f else 1f
            false
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
    }

    private fun updateDisplayModeButtons() {
        val half = FloatingOverlay.isHalfHidden(this)
        segmentSelect(halfButton, half)
        segmentSelect(fullButton, !half)
    }

    /** 选中项高亮胶囊背景（参考 InstallerX 等底部导航：选中项包在圆角胶囊里） */
    private fun tabHighlight(color: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = d(22).toFloat()
    }

    private fun selectTab(index: Int) {
        homePage.visibility = if (index == 0) View.VISIBLE else View.GONE
        settingsPage.visibility = if (index == 1) View.VISIBLE else View.GONE
        helpPage.visibility = if (index == 2) View.VISIBLE else View.GONE
        for (i in navItems.indices) {
            val on = i == index
            val pill = navItems[i].tag as LinearLayout
            pill.background = if (on) tabHighlight(colorAccentBg) else null
            navIcons[i].active = on
            navLabels[i].setTextColor(if (on) colorAccent else colorMuted)
            navLabels[i].setTypeface(navLabels[i].typeface, if (on) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    // 深色模式跟随系统（UI_MODE_NIGHT），全 app 调色板集中在这里
    private var isDark = false
    private var colorBg = 0
    private var colorCard = 0
    private var colorText = 0
    private var colorMuted = 0
    private var colorAccent = 0
    private var colorAccentBg = 0
    private var colorBtn2 = 0
    private var colorRowBg = 0
    private var colorRowText = 0

    override fun onResume() {
        super.onResume()
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        // 需求1：更新/进程重启后自动恢复悬浮球——仅当上次退出前服务在运行，
        // 且可以"静默"启动（Shizuku 已授权 + 通知权限已授予，不需要弹任何系统对话框）才自动拉起
        val canSilentStart = isBeeCountInstalled() &&
            ShizukuCapture.isAuthorized() &&
            (Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED)
        if (prefs.getBoolean(KEY_WAS_RUNNING, false)
            && canSilentStart
            && !CaptureService.isRunning
        ) {
            startFlow(autoStart = true)
        }
        // 守护进程 monkey 兜底唤起会把主界面带到前台：检测到刚被守护唤起时，
        // 等悬浮球恢复后自动退回后台，回到之前的应用
        if (ShizukuCapture.isAuthorized()) {
            Thread {
                val out = ShizukuCapture.execShell(
                    arrayOf("sh", "-c", "cat ${GUARD_WAKE_FILE} 2>/dev/null; rm -f ${GUARD_WAKE_FILE}"),
                    timeoutMs = 2000
                )
                val ts = out?.trim()?.toLongOrNull() ?: 0L
                if (ts > 0 && System.currentTimeMillis() / 1000 - ts < 30) {
                    // 服务已在 onResume 流程里启动，稍等片刻让悬浮球先显示，再关闭界面
                    Handler(Looper.getMainLooper()).postDelayed({
                        if (!isFinishing) finish()
                    }, 700)
                }
            }.start()
        }
        // 手动流程：从悬浮窗授权页返回后继续
        if (pendingContinue) {
            pendingContinue = false
            continueAfterOverlayPermission()
        }
        refreshStatus()
    }

    override fun onStop() {
        super.onStop()
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        // 记录离开界面时的服务运行状态，供下次启动（含更新后）自动恢复
        prefs.edit().putBoolean(KEY_WAS_RUNNING, CaptureService.isRunning).apply()
        // 需求2：隐藏后台——离开界面时把任务从最近列表移除，避免用户误清后台
        if (prefs.getBoolean(KEY_EXCLUDE_RECENTS, false)) {
            finishAndRemoveTask()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 沉浸式状态栏：内容延伸到状态栏下，透明底色；图标颜色随深浅色主题切换
        // 深色模式支持自定义：跟随系统 / 浅色 / 深色（存于偏好，设置页可改，改后 recreate 生效）
        isDark = FloatingOverlay.resolveDarkTheme(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
        }

        if (isDark) {
            colorBg = Color.rgb(15, 15, 18)
            colorCard = Color.rgb(28, 28, 32)
            colorText = Color.rgb(240, 240, 242)
            colorMuted = Color.rgb(140, 140, 148)
            colorAccent = Color.rgb(76, 146, 255)
            colorAccentBg = Color.rgb(26, 42, 72)
            colorBtn2 = Color.rgb(40, 40, 46)
            colorRowBg = Color.rgb(38, 38, 44)
            colorRowText = Color.rgb(232, 232, 236)
        } else {
            colorBg = Color.rgb(242, 243, 245)
            colorCard = Color.WHITE
            colorText = Color.rgb(13, 13, 13)
            colorMuted = Color.rgb(156, 156, 160)
            colorAccent = Color.rgb(52, 130, 255)
            colorAccentBg = Color.rgb(232, 240, 254)
            colorBtn2 = Color.rgb(237, 237, 240)
            colorRowBg = Color.rgb(242, 242, 242)
            colorRowText = Color.rgb(26, 26, 26)
        }

        // root 用 FrameLayout：pager 铺满全屏，floatHost 作为悬浮导航栏叠层盖在上面。
        // 不能用垂直 LinearLayout + weight：MATCH_PARENT 的 floatHost 会先把剩余高度吃光，
        // 导致 pager（weight=1）高度为 0、三个页面全部不可见。
        val root = FrameLayout(this).apply {
            setBackgroundColor(colorBg)
        }
        val pager = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        fun newPage(): Pair<ScrollView, LinearLayout> {
            val scroll = ScrollView(this).apply {
                setBackgroundColor(colorBg)
                isFillViewport = true
            }
            val content = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(d(20), d(20), d(20), d(16))
            }
            // 适配系统导航栏 + 悬浮底部导航卡：顶部避开状态栏，底部预留
            // 导航卡自身高度（约 74dp，含 bottomMargin 20dp）+ 系统导航栏 inset，
            // 否则手势条 / 三键导航下最后一行卡片会被导航卡遮住
            ViewCompat.setOnApplyWindowInsetsListener(scroll) { _, insets ->
                val top = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
                val bottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
                content.setPadding(d(20), d(20) + top, d(20), d(74) + bottom)
                insets
            }
            scroll.addView(content)
            pager.addView(scroll)
            return scroll to content
        }

        fun row(marginBottomDp: Int): LinearLayout.LayoutParams =
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = d(marginBottomDp) }

        fun sectionTitle(text: String): TextView = TextView(this).apply {
            this.text = text
            textSize = 25f
            setTextColor(colorText)
            setTypeface(typeface, Typeface.BOLD)
        }

        fun sectionSubtitle(text: String): TextView = TextView(this).apply {
            this.text = text
            textSize = 12.5f
            setTextColor(colorMuted)
            setPadding(0, d(3), 0, d(14))
        }

        // ---------- 首页 ----------
        val (homeScroll, homeContent) = newPage()
        homePage = homeScroll

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerRow.addView(sectionTitle("BeeFloat"))
        val versionChip = TextView(this).apply {
            text = "v${UpdateManager.currentVersion(this@MainActivity)}"
            textSize = 12f
            setTextColor(colorAccent)
            setTypeface(typeface, Typeface.BOLD)
            background = card(colorAccentBg, 18)
            setPadding(d(12), d(5), d(12), d(5))
        }
        headerRow.addView(versionChip, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = d(10) })
        homeContent.addView(headerRow)
        homeContent.addView(sectionSubtitle("蜜蜂悬浮记账助手 · 点「记」抓屏直发蜜蜂记账"))

        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card(colorCard, 22)
            setPadding(d(18), d(14), d(18), d(14))
        }
        val statusTitle = TextView(this).apply {
            text = "运行状态"
            textSize = 14f
            setTextColor(colorText)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, d(4))
        }
        statusRows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        statusCard.addView(statusTitle)
        statusCard.addView(statusRows)
        homeContent.addView(statusCard, row(14))

        val startButton = pill(colorAccent, Color.WHITE, "开启悬浮球（授权并启动）")
        val shizukuButton = pill(colorBtn2, colorText, "Shizuku 授权", 13.5f, 11)
        reattachButton = pill(colorBtn2, colorText, "重新显示悬浮球", 13.5f, 11)
        val stopButton = pill(colorBtn2, colorText, "停止悬浮球服务", 13.5f, 11)

        homeContent.addView(startButton, row(10))
        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        actionRow.addView(shizukuButton, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        actionRow.addView(reattachButton, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
        ).apply { marginStart = d(10) })
        homeContent.addView(actionRow, row(10))
        homeContent.addView(stopButton)

        // ---------- 设置 ----------
        val (settingsScroll, settingsContent) = newPage()
        settingsPage = settingsScroll
        // ---------- 设置（单屏布局，不滚动） ----------
        // 紧凑网格：两列卡片 + 缩小间距，所有设置项排进一屏
        settingsContent.addView(TextView(this).apply {
            text = "设置"
            textSize = 20f
            setTextColor(colorText)
            setTypeface(typeface, Typeface.BOLD)
        })
        settingsContent.addView(TextView(this).apply {
            text = "悬浮球 · 外观 · 应用行为"
            textSize = 10.5f
            setTextColor(colorMuted)
            setPadding(0, d(2), 0, d(10))
        })

        fun compactCard(): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card(colorCard, 18)
            setPadding(d(14), d(12), d(14), d(12))
        }

        fun cardTitle(text: String): TextView = TextView(this).apply {
            this.text = text
            textSize = 13f
            setTextColor(colorText)
            setTypeface(typeface, Typeface.BOLD)
        }

        fun cardHint(text: String): TextView = TextView(this).apply {
            this.text = text
            textSize = 10.5f
            setTextColor(colorMuted)
            setLineSpacing(d(2).toFloat(), 1f)
            setPadding(0, d(3), 0, 0)
        }

        // 两列等高行：左右卡片各占一半，高度取较高者
        fun gridRow(left: View, right: View): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = d(10) }
            addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
            addView(right, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                marginStart = d(10)
            })
        }

        fun segmentButton(label: String): Button = Button(this).apply {
            text = label
            textSize = 11f
            isAllCaps = false
            isSingleLine = true
            setTypeface(typeface, Typeface.BOLD)
            background = card(Color.TRANSPARENT, 16)
            setPadding(d(4), d(8), d(4), d(8))
            stateListAnimator = null
            // 去掉 Material 按钮默认 88dp 最小宽度，避免三选项被挤换行
            minWidth = 0
            minimumWidth = 0
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        // 控件容器：占卡片剩余高度并沉底，保证同行两张卡的控件水平对齐
        fun bottomControl(): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM
        }

        // ---------- 悬浮球显示方式 | 深色模式 ----------
        val displayCard = compactCard()
        displayCard.addView(cardTitle("悬浮球显示方式"))
        displayCard.addView(cardHint("松开自动吸附边缘，可随时拖动"))
        halfButton = segmentButton("半显贴边")
        fullButton = segmentButton("全显贴边")
        val segment = segmentBar(halfButton, fullButton)
        // 选项条沉底，两卡选项框等高且底边对齐
        val displayControl = bottomControl()
        displayControl.addView(segment, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        displayCard.addView(displayControl, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ).apply { topMargin = d(8) })

        val themeCard = compactCard()
        themeCard.addView(cardTitle("深色模式"))
        val currentTheme = FloatingOverlay.getAppTheme(this)
        val themeSegment = segmentBar(
            *listOf(
                FloatingOverlay.THEME_LIGHT to "浅色",
                FloatingOverlay.THEME_DARK to "深色"
            ).map { (mode, label) ->
                segmentButton(label).apply {
                    segmentSelect(this, currentTheme == mode)
                    setOnClickListener {
                        if (FloatingOverlay.getAppTheme(this@MainActivity) == mode) return@setOnClickListener
                        CaptureService.setAppTheme(this@MainActivity, mode)
                        recreate()
                    }
                }
            }.toTypedArray()
        )
        val themeControl = bottomControl()
        themeControl.addView(themeSegment, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        themeCard.addView(themeControl, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ).apply { topMargin = d(8) })
        settingsContent.addView(gridRow(displayCard, themeCard))

        // ---------- 悬浮球大小 ----------
        val sizeCard = compactCard()
        val sizeTitleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        sizeTitleRow.addView(cardTitle("悬浮球大小"),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val sizeValue = TextView(this).apply {
            text = "${FloatingOverlay.getBallSizeDp(this@MainActivity)} dp"
            textSize = 12f
            setTextColor(colorAccent)
            setTypeface(typeface, Typeface.BOLD)
        }
        sizeTitleRow.addView(sizeValue)
        sizeCard.addView(sizeTitleRow)
        val sizeControl = bottomControl()
        val sizeSeek = SeekBar(this).apply {
            max = FloatingOverlay.MAX_BALL_SIZE_DP - FloatingOverlay.MIN_BALL_SIZE_DP
            progress = FloatingOverlay.getBallSizeDp(this@MainActivity) - FloatingOverlay.MIN_BALL_SIZE_DP
        }
        sizeSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                sizeValue.text = "${progress + FloatingOverlay.MIN_BALL_SIZE_DP} dp"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {
                val dpv = (sb?.progress ?: 0) + FloatingOverlay.MIN_BALL_SIZE_DP
                CaptureService.setOverlayBallSize(this@MainActivity, dpv)
            }
        })
        sizeControl.addView(sizeSeek, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        sizeCard.addView(sizeControl, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ).apply { topMargin = d(8) })

        val hideBgCard = compactCard()
        hideBgCard.addView(cardTitle("隐藏后台"))
        hideBgCard.addView(cardHint("不在最近任务列表显示，避免被误清；注意：隐藏后无法加锁，一键清理会杀掉悬浮球"))
        val hideBgOffButton = segmentButton("关")
        val hideBgOnButton = segmentButton("开")
        val hideBgControl = bottomControl()
        hideBgControl.addView(segmentBar(hideBgOffButton, hideBgOnButton), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        hideBgCard.addView(hideBgControl, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ).apply { topMargin = d(8) })
        val hideBgPref = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        fun updateHideBgSwitch() {
            val on = hideBgPref.getBoolean(KEY_EXCLUDE_RECENTS, false)
            segmentSelect(hideBgOffButton, !on)
            segmentSelect(hideBgOnButton, on)
        }
        updateHideBgSwitch()
        hideBgOffButton.setOnClickListener {
            if (!hideBgPref.getBoolean(KEY_EXCLUDE_RECENTS, false)) return@setOnClickListener
            hideBgPref.edit().putBoolean(KEY_EXCLUDE_RECENTS, false).apply()
            updateHideBgSwitch()
            Toast.makeText(this, "已关闭隐藏后台", Toast.LENGTH_SHORT).show()
        }
        hideBgOnButton.setOnClickListener {
            if (hideBgPref.getBoolean(KEY_EXCLUDE_RECENTS, false)) return@setOnClickListener
            hideBgPref.edit().putBoolean(KEY_EXCLUDE_RECENTS, true).apply()
            updateHideBgSwitch()
            Toast.makeText(
                this,
                "已开启隐藏后台，返回桌面后任务将从最近列表移除",
                Toast.LENGTH_SHORT
            ).show()
        }

        // ---------- 记账方式 ----------
        val shareModeCard = compactCard()
        shareModeCard.addView(cardTitle("记账方式"))
        shareModeCard.addView(cardHint("弹出确认：停留页面确认入账；后台自动：弹出后自动返回原应用，延时可在下方单独设置"))
        val shareModePref = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val popModeButton = segmentButton("弹出确认")
        val autoModeButton = segmentButton("后台自动")
        val shareModeControl = bottomControl()
        fun updateShareModeSwitch() {
            val auto = shareModePref.getBoolean(KEY_AUTO_RETURN, false)
            segmentSelect(popModeButton, !auto)
            segmentSelect(autoModeButton, auto)
        }
        updateShareModeSwitch()
        popModeButton.setOnClickListener {
            if (!shareModePref.getBoolean(KEY_AUTO_RETURN, false)) return@setOnClickListener
            shareModePref.edit().putBoolean(KEY_AUTO_RETURN, false).apply()
            updateShareModeSwitch()
            Toast.makeText(this, "已切换为弹出确认记账", Toast.LENGTH_SHORT).show()
        }
        autoModeButton.setOnClickListener {
            if (shareModePref.getBoolean(KEY_AUTO_RETURN, false)) return@setOnClickListener
            shareModePref.edit().putBoolean(KEY_AUTO_RETURN, true).apply()
            updateShareModeSwitch()
            Toast.makeText(this, "已切换为后台自动记账（需 Shizuku）", Toast.LENGTH_SHORT).show()
        }
        shareModeControl.addView(segmentBar(popModeButton, autoModeButton), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        shareModeCard.addView(shareModeControl, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ).apply { topMargin = d(8) })

        // ---------- 自动返回延时（全宽独立卡片：预设档位 + ±0.1 秒微调） ----------
        val delayCard = compactCard()
        val delayTitleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        delayTitleRow.addView(cardTitle("自动返回延时"),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val delayLabel = TextView(this).apply {
            textSize = 13f
            setTextColor(colorAccent)
            setTypeface(typeface, Typeface.BOLD)
        }
        delayTitleRow.addView(delayLabel, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        delayCard.addView(delayTitleRow)
        var delayMs = shareModePref.getLong(KEY_AUTO_RETURN_DELAY, 2000L).coerceIn(100, 10000)
        val delayPresets = listOf(500L, 1000L, 2000L, 3000L, 5000L)
        val presetButtons = delayPresets.map { ms ->
            segmentButton(String.format(java.util.Locale.US, "%.1fs", ms / 1000f))
        }.toTypedArray()
        val delayMinus = segmentButton("−")
        val delayPlus = segmentButton("+")
        fun updateDelayUi() {
            delayLabel.text = String.format(java.util.Locale.US, "%.1fs", delayMs / 1000f)
            presetButtons.forEachIndexed { i, btn ->
                segmentSelect(btn, delayMs == delayPresets[i])
            }
        }
        updateDelayUi()
        presetButtons.forEachIndexed { i, btn ->
            btn.setOnClickListener {
                delayMs = delayPresets[i]
                shareModePref.edit().putLong(KEY_AUTO_RETURN_DELAY, delayMs).apply()
                updateDelayUi()
            }
        }
        delayMinus.setOnClickListener {
            delayMs = (delayMs - 100).coerceIn(100, 10000)
            shareModePref.edit().putLong(KEY_AUTO_RETURN_DELAY, delayMs).apply()
            updateDelayUi()
        }
        delayPlus.setOnClickListener {
            delayMs = (delayMs + 100).coerceIn(100, 10000)
            shareModePref.edit().putLong(KEY_AUTO_RETURN_DELAY, delayMs).apply()
            updateDelayUi()
        }
        // −/+ 按钮各自包一个与选择条同款同高的灰底容器，三者并排成一行
        fun stepBox(btn: Button) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = card(colorBtn2, 18)
            setPadding(d(3), d(3), d(3), d(3))
            addView(btn, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ))
        }
        val delayLine = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        delayLine.addView(stepBox(delayMinus), LinearLayout.LayoutParams(
            d(44), LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        delayLine.addView(segmentBar(*presetButtons), LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
        ).apply { marginStart = d(6); marginEnd = d(6) })
        delayLine.addView(stepBox(delayPlus), LinearLayout.LayoutParams(
            d(44), LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        val delayControl = bottomControl()
        delayControl.addView(delayLine, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        delayCard.addView(delayControl, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ).apply { topMargin = d(10) })

        val updateCard = compactCard()
        // 与左侧卡片统一结构：标题在上、说明居中、按钮沉底
        updateCard.addView(cardTitle("版本与更新"))
        updateCard.addView(cardHint(
            "蜜蜂悬浮记账助手 · v${UpdateManager.currentVersion(this@MainActivity)}\n" +
            "截图仅存本机私有目录，不上传云端；识别由本机蜜蜂记账完成。"
        ))
        updateButton = actionButton("检查更新")
        val updateControl = bottomControl()
        updateControl.addView(updateButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        updateCard.addView(updateControl, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ).apply { topMargin = d(8) })
        // 网格配对：滑杆对滑杆（记账方式 | 悬浮球大小）、开关对按钮（隐藏后台 | 版本与更新），
        // 同行两张卡的控件类型与沉底位置一致，视觉整齐
        settingsContent.addView(gridRow(shareModeCard, sizeCard))
        settingsContent.addView(delayCard, row(14))
        settingsContent.addView(gridRow(hideBgCard, updateCard))

        // ---------- 后台保活（Shizuku 守护 + 无障碍伪装名，无需手动配置） ----------
        settingsContent.addView(compactCard().apply {
            addView(cardTitle("后台保活"))
            addView(cardHint(
                "已内置 Shizuku 守护进程：悬浮球被系统清理杀掉后约 5 秒自动在后台拉起恢复，" +
                    "电池优化也已在 Shizuku 模式下自动解除（需保持 Shizuku 运行）。" +
                    "可额外开启无障碍防杀（不读取任何屏幕内容，仅尝试进入系统清理豁免名单）。"
            ))
            val a11yBtn = actionButton("无障碍防杀").apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = d(8) }
            }
            a11yBtn.setOnClickListener {
                try {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "未能打开无障碍设置", Toast.LENGTH_SHORT).show()
                }
            }
            addView(a11yBtn)
            val guardLogBtn = actionButton("守护日志").apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = d(8) }
            }
            guardLogBtn.setOnClickListener {
                if (!ShizukuCapture.isAuthorized()) {
                    Toast.makeText(this@MainActivity, "需要 Shizuku 授权才能读取守护日志", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                Thread {
                    val out = ShizukuCapture.execShell(
                        arrayOf(
                            "sh", "-c",
                            "echo \"【最近拉起方式】\"; " +
                                "tail -n 5 /data/local/tmp/beefloat_guard.log 2>/dev/null; " +
                                "echo; echo \"【拉起过程记录】\"; " +
                                "tail -n 30 /data/local/tmp/beefloat_guard_detail 2>/dev/null; " +
                                "echo; echo \"【守护进程】\"; " +
                                "if pidof ${packageName} >/dev/null 2>&1; then echo 应用进程运行中; else echo 应用进程未运行; fi; " +
                                "if [ -f /data/local/tmp/beefloat_guard.pid ]; then echo 守护进程运行中; else echo 守护进程未运行; fi"
                        ),
                        timeoutMs = 3000
                    )
                    val text = out?.trim()?.takeUnless { it.isEmpty() }
                        ?: "暂无日志：守护尚未触发过拉起，或守护未部署。\n清后台杀掉悬浮球等 5 秒后，再回来看。"
                    runOnUiThread {
                        UpdateManager.showStyledDialog(
                            this@MainActivity,
                            "守护日志",
                            text,
                            "复制", "关闭",
                            onPositive = {
                                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                cm.setPrimaryClip(android.content.ClipData.newPlainText("guard_log", text))
                                Toast.makeText(this@MainActivity, "已复制", Toast.LENGTH_SHORT).show()
                            }
                        )
                    }
                }.start()
            }
            addView(guardLogBtn)
        }, row(14))

        // ---------- 帮助 ----------
        val (helpScroll, helpContent) = newPage()
        helpPage = helpScroll
        helpContent.addView(sectionTitle("使用说明"))
        helpContent.addView(sectionSubtitle("三步开始，任意界面一键记账"))

        val helpCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card(colorCard, 22)
            setPadding(d(18), d(16), d(18), d(16))
        }
        val helpTitle = TextView(this).apply {
            text = "使用步骤"
            textSize = 14f
            setTextColor(colorText)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, d(6))
        }
        val help = TextView(this).apply {
            text = "1. 安装蜜蜂记账（支持图片分享识别）\n" +
                "2. 安装 Shizuku 并用 root 或无线调试启动，点「首页 → Shizuku 授权」允许一次\n" +
                "3. 点「开启悬浮球」，授权悬浮窗和通知后直接出球，无需系统抓屏授权\n" +
                "4. 任意界面点「记」：抓当前画面 → 私有目录 → 直发蜜蜂记账，图库零残留"
            textSize = 12.5f
            setTextColor(colorMuted)
            setLineSpacing(d(4).toFloat(), 1f)
        }
        helpCard.addView(helpTitle)
        helpCard.addView(help)
        helpContent.addView(helpCard, row(14))

        val tipCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card(colorCard, 22)
            setPadding(d(18), d(16), d(18), d(16))
        }
        val tipTitle = TextView(this).apply {
            text = "常见问题"
            textSize = 14f
            setTextColor(colorText)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, d(6))
        }
        val tips = TextView(this).apply {
            text = "· 悬浮球消失：回「首页」点「重新显示悬浮球」\n" +
                "· Android 14/15 反复弹抓屏授权：安装并授权 Shizuku\n" +
                "· 想改悬浮球露出方式：在「设置」切换半隐藏 / 全显\n" +
                "· 未授权 Shizuku 时退回系统抓屏，授权可能被系统撤销"
            textSize = 12.5f
            setTextColor(colorMuted)
            setLineSpacing(d(4).toFloat(), 1f)
        }
        tipCard.addView(tipTitle)
        tipCard.addView(tips)
        helpContent.addView(tipCard, row(14))

        // ---------- 关于与开源 ----------
        val openSrcCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card(colorCard, 22)
            setPadding(d(18), d(16), d(18), d(16))
        }
        val openSrcTitle = TextView(this).apply {
            text = "关于与开源"
            textSize = 14f
            setTextColor(colorText)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, d(6))
        }
        // 链接可点击跳转浏览器；autoLink 必须在 setText 之前开启，否则文字不会生成可点击链接
        val openSrc = TextView(this).apply {
            autoLinkMask = Linkify.WEB_URLS
            linksClickable = true
            setLinkTextColor(colorAccent)
            text = "· 开源地址：https://github.com/SoNazale/BeeFloat\n" +
                "· 问题反馈：https://github.com/SoNazale/BeeFloat/issues\n" +
                "· 开源协议：MIT License\n" +
                "· 搭配推荐：蜜蜂记账 BeeCount\n  https://github.com/TNT-Likely/BeeCount\n" +
                "· 抓屏增强：Shizuku Next（与原版 API 兼容）\n  https://github.com/rushiranpise/Shizuku-Next"
            textSize = 12.5f
            setTextColor(colorMuted)
            setLineSpacing(d(4).toFloat(), 1f)
        }
        openSrcCard.addView(openSrcTitle)
        openSrcCard.addView(openSrc)
        helpContent.addView(openSrcCard)

        root.addView(pager, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))

        // ---------- 悬浮底部导航栏 ----------
        // 用 FrameLayout 作为悬浮容器，放在 root 最上层
        val floatHost = FrameLayout(this)
        root.addView(floatHost, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))

        val navCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card(colorCard, 28)
            elevation = d(12).toFloat()
            setPadding(d(8), d(3), d(8), d(3))
        }
        val navRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val labels = arrayOf("首页", "设置", "帮助")
        navItems = Array(3) { i ->
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(d(4), d(2), d(4), d(2))
                setOnClickListener { selectTab(i) }
            }
            // 选中态胶囊：图标 + 文字包在高亮圆角胶囊里，未选中透明
            // 中文字形自带 descent 底部空隙，底部 padding 少 1dp 补偿，保证视觉上下对称
            val pill = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(d(14), d(4), d(14), d(3))
            }
            val icon = NavIconView(this, i).apply {
                layoutParams = LinearLayout.LayoutParams(d(22), d(22))
            }
            val label = TextView(this).apply {
                text = labels[i]
                textSize = 10.5f
                includeFontPadding = false
                gravity = Gravity.CENTER
                setPadding(0, d(2), 0, 0)
                // 必须显式 WRAP_CONTENT：垂直 LinearLayout 默认子控件宽度是 MATCH_PARENT，
                // 不写会导致文字撑满胶囊宽度后左对齐，与图标错位
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            pill.addView(icon)
            pill.addView(label)
            // 同理：pill 也要显式 WRAP_CONTENT，否则胶囊被撑满整个 item
            item.addView(pill, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ))
            item.tag = pill
            navRow.addView(item, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            item
        }
        navIcons = navItems.map { (it.tag as LinearLayout).getChildAt(0) as NavIconView }.toTypedArray()
        navLabels = navItems.map { (it.tag as LinearLayout).getChildAt(1) as TextView }.toTypedArray()
        navCard.addView(navRow)
        floatHost.addView(navCard, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            bottomMargin = d(20)
            leftMargin = d(32)
            rightMargin = d(32)
        })

        setContentView(root)
        selectTab(0)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val padTop = d(20) + bars.top
            homeContent.setPadding(d(20), padTop, d(20), d(16))
            // 设置页左侧多留出悬浮球宽度，避免球体压住卡片标题
            settingsContent.setPadding(d(52), padTop, d(20), d(16))
            helpContent.setPadding(d(20), padTop, d(20), d(16))
            // 悬浮导航栏随导航栏高度加一点额外底边距
            (navCard.layoutParams as FrameLayout.LayoutParams).bottomMargin = d(20) + bars.bottom
            navCard.requestLayout()
            insets
        }
        ViewCompat.requestApplyInsets(root)

        shizukuButton.setOnClickListener {
            if (!ShizukuCapture.isInstalled()) {
                Toast.makeText(this, "未检测到 Shizuku，正在打开下载页", Toast.LENGTH_LONG).show()
                startActivity(
                    Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://github.com/RikkaApps/Shizuku/releases")
                    )
                )
            } else if (ShizukuCapture.isAuthorized()) {
                Toast.makeText(this, "Shizuku 已授权，直接点「开启悬浮球」", Toast.LENGTH_LONG).show()
                refreshStatus()
            } else {
                ShizukuCapture.requestPermission(this) { granted ->
                    Toast.makeText(
                        this,
                        if (granted) "Shizuku 已授权，点「开启悬浮球」即可" else "Shizuku 授权被拒绝",
                        Toast.LENGTH_LONG
                    ).show()
                    refreshStatus()
                }
            }
        }
        startButton.setOnClickListener { startFlow() }
        stopButton.setOnClickListener {
            stopService(Intent(this, CaptureService::class.java))
            refreshStatus()
        }
        reattachButton.setOnClickListener {
            val err = CaptureService.reattachOverlay()
            if (err != null) {
                Toast.makeText(this, err, Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this, "正在重新显示悬浮球…", Toast.LENGTH_SHORT).show()
            }
            statusRows.postDelayed({ refreshStatus() }, 700)
        }
        updateButton.setOnClickListener {
            UpdateManager.checkAndPrompt(this) { label -> updateButton.text = label }
        }
        halfButton.setOnClickListener {
            CaptureService.setOverlayHalfHidden(this, true)
            updateDisplayModeButtons()
            Toast.makeText(this, "悬浮球已设为半显贴边", Toast.LENGTH_SHORT).show()
        }
        fullButton.setOnClickListener {
            CaptureService.setOverlayHalfHidden(this, false)
            updateDisplayModeButtons()
            Toast.makeText(this, "悬浮球已设为全显贴边", Toast.LENGTH_SHORT).show()
        }
        refreshStatus()
        UpdateManager.checkAndPrompt(this, silentIfUpToDate = true) { label ->
            updateButton.text = label
        }
    }

    private enum class Kind { OK, WARN, BAD, NEUTRAL }

    private fun addStatusRow(label: String, value: String, kind: Kind) {
        val color = when (kind) {
            Kind.OK -> Color.rgb(7, 193, 96)
            Kind.WARN -> Color.rgb(255, 149, 0)
            Kind.BAD -> Color.rgb(250, 81, 81)
            Kind.NEUTRAL -> Color.rgb(156, 156, 160)
        }
        // HyperOS 设置页风格：行与行之间 1dp 浅色分隔线
        if (statusRows.childCount > 0) {
            val divider = View(this).apply {
                setBackgroundColor(colorRowBg)
            }
            statusRows.addView(divider, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, d(1)
            ).apply { setMargins(0, d(2), 0, d(2)) })
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, d(6), 0, d(6))
        }
        val labelView = TextView(this).apply {
            text = label
            textSize = 15f
            setTextColor(colorRowText)
        }
        val valueView = TextView(this).apply {
            text = value
            textSize = 14f
            setTextColor(color)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.END
            maxLines = 2
        }
        row.addView(labelView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(valueView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        statusRows.addView(row)
    }

    private fun refreshStatus() {
        if (!this::statusRows.isInitialized) return
        statusRows.removeAllViews()

        val beeInstalled = isBeeCountInstalled()
        val overlay = Settings.canDrawOverlays(this)
        val notification = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

        addStatusRow(
            "蜜蜂记账",
            if (beeInstalled) "已安装" else "未安装",
            if (beeInstalled) Kind.OK else Kind.BAD
        )
        addStatusRow(
            "悬浮窗权限",
            if (overlay) "已授权" else "未授权",
            if (overlay) Kind.OK else Kind.BAD
        )
        addStatusRow(
            "通知权限",
            if (notification) "已授权" else "未授权",
            if (notification) Kind.OK else Kind.BAD
        )
        addStatusRow(
            "Shizuku",
            when {
                ShizukuCapture.isAuthorized() -> "已授权 · ${ShizukuCapture.describe()}"
                ShizukuCapture.isInstalled() -> "未授权 · ${ShizukuCapture.describe()}"
                else -> "未安装"
            },
            when {
                ShizukuCapture.isAuthorized() -> Kind.OK
                ShizukuCapture.isInstalled() -> Kind.WARN
                else -> Kind.NEUTRAL
            }
        )
        addStatusRow(
            "抓屏服务",
            if (CaptureService.isRunning) "运行中" else "未运行",
            if (CaptureService.isRunning) Kind.OK else Kind.NEUTRAL
        )
        addStatusRow("抓屏方式", CaptureService.captureMode, Kind.NEUTRAL)
        addStatusRow(
            "悬浮球显示",
            if (FloatingOverlay.isHalfHidden(this)) "半显贴边" else "全显贴边",
            Kind.NEUTRAL
        )
        addStatusRow(
            "悬浮球视图",
            if (CaptureService.overlayShown) "已显示" else "未显示",
            if (CaptureService.overlayShown) Kind.OK else Kind.NEUTRAL
        )
        CaptureService.lastError?.let { addStatusRow("最近错误", it, Kind.BAD) }
        CaptureService.lastCaptureError?.let { addStatusRow("最近抓屏错误", it, Kind.BAD) }
        if (this::halfButton.isInitialized && this::fullButton.isInitialized) updateDisplayModeButtons()
    }

    private fun isBeeCountInstalled(): Boolean = try {
        packageManager.getPackageInfo(BEE_COUNT_PACKAGE, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private fun startFlow(autoStart: Boolean = false) {
        if (!isBeeCountInstalled()) {
            Toast.makeText(this, "请先安装蜜蜂记账（GitHub 版 APK）", Toast.LENGTH_LONG).show()
            return
        }

        if (!Settings.canDrawOverlays(this)) {
            if (!autoStart) pendingContinue = true
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
            if (!autoStart) {
                Toast.makeText(this, "请允许「显示在其他应用上层」，返回后会自动继续", Toast.LENGTH_LONG).show()
            }
            return
        }

        continueAfterOverlayPermission()
    }

    private fun continueAfterOverlayPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFICATION)
            return
        }

        if (ShizukuCapture.isAuthorized()) {
            // Shizuku 已授权：无需系统抓屏授权，直接启动前台服务与悬浮球
            startForegroundService(Intent(this, CaptureService::class.java))
            statusRows.postDelayed({ refreshStatus() }, 800)
            return
        }

        requestScreenCaptureAuthorization()
    }

    private fun requestScreenCaptureAuthorization() {
        val manager = getSystemService(MediaProjectionManager::class.java)
        startActivityForResult(manager.createScreenCaptureIntent(), REQ_CAPTURE)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_CAPTURE) return

        if (resultCode == RESULT_OK && data != null) {
            val intent = Intent(this, CaptureService::class.java).apply {
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_DATA, data)
            }
            startForegroundService(intent)
            // 服务真正把悬浮球加到窗口后会自己弹成功提示，这里不提前报成功
            statusRows.postDelayed({ refreshStatus() }, 800)
        } else {
            Toast.makeText(this, "未授予抓屏权限，悬浮球无法工作", Toast.LENGTH_LONG).show()
        }
        refreshStatus()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_NOTIFICATION) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                continueAfterOverlayPermission()
            } else {
                Toast.makeText(this, "需要通知权限才能运行抓屏前台服务", Toast.LENGTH_LONG).show()
            }
        }
    }

    companion object {
        private const val BEE_COUNT_PACKAGE = "com.tntlikely.beecount"
        private const val REQ_CAPTURE = 1001
        private const val REQ_NOTIFICATION = 1002
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "data"

        /** 应用级偏好：自动恢复悬浮球、隐藏后台开关 */
        const val PREFS_NAME = "beefloat_prefs"
        /** 上次离开界面时服务是否在运行（供更新/重启后自动恢复悬浮球） */
        private const val KEY_WAS_RUNNING = "was_service_running"
        /** 隐藏后台：离开界面时把任务从最近列表移除 */
        private const val KEY_EXCLUDE_RECENTS = "exclude_from_recents"
        /** 记账方式：true=后台自动（分享后自动返回之前的应用），false=弹出确认（默认） */
        const val KEY_AUTO_RETURN = "auto_return_after_share"

        /** 自动返回延时（毫秒），设置页可调 0.1–10 秒 */
        const val KEY_AUTO_RETURN_DELAY = "auto_return_delay_ms"

        /** 守护进程 monkey 兜底唤起时写下的时间戳文件 */
        const val GUARD_WAKE_FILE = "/data/local/tmp/beefloat_guard_wake"
    }
}
