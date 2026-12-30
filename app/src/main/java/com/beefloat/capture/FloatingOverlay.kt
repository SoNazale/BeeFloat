package com.beefloat.capture

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.content.res.Configuration
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.TextView
import kotlin.math.abs

/**
 * miuix / HyperOS 风格悬浮球：44dp 白色圆边 + 浅紫蓝径向渐变 + 双眼表情。
 * 半显贴边：D 形贴边，平边紧贴屏幕边缘、半圆朝内，且按所在侧自动镜像：
 *   - 右侧贴边：左侧半圆 + 上下平行线 + 右侧垂直平边
 *   - 左侧贴边：右侧半圆 + 上下平行线 + 左侧垂直平边（镜像）
 * 全显贴边：完整圆球贴边。
 * 拖动过程显示完整圆形，松手平滑吸附到最近的左/右边缘并恢复对应朝向的 D 形。
 * 使用 Gravity.TOP or Gravity.END：x = 0 表示窗口右缘贴屏幕右边缘，x 越大越靠左。
 */
class FloatingOverlay(
    private val context: Context,
    private val onTap: () -> Unit
) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private var bubble: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var snapAnimator: ValueAnimator? = null
    private var halfHidden: Boolean = prefs.getBoolean(KEY_HALF_HIDDEN, true)
    private var darkTheme: Boolean = resolveDarkTheme(context)
    private val eyePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    val isShown: Boolean get() = bubble != null

    private fun density(): Float = context.resources.displayMetrics.density
    private fun ballSize(): Int = (ballSizeDp() * density()).toInt()
    private fun ballSizeDp(): Int = prefs.getInt(KEY_BALL_SIZE_DP, DEFAULT_BALL_SIZE_DP)
    /** 半显时多出的贴边平直宽度，使上下两条平行线长度接近半径 */
    private fun halfExtra(): Int = (4 * density()).toInt()
    /** 文字/表情距球顶的内边距，随球径等比缩放 */
    private fun topPad(): Int = (ballSize() * 0.16f).toInt()
    private fun overlayWidth(): Int = ballSize() + if (halfHidden) halfExtra() else 0

    /** 悬浮球配色：深浅主题两套 */
    private fun ballColors(highlight: Boolean): IntArray = if (darkTheme) {
        if (highlight) {
            intArrayOf(Color.rgb(122, 106, 226), Color.rgb(74, 64, 152), Color.rgb(48, 42, 96))
        } else {
            intArrayOf(Color.rgb(98, 84, 202), Color.rgb(62, 54, 132), Color.rgb(38, 33, 82))
        }
    } else {
        if (highlight) {
            intArrayOf(Color.rgb(194, 177, 255), Color.rgb(229, 223, 255), Color.WHITE)
        } else {
            intArrayOf(Color.rgb(169, 146, 255), Color.rgb(214, 206, 255), Color.rgb(247, 245, 255))
        }
    }

    /** 球体外圈描边色 */
    private fun ringColor(): Int = if (darkTheme) Color.rgb(46, 46, 56) else Color.WHITE

    /** 「记」字与瞳孔颜色 */
    private fun inkColor(): Int = if (darkTheme) Color.rgb(226, 222, 255) else Color.rgb(42, 36, 104)

    private fun ballBackground(highlight: Boolean): GradientDrawable {
        val size = ballSize()
        val ring = (2 * density()).toInt().coerceAtLeast(1)
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            gradientType = GradientDrawable.RADIAL_GRADIENT
            setColors(ballColors(highlight))
            gradientRadius = size * 0.55f
            setStroke(ring, ringColor())
        }
    }

    /** 拖拽中的圆形背景：在半显加宽的窗口内居中画一个直径 = 球径的圆，避免被拉伸成椭圆 */
    private fun circleBackground(highlight: Boolean): Drawable {
        val size = ballSize()
        val ring = (2 * density()).toInt().coerceAtLeast(1)
        val colors = ballColors(highlight)
        return object : Drawable() {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

            override fun draw(canvas: Canvas) {
                val b = bounds
                val cx = b.exactCenterX()
                val cy = b.exactCenterY()
                val r = size / 2f
                paint.shader = null
                paint.color = ringColor()
                canvas.drawCircle(cx, cy, r, paint)
                paint.shader = RadialGradient(cx, cy, size * 0.55f, colors, null, Shader.TileMode.CLAMP)
                canvas.drawCircle(cx, cy, r - ring, paint)
                paint.shader = null
            }

            override fun setAlpha(alpha: Int) { paint.alpha = alpha }
            override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { paint.colorFilter = colorFilter }
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }
    }

    /**
     * 半显 D 形：半圆 + 上下平行线 + 垂直平边贴屏幕边缘。
     * @param mirror false = 平边在右（贴屏幕右缘）；true = 平边在左（贴屏幕左缘，镜像）
     */
    private fun halfBackground(highlight: Boolean, mirror: Boolean): Drawable {
        val size = ballSize()
        val width = size + halfExtra()
        val ring = (2 * density()).toInt().coerceAtLeast(1)
        val colors = ballColors(highlight)
        return object : Drawable() {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

            /** D 形路径：mirror=false 时平边在 right，半圆在左；mirror=true 时平边在 left，半圆在右 */
            private fun dPath(left: Float, top: Float, right: Float, bottom: Float): Path {
                val r = (bottom - top) / 2f
                return Path().apply {
                    if (!mirror) {
                        val cx = left + r
                        moveTo(cx, top)
                        lineTo(right, top)
                        lineTo(right, bottom)
                        lineTo(cx, bottom)
                        arcTo(left, top, left + (bottom - top), bottom, 90f, 180f, false)
                    } else {
                        val cx = right - r
                        moveTo(cx, top)
                        lineTo(left, top)
                        lineTo(left, bottom)
                        lineTo(cx, bottom)
                        arcTo(right - (bottom - top), top, right, bottom, 90f, -180f, false)
                    }
                    close()
                }
            }

            override fun draw(canvas: Canvas) {
                val b = bounds
                paint.shader = null
                paint.color = ringColor()
                canvas.drawPath(dPath(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat()), paint)
                val cx = if (mirror) b.right - size / 2f else b.left + size / 2f
                val cy = b.exactCenterY()
                paint.shader = RadialGradient(cx, cy, size * 0.55f, colors, null, Shader.TileMode.CLAMP)
                canvas.drawPath(
                    dPath(
                        b.left + ring.toFloat(),
                        b.top + ring.toFloat(),
                        b.right - ring.toFloat(),
                        b.bottom - ring.toFloat()
                    ),
                    paint
                )
                paint.shader = null
            }

            override fun setAlpha(alpha: Int) { paint.alpha = alpha }
            override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { paint.colorFilter = colorFilter }
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }.apply { setBounds(0, 0, width, size) }
    }

    /** 贴边位置：rightX = 0（垂直平边贴右边缘）；leftX = 屏宽 - 窗口宽（贴左边缘） */
    private fun edgePositions(width: Int): Triple<Int, Int, Int> {
        val screenWidth = screenBounds().first
        val rightX = 0
        val leftX = (screenWidth - width).coerceAtLeast(0)
        return Triple(rightX, leftX, (rightX + leftX) / 2)
    }

    private fun savePos(x: Int, y: Int) {
        prefs.edit()
            .putBoolean(KEY_HAS_POS, true)
            .putInt(KEY_POS_X, x)
            .putInt(KEY_POS_Y, y)
            .apply()
    }

    /** 切换半显 / 全显：重建 D 形（按落点侧自动镜像）或圆形背景并平滑归位，记住选择 */
    fun setHalfHidden(enabled: Boolean) {
        if (halfHidden == enabled) return
        halfHidden = enabled
        prefs.edit().putBoolean(KEY_HALF_HIDDEN, enabled).apply()
        val view = bubble ?: return
        val lp = layoutParams ?: return
        val size = ballSize()
        val extra = halfExtra()
        val width = size + if (halfHidden) extra else 0
        val (rightX, leftX, midX) = edgePositions(width)
        val targetX = if (lp.x < midX) rightX else leftX
        val finalY = lp.y.coerceIn(0, (screenBounds().second - size).coerceAtLeast(0))
        lp.width = width
        lp.height = size
        lp.x = targetX
        lp.y = finalY
        applyVisual(view, lp, pressed = false, halfExtra = extra)
        runCatching { windowManager.updateViewLayout(view, lp) }
        snapAnimator?.cancel()
        savePos(targetX, finalY)
    }

    /** 按当前模式 + 所在侧刷新背景与内边距（文字/眼睛居中于球心）
     *  @param sideX 判定朝向用的 x 坐标，默认取 lp.x；吸附动画开始前可传目标 x */
    private fun applyVisual(view: TextView, lp: WindowManager.LayoutParams, pressed: Boolean, halfExtra: Int, sideX: Int = lp.x) {
        val (_, _, midX) = edgePositions(lp.width)
        if (!halfHidden || lp.width <= ballSize()) {
            // 全显或窗口未加宽：完整圆球
            view.background = if (halfHidden) circleBackground(pressed) else ballBackground(pressed)
            view.setPadding(0, topPad(), 0, 0)
        } else {
            val flatRight = sideX < midX
            view.background = halfBackground(pressed, mirror = !flatRight)
            view.setPadding(
                if (flatRight) 0 else halfExtra,
                topPad(),
                if (flatRight) halfExtra else 0,
                0
            )
        }
        view.invalidate()
    }

    /** @return 是否成功把悬浮球加到窗口；失败时返回 false 供上层记录错误并重试 */
    fun show(): Boolean {
        if (bubble != null) return true

        val density = density()
        val size = ballSize()
        val extra = halfExtra()
        val width = size + if (halfHidden) extra else 0

        val view = object : TextView(context) {
            override fun onDraw(canvas: Canvas) {
                val w = width.toFloat()
                val h = height.toFloat()
                // 球心 x：左内边距与右内边距相互抵消平边占位，得到半圆/圆的圆心
                val centerX = (w - paddingRight + paddingLeft) / 2f
                val eyeR = h * 0.06f
                val eyeGap = h * 0.09f
                val eyeY = h * 0.25f
                val ink = inkColor()
                for (side in intArrayOf(-1, 1)) {
                    val ex = centerX + side * eyeGap
                    eyePaint.color = Color.WHITE
                    canvas.drawOval(
                        ex - eyeR, eyeY - eyeR * 1.15f,
                        ex + eyeR, eyeY + eyeR * 1.15f,
                        eyePaint
                    )
                    eyePaint.color = ink
                    canvas.drawCircle(ex, eyeY + eyeR * 0.12f, eyeR * 0.42f, eyePaint)
                }
                super.onDraw(canvas)
            }
        }.apply {
            text = "记"
            // 文字随球径等比缩放（44dp 时 ≈ 15.8sp）
            textSize = ballSizeDp() * 0.36f
            setTextColor(inkColor())
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        }

        val bounds = screenBounds()
        val (rightX, leftX, midX) = edgePositions(width)
        val params = WindowManager.LayoutParams(
            width,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            // END 重力：x = 0 表示窗口右缘贴屏幕右边缘，x 越大越靠左
            gravity = Gravity.TOP or Gravity.END
            x = if (prefs.getBoolean(KEY_HAS_POS, false)) {
                prefs.getInt(KEY_POS_X, rightX)
            } else {
                rightX
            }
            y = if (prefs.getBoolean(KEY_HAS_POS, false)) {
                prefs.getInt(KEY_POS_Y, bounds.second / 3)
            } else {
                (bounds.second / 3).coerceAtLeast(0)
            }
            clamp(this)
            // 若上次存的是未吸边的中间位置，恢复时归位到最近边缘
            if (x != rightX && x != leftX) {
                x = if (x < midX) rightX else leftX
            }
        }

        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragged = false
        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = params.x
                    startY = params.y
                    dragged = false
                    applyVisual(view, params, pressed = true, halfExtra = extra)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragged && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragged = true
                        // 拖拽开始：切圆形 + 文字回正中
                        view.background = circleBackground(true)
                        view.setPadding(0, topPad(), 0, 0)
                        view.invalidate()
                    }
                    if (dragged) {
                        // Gravity.END 下 x 是距右边缘的距离：手指右移 dx>0 时 x 应减小
                        params.x = startX - dx.toInt()
                        params.y = startY + dy.toInt()
                        clamp(params)
                        windowManager.updateViewLayout(view, params)
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!dragged) {
                        applyVisual(view, params, pressed = false, halfExtra = extra)
                        onTap()
                    } else {
                        clamp(params)
                        val (snapRight, snapLeft, snapMid) = edgePositions(params.width)
                        val targetX = if (params.x < snapMid) snapRight else snapLeft
                        val fromX = params.x
                        val finalY = params.y
                        // 松手立即恢复目标侧朝向的 D 形（左贴边镜像）
                        applyVisual(view, params, pressed = false, halfExtra = extra, sideX = targetX)
                        if (fromX != targetX) {
                            val anim = ValueAnimator.ofInt(fromX, targetX)
                            anim.duration = 200
                            anim.addUpdateListener { a ->
                                if (bubble != null) {
                                    params.x = a.animatedValue as Int
                                    params.y = finalY
                                    runCatching { windowManager.updateViewLayout(view, params) }
                                }
                            }
                            anim.start()
                            snapAnimator = anim
                        }
                        savePos(targetX, finalY)
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    applyVisual(view, params, pressed = false, halfExtra = extra)
                    true
                }

                else -> false
            }
        }

        applyVisual(view, params, pressed = false, halfExtra = extra)

        return try {
            windowManager.addView(view, params)
            bubble = view
            layoutParams = params
            true
        } catch (e: Exception) {
            lastAddError = "${e.javaClass.simpleName}: ${e.message}"
            false
        }
    }

    /** 悬浮球大小变化后实时刷新：按新球径重算窗口尺寸，保持所在侧贴边与 y 位置 */
    fun refreshSize() {
        val view = bubble ?: return
        val lp = layoutParams ?: return
        val size = ballSize()
        val extra = halfExtra()
        val width = size + if (halfHidden) extra else 0
        val (rightX, leftX, midX) = edgePositions(width)
        val targetX = if (lp.x < midX) rightX else leftX
        lp.width = width
        lp.height = size
        lp.x = targetX
        lp.y = lp.y.coerceIn(0, (screenBounds().second - size).coerceAtLeast(0))
        view.textSize = ballSizeDp() * 0.36f
        applyVisual(view, lp, pressed = false, halfExtra = extra)
        runCatching { windowManager.updateViewLayout(view, lp) }
        savePos(targetX, lp.y)
    }

    /** 主题变化后实时刷新：重读深浅色偏好并重绘配色 */
    fun refreshTheme() {
        darkTheme = resolveDarkTheme(context)
        val view = bubble ?: return
        val lp = layoutParams ?: return
        view.setTextColor(inkColor())
        applyVisual(view, lp, pressed = false, halfExtra = halfExtra())
        view.invalidate()
    }

    var lastAddError: String? = null
        private set

    private fun screenBounds(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getMetrics(metrics)
            metrics.widthPixels to metrics.heightPixels
        }
    }

    private fun clamp(params: WindowManager.LayoutParams) {
        val (screenWidth, screenHeight) = screenBounds()
        val bubbleWidth = layoutParams?.width ?: params.width
        val bubbleHeight = layoutParams?.height ?: params.height
        val (minX, maxX, _) = edgePositions(bubbleWidth)
        params.x = params.x.coerceIn(minX, maxX)
        params.y = params.y.coerceIn(0, (screenHeight - bubbleHeight).coerceAtLeast(0))
    }

    fun hide() {
        snapAnimator?.cancel()
        snapAnimator = null
        bubble?.let { view -> runCatching { windowManager.removeView(view) } }
        bubble = null
        layoutParams = null
    }

    companion object {
        private const val PREFS_NAME = "floating_overlay_pos"
        private const val KEY_HAS_POS = "has_pos"
        private const val KEY_POS_X = "pos_x"
        private const val KEY_POS_Y = "pos_y"
        const val KEY_HALF_HIDDEN = "half_hidden"
        const val KEY_BALL_SIZE_DP = "ball_size_dp"
        const val DEFAULT_BALL_SIZE_DP = 44
        /** 允许的球径范围（dp） */
        const val MIN_BALL_SIZE_DP = 32
        const val MAX_BALL_SIZE_DP = 72

        fun isHalfHidden(context: Context): Boolean =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_HALF_HIDDEN, true)

        fun saveHalfHidden(context: Context, enabled: Boolean) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_HALF_HIDDEN, enabled).apply()
        }

        fun getBallSizeDp(context: Context): Int =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(KEY_BALL_SIZE_DP, DEFAULT_BALL_SIZE_DP)

        fun saveBallSizeDp(context: Context, sizeDp: Int) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putInt(KEY_BALL_SIZE_DP, sizeDp.coerceIn(MIN_BALL_SIZE_DP, MAX_BALL_SIZE_DP)).apply()
        }

        const val KEY_APP_THEME = "app_theme"
        const val THEME_SYSTEM = "system"
        const val THEME_LIGHT = "light"
        const val THEME_DARK = "dark"

        fun getAppTheme(context: Context): String =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_APP_THEME, THEME_SYSTEM) ?: THEME_SYSTEM

        fun saveAppTheme(context: Context, mode: String) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_APP_THEME, mode).apply()
        }

        /** 解析生效的深色模式：system 跟随系统 uiMode，light/dark 强制指定 */
        fun resolveDarkTheme(context: Context): Boolean = when (getAppTheme(context)) {
            THEME_DARK -> true
            THEME_LIGHT -> false
            else -> (context.resources.configuration.uiMode
                    and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        }
    }
}
