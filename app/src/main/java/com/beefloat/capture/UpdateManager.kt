package com.beefloat.capture

import android.app.Activity
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.Window
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * 应用内更新：从 GitHub Releases 检查版本号，下载新 APK 后调起系统安装器。
 * 约定：Release 的 tag 为 v<versionCode>（如 v36），首个 .apk 资产即为安装包，
 * Release 描述（body）作为更新说明展示。
 * Android 普通应用无法静默替换自身代码，安装最后一步需系统确认（首次还需允许安装未知应用）。
 * 弹窗使用 miuix / HyperOS 风格自定义卡片（白色大圆角 + 胶囊按钮），不用系统 AlertDialog。
 */
object UpdateManager {

    private const val RELEASE_API_URL =
        "https://api.github.com/repos/SoNazale/BeeFloat/releases/latest"

    private const val RELEASE_PAGE_URL =
        "https://github.com/SoNazale/BeeFloat/releases/latest"

    // 检查更新的 API 回退源：国内直连 api.github.com 常被 RST（connection closed）
    // 或触发 60 次/小时限流，镜像可绕过；首个失败自动尝试下一个
    private val API_MIRRORS = arrayOf(
        "",                       // 直连
        "https://gh-proxy.com/",  // 实测最稳
        "https://ghproxy.net/",
        "https://ghfast.top/"
    )

    private data class ReleaseInfo(
        val code: Long,
        val name: String,
        val apkUrl: String,
        val notes: String
    )

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 用户去系统设置允许安装后，返回应用时自动继续安装 */
    @Volatile
    private var pendingInstallFile: File? = null

    /** 用户取消了本次下载 */
    @Volatile
    private var downloadCancelled: Boolean = false

    fun currentVersion(activity: Activity): String {
        val info = activity.packageManager.getPackageInfo(activity.packageName, 0)
        return "${info.versionName} (build ${PackageInfoCompat.getLongVersionCode(info)})"
    }

    private fun currentVersionCode(activity: Activity): Long {
        val info = activity.packageManager.getPackageInfo(activity.packageName, 0)
        return PackageInfoCompat.getLongVersionCode(info)
    }

