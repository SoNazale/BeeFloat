package com.beefloat.capture

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 抓屏前台服务：
 * - 优先使用 Shizuku（shell/root 执行 screencap -p），授权长期有效、每帧都是当前真实画面
 * - 未授权 Shizuku 时回退 MediaProjection
 * - 点击悬浮球 → 抓屏 → 保存私有 cacheDir/captures → FileProvider + ACTION_SEND 直发蜜蜂记账
 * - 全程不经过 MediaStore，系统相册零残留
 */
class CaptureService : Service() {

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var overlay: FloatingOverlay? = null
    private lateinit var captureHandler: Handler
    private lateinit var handlerThread: HandlerThread
    private val capturing = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var useShizuku: Boolean = false

    override fun onCreate() {
        super.onCreate()
        handlerThread = HandlerThread("BeeFloatCapture").apply { start() }
        captureHandler = Handler(handlerThread.looper)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * 安全进前台：
     * - 有有效投影授权的启动用 mediaProjection 类型；
     * - Shizuku 模式 / 无投影授权一律用 specialUse（无 token 校验，永不抛类型异常）；
     * - 万一仍被系统拒绝（时序边缘情况），降级 specialUse 重试，服务不能崩。
     */
    private fun startForegroundSafe(hasProjection: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            @Suppress("DEPRECATION")
            startForeground(NOTIFICATION_ID, buildNotification())
            return
        }
        val wantMediaProjection = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            !useShizuku && hasProjection
        val type = if (wantMediaProjection) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        }
        try {
            startForeground(NOTIFICATION_ID, buildNotification(), type)
        } catch (e: SecurityException) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                type != ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            ) {
                startForeground(NOTIFICATION_ID, buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                throw e
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        instance = this
        try {
            val hasProjection = intent != null &&
                intent.getIntExtra(MainActivity.EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) == Activity.RESULT_OK &&
                intent.getParcelableExtra<Intent>(MainActivity.EXTRA_DATA) != null
            useShizuku = ShizukuCapture.isAuthorized()
            // Android 14+ 启动 mediaProjection 类型 FGS 必须先持有有效的抓屏授权 token，
            // 否则直接抛 SecurityException 崩掉服务。守护进程刚拉起进程时 Shizuku binder
            // 可能尚未连上（isAuthorized 短暂为 false），此时没有投影 token，必须用
            // specialUse 类型启动，绝不让服务因类型校验崩溃。
            startForegroundSafe(hasProjection)
            isRunning = true
            lastError = null
            lastCaptureError = null

            if (useShizuku) {
                captureMode = "Shizuku"
                showOverlay()
                hardenKeepAlive()
                // Shizuku 模式无需抓屏授权 token，进程被杀后系统可自动重启并恢复悬浮球
                return START_STICKY
            }

            captureMode = "MediaProjection"
            if (!hasProjection) {
                // 没有投影授权且 Shizuku 未连上：大概率是守护刚拉起的冷启动，
                // Shizuku binder 还在连接中——延迟重试而不是立刻放弃；
                // 重试仍失败则安静发恢复通知（用户点按重新授权），不弹 toast 轰炸
                mainHandler.postDelayed({
                    if (instance !== this || !isRunning) return@postDelayed
                    if (ShizukuCapture.isAuthorized()) {
                        useShizuku = true
                        captureMode = "Shizuku"
                        showOverlay()
                        hardenKeepAlive()
                    } else {
                        postReviveNotification(this)
                        stopSelf()
                    }
                }, 1500)
                return START_STICKY
            }

            val resultCode = intent!!.getIntExtra(MainActivity.EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            // hasProjection 已校验 extras 非空，这里强制非空即可
            val data = intent.getParcelableExtra<Intent>(MainActivity.EXTRA_DATA)!!

            val manager = getSystemService(MediaProjectionManager::class.java)
            val proj = manager.getMediaProjection(resultCode, data)
            if (proj == null) {
                lastError = "系统未返回抓屏通道，请重新授权"
                Toast.makeText(this, lastError, Toast.LENGTH_LONG).show()
                stopSelf()
                return START_NOT_STICKY
            }
            projection = proj

            proj.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    lastError = "抓屏授权已失效，请回 BeeFloat 重新授权"
                    lastCaptureError = lastError
                    stopSelf()
                }
            }, Handler(Looper.getMainLooper()))

            // Android 14+ 会撤销没有活跃 VirtualDisplay 的 MediaProjection token。
            // 授权成功后立刻建立常驻抓屏通道，点击悬浮球只取一帧，不再重建 VirtualDisplay。
            startPersistentCapture(proj)
            showOverlay()
            return START_NOT_STICKY
        } catch (e: Exception) {
            lastError = "${e.javaClass.simpleName}: ${e.message}"
            overlayShown = false
            Toast.makeText(this, "悬浮球启动失败：$lastError", Toast.LENGTH_LONG).show()
            stopSelf()
            return START_NOT_STICKY
        }
    }

    /** 立即显示悬浮球，失败时延迟重试一次；只有真正 addView 成功才报成功 */
    private fun showOverlay() {
        val main = Handler(Looper.getMainLooper())
        fun attempt(retry: Boolean) {
            val current = overlay ?: FloatingOverlay(this) { captureAndSend() }.also { overlay = it }
            if (current.show()) {
                overlayShown = true
                lastError = null
            } else {
                overlayShown = false
                val detail = current.lastAddError ?: "未知原因"
                if (retry) {
                    main.postDelayed({ attempt(false) }, 400)
                } else {
                    lastError = "悬浮球显示失败：$detail（请检查系统「显示在其他应用上层」权限）"
                    main.post {
                        Toast.makeText(this, "悬浮球显示失败：$detail", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        attempt(true)
    }

    private fun buildNotification(): Notification {
        // 静默通道：IMPORTANCE_NONE 让常驻通知不出现在通知栏，前台服务照常运行
        val channelId = "beefloat_silent"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "BeeFloat 静默运行",
                NotificationManager.IMPORTANCE_NONE
            ).apply {
                description = "悬浮球后台运行占位通知，不在通知栏显示"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }

        return Notification.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("BeeFloat 抓屏服务运行中")
            .setContentText("点悬浮球「记」，抓屏后直接发给蜜蜂记账")
            .setOngoing(true)
            .setPriority(Notification.PRIORITY_MIN)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }

    /** 点击悬浮球：抓当前这一刻的真实画面，绝不用过时缓存 */
    private fun captureAndSend() {
        if (useShizuku) {
            if (!ShizukuCapture.isAuthorized()) {
                val msg = "Shizuku 授权已失效，请回 BeeFloat 重新授权"
                lastCaptureError = msg
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                return
            }
            if (!capturing.compareAndSet(false, true)) return
            overlay?.hide()
            lastCaptureError = null
            captureHandler.post { grabViaShizuku() }
            return
        }

        val proj = projection
        if (proj == null || virtualDisplay == null) {
            val msg = "抓屏通道未就绪，请回 BeeFloat 重新授权"
            lastCaptureError = msg
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            return
        }
        if (!capturing.compareAndSet(false, true)) return
        // 抓屏瞬间隐藏悬浮球，避免「记」球盖在账单上影响识别
        overlay?.hide()
        lastCaptureError = null
        captureHandler.post { grabFreshFrame(proj) }
    }

    /** Shizuku 模式：screencap -p 直接抓当前画面 PNG，分享给蜜蜂记账 */
    private fun grabViaShizuku() {
        cleanupOldCaptures()
        val dir = File(cacheDir, "captures").apply { mkdirs() }
        val file = File(dir, "capture_${System.currentTimeMillis()}.png")
        val error = ShizukuCapture.grabPng(file)
        lastCaptureError = error
        Handler(Looper.getMainLooper()).post {
            overlay?.show()
            if (error == null) {
                shareWithBeeCount(file, "image/png")
            } else {
                Toast.makeText(this, "抓屏失败：$error", Toast.LENGTH_LONG).show()
            }
        }
        capturing.set(false)
    }

    /**
     * 点击时在 captureHandler 线程同步释放旧通道并立刻重建，强制系统推送当前画面首帧。
     * 空闲期间由 startPersistentCapture 保持活跃 VirtualDisplay，防止 Android 14 撤销 token。
     */
    private fun grabFreshFrame(proj: MediaProjection) {
        runCatching { virtualDisplay?.release() }
        runCatching { imageReader?.close() }
        virtualDisplay = null
        imageReader = null

        val (width, height, densityDpi) = screenSizeAndDensity()
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR
        } else {
            0
        }
        val finished = AtomicBoolean(false)
        var display: VirtualDisplay? = null

        val finish: (File?, String?) -> Unit = { file, error ->
            if (finished.compareAndSet(false, true)) {
                runCatching { display?.release() }
                runCatching { reader.close() }
                virtualDisplay = null
                imageReader = null
                lastCaptureError = error
                Handler(Looper.getMainLooper()).post {
                    overlay?.show()
                    if (file != null) {
                        shareWithBeeCount(file)
                    } else {
                        Toast.makeText(this, "抓屏失败：$error", Toast.LENGTH_LONG).show()
                    }
                }
                capturing.set(false)
                startPersistentCapture(proj)
            }
        }

        reader.setOnImageAvailableListener({ r ->
            val image = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            val result = try {
                cleanupOldCaptures()
                saveJpeg(imageToBitmap(image)) to null
            } catch (e: Exception) {
                null to "保存截图失败：${e.javaClass.simpleName}: ${e.message}"
            } finally {
                runCatching { image.close() }
            }
            finish(result.first, result.second)
        }, captureHandler)

        try {
            display = proj.createVirtualDisplay(
                "BeeFloatFresh",
                width,
                height,
                densityDpi,
                flags,
                reader.surface,
                null,
                null
            )
            virtualDisplay = display
            imageReader = reader
            captureHandler.postDelayed({ finish(null, "未取得当前画面，请重试") }, 4000)
        } catch (e: SecurityException) {
            finish(null, "抓屏授权已失效，请回 BeeFloat 重新授权")
            stopSelf()
        } catch (e: Exception) {
            finish(null, "${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /**
     * 空闲期常驻 VirtualDisplay + ImageReader，只消费帧不解码，保住 Android 14 的授权 token。
     */
    private fun startPersistentCapture(proj: MediaProjection, autoMirror: Boolean = true) {
        val (width, height, densityDpi) = screenSizeAndDensity()
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        val flags = if (autoMirror && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR
        } else {
            0
        }
        val firstFrame = AtomicBoolean(false)

        reader.setOnImageAvailableListener({ r ->
            firstFrame.set(true)
            r.acquireLatestImage()?.close()
        }, captureHandler)

        try {
            val display = proj.createVirtualDisplay(
                "BeeFloatCapture",
                width,
                height,
                densityDpi,
                flags,
                reader.surface,
                null,
                null
            )
            virtualDisplay = display
            imageReader = reader

            captureHandler.postDelayed({
                if (!firstFrame.get() && autoMirror && imageReader === reader) {
                    runCatching { display.release() }
                    runCatching { reader.close() }
                    startPersistentCapture(proj, autoMirror = false)
                }
            }, 4000)
        } catch (e: SecurityException) {
            val msg = "抓屏授权已失效，请回 BeeFloat 重新授权"
            lastError = msg
            lastCaptureError = msg
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
            stopSelf()
        } catch (e: Exception) {
            val msg = "抓屏通道启动失败：${e.javaClass.simpleName}: ${e.message}"
            lastError = msg
            lastCaptureError = msg
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
            stopSelf()
        }
    }

    private fun screenSizeAndDensity(): Triple<Int, Int, Int> {
        val windowManager = getSystemService(WindowManager::class.java)
        val densityDpi = resources.displayMetrics.densityDpi
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            Triple(bounds.width(), bounds.height(), densityDpi)
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getMetrics(metrics)
            Triple(metrics.widthPixels, metrics.heightPixels, densityDpi)
        }
    }

    /** 处理 RGBA_8888 的 rowStride / pixelStride，避免截图出现错位或花屏 */
    private fun imageToBitmap(image: Image): Bitmap {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val width = image.width
        val height = image.height

        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        val pixels = IntArray(width * height)

        for (y in 0 until height) {
            val rowStart = y * rowStride
            for (x in 0 until width) {
                val index = rowStart + x * pixelStride
                if (index + 2 >= bytes.size) continue
                val r = bytes[index].toInt() and 0xFF
                val g = bytes[index + 1].toInt() and 0xFF
                val b = bytes[index + 2].toInt() and 0xFF
                val a = if (pixelStride >= 4 && index + 3 < bytes.size) {
                    bytes[index + 3].toInt() and 0xFF
                } else {
                    255
                }
                pixels[y * width + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun saveJpeg(bitmap: Bitmap): File {
        val dir = File(cacheDir, "captures").apply { mkdirs() }
        val file = File(dir, "capture_${System.currentTimeMillis()}.jpg")
        file.outputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
        }
        return file
    }

    private fun cleanupOldCaptures() {
        val dir = File(cacheDir, "captures")
        val files = dir.listFiles()?.sortedBy { it.lastModified() } ?: return
        if (files.size > 5) {
            files.take(files.size - 5).forEach { runCatching { it.delete() } }
        }
    }

    /**
     * Shizuku 可用时的自动加固（best-effort，静默失败，不影响正常功能）：
     * - appops 允许后台任意运行：对应系统"允许后台活动"，部分 ROM 的清理逻辑会检查此开关
     * - 加入 deviceidle 白名单：等同电池不限制，避免被省电机制休眠或冻结
     */
    private fun hardenKeepAlive() {
        captureHandler.post {
            runCatching {
                ShizukuCapture.execShell(
                    arrayOf("cmd", "appops", "set", packageName, "RUN_ANY_IN_BACKGROUND", "allow")
                )
                ShizukuCapture.execShell(
                    arrayOf("cmd", "deviceidle", "whitelist", "+$packageName")
                )
                hardenBeeCountBackground()
            }
        }
        startShizukuGuardian()
    }

    /**
     * 解除蜜蜂记账的后台限制，保证切回后台后 AI 识别请求不被系统中断：
     * - appops RUN_ANY_IN_BACKGROUND：放行后台运行
     * - deviceidle whitelist：免除 Doze 电池优化限制
     * - standby bucket active：最高活跃档，免除 App Standby 网络配额限制
     *   （「服务商请求失败」的根源即后台进程被冻结/断网，响应未返回请求已中断）
     * 一次性配置，不增加常驻开销。
     */
    private fun hardenBeeCountBackground() {
        val bee = BEE_COUNT_PACKAGE
        captureHandler.post {
            runCatching {
                ShizukuCapture.execShell(
                    arrayOf("sh", "-c",
                        "if pm path $bee >/dev/null 2>&1; then " +
                            "cmd appops set $bee RUN_ANY_IN_BACKGROUND allow; " +
                            "cmd deviceidle whitelist +$bee; " +
                            "am set-standby-bucket $bee active 2>/dev/null; " +
                            "fi")
                )
            }
        }
    }

    /**
     * Shizuku 守护进程：借 shell 身份启动一个独立的后台监视循环。
     * 守护进程不属于本应用进程，force stop 杀不到它；它每 5 秒检查一次，
     * 发现本应用进程消失就按序尝试拉起（每步后 pidof 实测进程复活与否）：
     *   ① 透明跳板 GuardTrampoline（首选）：shell 持有 START_ANY_ACTIVITY 可启动
     *      非导出 Activity；跳板在前台状态启动自己的服务后立即退出，静默无界面
     *   ② am start-foreground-service / am start-service（后备：服务 exported=false
     *      时 shell 无权启动，通常失败）
     *   ③ monkey 拉起主界面（最后兜底，保证一定能复活，会闪现主界面）
     * 关键：每一步执行后用 pidof 实测进程是否真的复活，不信任 am 的退出码
     * （部分 ROM 上 am 即使失败也返回 0，会导致误判而掉进 monkey 兜底弹主界面）。
     * 实际采用的拉起方式覆盖写入 /data/local/tmp/beefloat_guard.log；
     * 每一步的返回信息与报错原文追加到 beefloat_guard_detail 供诊断。
     * 每次部署先按 pidfile 杀掉旧守护再起新的（旧守护杀不到应用也杀不到
     * 它自己，否则升级后会一直跑旧脚本）；循环纯 sleep，CPU 开销趋近于零；
     * 本应用被卸载时守护自动退出。
     */
    private fun startShizukuGuardian() {
        captureHandler.post {
            runCatching {
                val pkg = packageName
                val svc = "$pkg/com.beefloat.capture.CaptureService"
                val pidfile = "/data/local/tmp/beefloat_guard.pid"
                val log = "/data/local/tmp/beefloat_guard.log"
                val wake = "/data/local/tmp/beefloat_guard_wake"
                val detail = "/data/local/tmp/beefloat_guard_detail"
                val loop = listOf(
                    "while true; do sleep 5",
                    "if ! pm path $pkg >/dev/null 2>&1; then rm -f $pidfile; exit 0; fi",
                    "if pidof $pkg >/dev/null 2>&1; then continue; fi",
                    // 进程消失，开始拉起；detail 过大则截断，防止无限增长
                    "if [ \$(wc -c < $detail 2>/dev/null || echo 0) -gt 8000 ]; then tail -c 4000 $detail > $detail.t && mv $detail.t $detail; fi",
                    "echo \"== \$(date \"+%m-%d %H:%M:%S\") 检测到进程消失\" >> $detail",
                    // ① 透明跳板（首选）：shell 持有 START_ANY_ACTIVITY 可启动非导出 Activity，
                    //    跳板在前台状态拉起自己的服务，静默无界面
                    "am start -n $pkg/com.beefloat.capture.GuardTrampoline 2>&1 | tail -n 1 | sed \"s/^/跳板: /\" >> $detail",
                    "sleep 1",
                    "if pidof $pkg >/dev/null 2>&1; then echo trampoline > $log; continue; fi",
                    // ② 直接拉服务（服务 exported=false 时 shell 会被拒，留作后备）
                    "am start-foreground-service -n $svc 2>&1 | tail -n 1 | sed \"s/^/fgs: /\" >> $detail",
                    "sleep 1",
                    "if pidof $pkg >/dev/null 2>&1; then echo fgs > $log; continue; fi",
                    "am start-service -n $svc 2>&1 | tail -n 1 | sed \"s/^/svc: /\" >> $detail",
                    "sleep 1",
                    "if pidof $pkg >/dev/null 2>&1; then echo svc > $log; continue; fi",
                    "monkey -p $pkg -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; echo monkey > $log; date +%s > $wake",
                    "echo \"monkey: 兜底拉起主界面\" >> $detail",
                    "done"
                ).joinToString("\n")
                val script = listOf(
                    "kill \"$(cat $pidfile 2>/dev/null)\" 2>/dev/null",
                    "nohup sh -c '$loop' >/dev/null 2>&1 &",
                    "echo $! > $pidfile"
                ).joinToString("\n")
                ShizukuCapture.execShell(arrayOf("sh", "-c", script), timeoutMs = 10_000)
            }
        }
    }

    /** 用户主动停止悬浮球时清理守护进程，避免被反复拉起 */
    private fun stopShizukuGuardian() {
        captureHandler.post {
            runCatching {
                val pidfile = "/data/local/tmp/beefloat_guard.pid"
                val script = listOf(
                    "kill \"$(cat $pidfile 2>/dev/null)\" 2>/dev/null",
                    "rm -f $pidfile /data/local/tmp/beefloat_guard.log /data/local/tmp/beefloat_guard_wake /data/local/tmp/beefloat_guard_detail"
                ).joinToString("\n")
                ShizukuCapture.execShell(arrayOf("sh", "-c", script), timeoutMs = 5_000)
            }
        }
    }

    /** 直接把图片分享给蜜蜂记账：对应其 MainActivity 的 ACTION_SEND 图片分享入口 */
    private fun shareWithBeeCount(file: File, mime: String = "image/jpeg") {
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            addCategory(Intent.CATEGORY_DEFAULT)
            putExtra(Intent.EXTRA_STREAM, uri)
            setPackage(BEE_COUNT_PACKAGE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        // 记账方式：弹出确认（默认） / 后台自动（需 Shizuku，分享解析后自动返回之前的应用）
        val prefs = getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE)
        val wantAuto = prefs.getBoolean(MainActivity.KEY_AUTO_RETURN, false)
        val shizukuOk = ShizukuCapture.shellAvailable()
        val autoReturn = wantAuto && shizukuOk
        var prevPackage: String? = null
        if (autoReturn) {
            // 分享前记录当前前台应用（一般是支付页面所在的应用）
            prevPackage = ShizukuCapture.foregroundPackage()
            if (prevPackage == packageName || prevPackage == BEE_COUNT_PACKAGE) prevPackage = null
        }
        try {
            startActivity(intent)
            if (autoReturn) {
                scheduleAutoReturn(prevPackage)
            } else if (wantAuto && !shizukuOk) {
                Toast.makeText(this, "后台自动返回需要 Shizuku，本次保持弹出确认", Toast.LENGTH_LONG).show()
            }
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "未安装蜜蜂记账，请先安装 GitHub 版 APK", Toast.LENGTH_LONG).show()
        }
    }

    /**
     * 后台自动记账：蜜蜂记账的图片解析入口在其 MainActivity（弹出才能触发 AI 解析），
     * 因此弹出后等待解析完成（默认 6 秒），再自动把之前的应用切回前台。
     */
    private fun scheduleAutoReturn(prevPackage: String?) {
        // 延时可在设置页调整（0.1–10 秒），默认 6 秒
        val prefs = getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE)
        val delayMs = prefs.getLong(MainActivity.KEY_AUTO_RETURN_DELAY, AUTO_RETURN_DELAY_MS)
        mainHandler.postDelayed({
            if (!isRunning) return@postDelayed
            if (prevPackage == null) return@postDelayed
            val ok = ShizukuCapture.bringToFront(prevPackage)
            // 成功时保持无感不打扰；仅失败时提示
            if (!ok) {
                Toast.makeText(this, "自动返回失败，请手动切换应用", Toast.LENGTH_SHORT).show()
            }
        }, delayMs)
    }

    /** 最近任务里划掉卡片时，Shizuku 模式尝试原地重启服务保住悬浮球 */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (useShizuku && isRunning) {
            runCatching {
                startService(Intent(this, CaptureService::class.java))
            }
        }
    }

    override fun onDestroy() {
        overlay?.hide()
        runCatching { virtualDisplay?.release() }
        runCatching { imageReader?.close() }
        runCatching { projection?.stop() }
        handlerThread.quitSafely()
        capturing.set(false)
        isRunning = false
        overlayShown = false
        captureMode = "-"
        useShizuku = false
        if (instance === this) instance = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        // 用户主动停止时同步清理 Shizuku 守护进程；force stop 不走 onDestroy，守护得以存活并拉起服务
        stopShizukuGuardian()
        super.onDestroy()
    }

    companion object {
        private const val NOTIFICATION_ID = 1
        private const val BEE_COUNT_PACKAGE = "com.tntlikely.beecount"

        /** 后台自动记账模式下，弹出蜜蜂记账解析后自动返回之前应用的延时 */
        // 后台自动记账切回延时：蜜蜂记账后台限制已解除，默认 2 秒即可实现无感记账
        private const val AUTO_RETURN_DELAY_MS = 2000L

        @Volatile
        private var instance: CaptureService? = null

        /** 抓屏授权随进程失效后（START_STICKY 重启），发一条点按即可回到应用重新开启的通知 */
        private fun postReviveNotification(context: Context) {
            val pi = PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val n = Notification.Builder(context, "beefloat_capture")
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("悬浮球已停止")
                .setContentText("系统清理了后台，点按重新开启悬浮球")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            runCatching {
                context.getSystemService(NotificationManager::class.java).notify(2, n)
            }
        }

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var overlayShown: Boolean = false
            private set

        @Volatile
        var lastError: String? = null
            private set

        @Volatile
        var lastCaptureError: String? = null
            private set

        @Volatile
        var captureMode: String = "-"
            private set

        /** 切换悬浮球半隐藏/全显；服务未运行时也持久化，供下次开启生效 */
        fun setOverlayHalfHidden(context: Context, enabled: Boolean) {
            FloatingOverlay.saveHalfHidden(context, enabled)
            instance?.overlay?.setHalfHidden(enabled)
        }

        /** 悬浮球大小变化后实时刷新；服务未运行时也持久化，供下次开启生效 */
        fun setOverlayBallSize(context: Context, sizeDp: Int) {
            FloatingOverlay.saveBallSizeDp(context, sizeDp)
            instance?.overlay?.refreshSize()
        }

        /** 深浅色主题变化：持久化偏好并实时刷新悬浮球配色 */
        fun setAppTheme(context: Context, mode: String) {
            FloatingOverlay.saveAppTheme(context, mode)
            instance?.overlay?.refreshTheme()
        }

        /** 服务仍在运行但悬浮球消失时，无需重新抓屏授权，直接重新 addView */
        fun reattachOverlay(): String? {
            val service = instance ?: return "抓屏服务未运行，请先点「授权抓屏并开启悬浮球」"
            if (!service.useShizuku && (service.projection == null || service.virtualDisplay == null)) {
                return "抓屏授权已失效，请回 BeeFloat 重新授权"
            }
            service.showOverlay()
            return null
        }
    }
}