    /**
     * miuix 风格弹窗：白色大圆角卡片、标题加粗、正文灰色、底部胶囊按钮。
     * negativeLabel 为 null 时只显示一个主按钮（占满整行）。
     */
    fun showStyledDialog(
        activity: Activity,
        title: String,
        body: String,
        positiveLabel: String,
        negativeLabel: String?,
        onPositive: () -> Unit,
        onNegative: (() -> Unit)? = null
    ) {
        val dp = activity.resources.displayMetrics.density
        fun d(v: Int) = (v * dp).toInt()

        // 深色模式：跟随应用的主题设置（跟随系统 / 浅色 / 深色），与主界面一致
        val dark = FloatingOverlay.resolveDarkTheme(activity)
        val colorText = if (dark) Color.rgb(240, 240, 242) else Color.rgb(13, 13, 13)
        val colorBody = if (dark) Color.rgb(160, 164, 172) else Color.rgb(90, 94, 104)
        val colorMutedBg = if (dark) Color.rgb(40, 40, 46) else Color.rgb(237, 237, 240)
        val colorCardBg = if (dark) Color.rgb(30, 30, 34) else Color.WHITE
        val colorAccent = Color.rgb(52, 130, 255)

        fun pill(colorBg: Int, colorText: Int, label: String): TextView = TextView(activity).apply {
            text = label
            textSize = 14f
            setTextColor(colorText)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(colorBg)
                cornerRadius = d(22).toFloat()
            }
            setPadding(0, d(12), 0, d(12))
        }

        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(colorCardBg)
                cornerRadius = d(24).toFloat()
            }
            setPadding(d(22), d(20), d(22), d(18))
        }

        val titleView = TextView(activity).apply {
            text = title
            textSize = 17f
            setTextColor(colorText)
            setTypeface(typeface, Typeface.BOLD)
        }
        card.addView(titleView)

        val bodyView = TextView(activity).apply {
            text = body
            textSize = 13.5f
            setTextColor(colorBody)
            setLineSpacing(d(2).toFloat(), 1f)
            setPadding(0, d(10), 0, 0)
        }
        card.addView(bodyView)

        val dialog = Dialog(activity)
        val actions = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, d(18), 0, 0)
        }
        fun close() = runCatching { dialog.dismiss() }
        if (negativeLabel != null) {
            val neg = pill(colorMutedBg, colorText, negativeLabel).apply {
                setOnClickListener { close(); onNegative?.invoke() }
            }
            val pos = pill(colorAccent, Color.WHITE, positiveLabel).apply {
                setOnClickListener { close(); onPositive() }
            }
            actions.addView(neg, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            actions.addView(pos, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = d(10)
            })
        } else {
            val pos = pill(colorAccent, Color.WHITE, positiveLabel).apply {
                setOnClickListener { close(); onPositive() }
            }
            actions.addView(pos, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ))
        }
        card.addView(actions)

        val wrapper = FrameLayout(activity).apply {
            val pad = d(24)
            setPadding(pad, pad, pad, pad)
        }
        wrapper.addView(card, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT
        ))

        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(wrapper)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
    }

    /**
     * @param silentIfUpToDate 已是最新版本时是否不弹提示（启动时自动检查用）
     * @param onStatus 按钮状态回调："检查更新" / "检查中…" / "下载中…"
     */
    fun checkAndPrompt(
        activity: Activity,
        silentIfUpToDate: Boolean = false,
        onStatus: ((String) -> Unit)? = null
    ) {
        onStatus?.invoke("检查中…")
        executor.execute {
            try {
                val release = fetchLatestRelease()
                mainHandler.post {
                    onStatus?.invoke("检查更新")
                    if (activity.isFinishing || activity.isDestroyed) return@post
                    if (release.code > currentVersionCode(activity) && release.apkUrl.startsWith("https://")) {
                        val body = buildString {
                            append("当前版本：").append(currentVersion(activity))
                            if (release.notes.isNotBlank()) {
                                append("\n\n更新内容：\n").append(release.notes)
                            } else {
                                append("\n\n更新内容请访问项目 Release 页面查看。")
                            }
                        }
                        showStyledDialog(
                            activity,
                            "发现新版本 ${release.name} (build ${release.code})",
                            body,
                            "立即更新",
                            "稍后",
                            onPositive = {
                                downloadAndInstall(activity, release.apkUrl, release.code, onStatus)
                            }
                        )
                    } else if (!silentIfUpToDate) {
                        Toast.makeText(
                            activity,
                            "已是最新版本 ${currentVersion(activity)}",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            } catch (e: Exception) {
                mainHandler.post {
                    onStatus?.invoke("检查更新")
                    if (!silentIfUpToDate && !activity.isFinishing && !activity.isDestroyed) {
                        Toast.makeText(activity, "检查更新失败：${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    /** 依次尝试直连 + 各 API 镜像；全失败时用 GitHub Release 页重定向兜底（无 API 限额） */
    private fun fetchLatestRelease(): ReleaseInfo {
        var lastError: Exception? = null
        for (mirror in API_MIRRORS) {
            var conn: HttpURLConnection? = null
            try {
                conn = URL(mirror + RELEASE_API_URL).openConnection() as HttpURLConnection
                conn.connectTimeout = 6000
                conn.readTimeout = 8000
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                val text = conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                val obj = JSONObject(text)
                val code = obj.optString("tag_name", "").removePrefix("v").toLongOrNull()
                    ?: throw IllegalStateException("无法解析版本号")
                var apkUrl = ""
                obj.optJSONArray("assets")?.let { assets ->
                    for (i in 0 until assets.length()) {
                        val asset = assets.getJSONObject(i)
                        val url = asset.optString("browser_download_url", "")
                        if (url.endsWith(".apk")) { apkUrl = url; break }
                    }
                }
                if (code <= 0) throw IllegalStateException("无效版本号")
                return ReleaseInfo(
                    code = code,
                    name = obj.optString("name", "v1.$code"),
                    apkUrl = apkUrl.ifBlank { defaultApkUrl(code) },
                    notes = obj.optString("body", "")
                )
            } catch (e: Exception) {
                lastError = e
            } finally {
                runCatching { conn?.disconnect() }
            }
        }
        // 兜底：读取 releases/latest 的 302 跳转 Location（如 .../tag/v70），不受 API 限额影响
        var conn: HttpURLConnection? = null
        try {
            conn = URL(RELEASE_PAGE_URL).openConnection() as HttpURLConnection
            conn.connectTimeout = 6000
            conn.readTimeout = 8000
            conn.instanceFollowRedirects = false
            val location = conn.getHeaderField("Location") ?: ""
            val code = Regex("/tag/v(\\d+)").find(location)?.groupValues?.get(1)?.toLongOrNull()
            if (code != null && code > 0) {
                return ReleaseInfo(code = code, name = "v1.$code", apkUrl = defaultApkUrl(code), notes = "")
            }
        } catch (e: Exception) {
            lastError = e
        } finally {
            runCatching { conn?.disconnect() }
        }
        throw lastError ?: IllegalStateException("未能获取最新版本信息")
    }

    private fun defaultApkUrl(code: Long) =
        "https://github.com/SoNazale/BeeFloat/releases/download/v$code/BeeFloat-v1.$code.apk"

    // 下载源：直连 GitHub 失败（大陆网络常见）时依次回退到公共加速代理
    private val DOWNLOAD_MIRRORS = arrayOf(
        "https://gh-proxy.com/",
        "https://ghproxy.net/",
        "https://ghfast.top/",
        "https://ghproxy.link/"
    )

    private fun downloadAndInstall(
        activity: Activity,
        apkUrl: String,
        remoteCode: Long,
        onStatus: ((String) -> Unit)? = null
    ) {
        downloadCancelled = false
        onStatus?.invoke("下载中…")
        val progress = if (activity.isFinishing || activity.isDestroyed) null
        else showProgressCard(activity) {
            downloadCancelled = true
            onStatus?.invoke("检查更新")
        }
        executor.execute {
            val dir = File(activity.cacheDir, "updates").apply { mkdirs() }
            dir.listFiles()?.forEach { runCatching { it.delete() } }
            val file = File(dir, "BeeFloat-$remoteCode.apk")

            // 构建候选下载源：直连优先，再逐个尝试镜像
            val candidates = ArrayList<String>()
            candidates.add(apkUrl)
            DOWNLOAD_MIRRORS.forEach { candidates.add(it + apkUrl) }

            var lastError: Exception? = null
            var ok = false
            for (url in candidates) {
                if (downloadCancelled) break
                try {
                    val conn = URL(url).openConnection() as HttpURLConnection
                    conn.connectTimeout = 12000
                    conn.readTimeout = 60000
                    conn.instanceFollowRedirects = true
                    conn.inputStream.use { input ->
                        val total = conn.contentLengthLong
                        progress?.let { mainHandler.post { it.update(0L, total) } }
                        file.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            var done = 0L
                            var lastPost = 0L
                            while (true) {
                                if (downloadCancelled) throw IllegalStateException("已取消")
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                done += n
                                val now = System.currentTimeMillis()
                                if (now - lastPost > 150) {
                                    lastPost = now
                                    progress?.let { c -> mainHandler.post { c.update(done, total) } }
                                }
                            }
                            progress?.let { c -> mainHandler.post { c.update(done, total) } }
                        }
                    }
                    if (downloadCancelled) throw IllegalStateException("已取消")
                    if (file.length() < 100_000L) throw IllegalStateException("下载文件不完整")
                    ok = true
                    break
                } catch (e: Exception) {
                    lastError = e
                    if (downloadCancelled) break
                }
            }

            mainHandler.post {
                progress?.dismiss()
                onStatus?.invoke("检查更新")
                if (activity.isFinishing || activity.isDestroyed || downloadCancelled) return@post
                if (ok) {
                    Toast.makeText(activity, "下载完成，准备安装", Toast.LENGTH_SHORT).show()
                    installApk(activity, file)
                } else if (!activity.isDestroyed) {
                    Toast.makeText(
                        activity,
                        "下载失败（含镜像源）：${lastError?.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    /** 下载进度卡片句柄：update(已下载, 总大小) 供下载线程回调，dismiss 关闭弹窗 */
    private class ProgressCard(val dialog: Dialog, val update: (Long, Long) -> Unit) {
        fun dismiss() = runCatching { dialog.dismiss() }
    }

    /**
     * miuix 风格下载进度卡片：标题 + 百分比/体积文本 + 水平圆角进度条 + 取消按钮。
     * 总大小未知（代理服务器未返回 Content-Length）时显示已下载体积，进度条按需退化为静置填充。
     */
    private fun showProgressCard(activity: Activity, onCanceled: () -> Unit): ProgressCard {
        val dp = activity.resources.displayMetrics.density
        fun d(v: Int) = (v * dp).toInt()

        val dark = FloatingOverlay.resolveDarkTheme(activity)
        val colorText = if (dark) Color.rgb(240, 240, 242) else Color.rgb(13, 13, 13)
        val colorBody = if (dark) Color.rgb(160, 164, 172) else Color.rgb(90, 94, 104)
        val colorMutedBg = if (dark) Color.rgb(40, 40, 46) else Color.rgb(237, 237, 240)
        val colorCardBg = if (dark) Color.rgb(30, 30, 34) else Color.WHITE
        val colorAccent = Color.rgb(52, 130, 255)

        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(colorCardBg)
                cornerRadius = d(24).toFloat()
            }
            setPadding(d(22), d(20), d(22), d(18))
        }
        card.addView(TextView(activity).apply {
            text = "正在下载更新"
            textSize = 17f
            setTextColor(colorText)
            setTypeface(typeface, Typeface.BOLD)
        })
        val bodyView = TextView(activity).apply {
            text = "准备下载…"
            textSize = 13.5f
            setTextColor(colorBody)
            setPadding(0, d(10), 0, d(12))
        }
        card.addView(bodyView)

        val fillView = View(activity).apply {
            background = GradientDrawable().apply {
                setColor(colorAccent)
                cornerRadius = d(4).toFloat()
            }
        }
        val track = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply {
                setColor(colorMutedBg)
                cornerRadius = d(4).toFloat()
            }
            clipToOutline = true
            addView(fillView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT))
        }
        card.addView(track, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, d(8)
        ))

        val dialog = Dialog(activity)
        card.addView(TextView(activity).apply {
            text = "取消"
            textSize = 14f
            setTextColor(colorText)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(colorMutedBg)
                cornerRadius = d(22).toFloat()
            }
            setPadding(0, d(12), 0, d(12))
            setOnClickListener { downloadCancelled = true; dialog.cancel() }
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = d(16) })

        val wrapper = FrameLayout(activity).apply { setPadding(d(24), d(24), d(24), d(24)) }
        wrapper.addView(card, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT
        ))
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(wrapper)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnCancelListener {
            downloadCancelled = true
            onCanceled()
        }
        dialog.show()

        fun mb(bytes: Long) = String.format("%.1f MB", bytes / 1048576.0)
        val update: (Long, Long) -> Unit = { done, total ->
            if (activity.isFinishing || activity.isDestroyed) {
                runCatching { dialog.dismiss() }
            } else {
                if (total > 0) {
                    val pct = ((done * 100) / total).toInt().coerceIn(0, 100)
                    bodyView.text = "$pct%　${mb(done)} / ${mb(total)}"
                    val w = track.width
                    if (w > 0) {
                        fillView.layoutParams = LinearLayout.LayoutParams(
                            ((w * done) / total).toInt().coerceAtLeast(d(2)),
                            LinearLayout.LayoutParams.MATCH_PARENT
                        )
                        track.requestLayout()
                    }
                } else {
                    bodyView.text = "已下载 ${mb(done)}"
                    val w = track.width
                    if (w > 0 && fillView.layoutParams.width <= 0) {
                        fillView.layoutParams = LinearLayout.LayoutParams(
                            (w * 0.35f).toInt(), LinearLayout.LayoutParams.MATCH_PARENT
                        )
                        track.requestLayout()
                    }
                }
            }
        }
        return ProgressCard(dialog, update)
    }

    /** 从「允许安装未知应用」设置页返回后调用，继续安装已下载的包 */
    fun resumePendingInstall(activity: Activity) {
        val file = pendingInstallFile ?: return
        if (!file.exists()) {
            pendingInstallFile = null
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) return
        pendingInstallFile = null
        installApk(activity, file)
    }

    private fun installApk(activity: Activity, file: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            pendingInstallFile = file
            showStyledDialog(
                activity,
                "需要允许安装未知应用",
                "请在系统设置中允许 BeeFloat 安装 APK，返回本页后会自动继续安装。",
                "去设置",
                "取消",
                onPositive = {
                    activity.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${activity.packageName}")
                        )
                    )
                },
                onNegative = { pendingInstallFile = null }
            )
            return
        }

        val uri = FileProvider.getUriForFile(
            activity,
            "${activity.packageName}.fileprovider",
            file
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            activity.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(activity, "无法打开安装器：${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
