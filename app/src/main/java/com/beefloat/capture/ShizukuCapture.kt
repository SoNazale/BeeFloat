package com.beefloat.capture

import android.app.Activity
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import moe.shizuku.server.IShizukuService
import moe.shizuku.server.IRemoteProcess
import rikka.shizuku.Shizuku
import java.io.File

/**
 * 通过 Shizuku 原生 IShizukuService.newProcess 以 shell/root 身份执行 screencap -p。
 * 不依赖 MediaProjection token，也不启动额外 UserService，授权一次长期有效。
 */
object ShizukuCapture {

    private const val REQ_PERMISSION = 2001
    private const val TMP_PATH = "/data/local/tmp/beefloat_capture.png"

    fun isInstalled(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Throwable) {
        false
    }

    fun isAuthorized(): Boolean {
        if (!isInstalled()) return false
        return try {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    fun describe(): String = try {
        "v${Shizuku.getVersion()} / uid ${Shizuku.getUid()}"
    } catch (e: Exception) {
        "读取失败：${e.javaClass.simpleName}"
    }

    fun requestPermission(activity: Activity, onResult: (Boolean) -> Unit) {
        val listener = object : Shizuku.OnRequestPermissionResultListener {
            override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                Shizuku.removeRequestPermissionResultListener(this)
                onResult(grantResult == PackageManager.PERMISSION_GRANTED)
            }
        }
        Shizuku.addRequestPermissionResultListener(listener)
        Shizuku.requestPermission(REQ_PERMISSION)
    }

    /** 返回 null 表示成功；否则返回错误描述 */
    fun grabPng(outFile: File): String? {
        val binder = try {
            Shizuku.getBinder()
        } catch (e: Exception) {
            return "Shizuku 未连接：${e.javaClass.simpleName}: ${e.message}"
        }
        if (binder == null || !binder.pingBinder()) {
            return "Shizuku 服务不可用，请重新授权 Shizuku"
        }

        val service = IShizukuService.Stub.asInterface(binder)
        var error = runScreencap(service, outFile.absolutePath)
        if (error == null && outFile.exists() && outFile.length() > 100L) {
            return null
        }

        // 部分 ROM 下 shell 无法直接写 app 私有目录，回退到 /data/local/tmp 再复制回来
        val tmp = File(TMP_PATH)
        error = runScreencap(service, TMP_PATH)
        if (error == null && tmp.exists() && tmp.length() > 100L) {
            return try {
                tmp.copyTo(outFile, overwrite = true)
                runCatching { tmp.delete() }
                null
            } catch (e: Exception) {
                "${e.javaClass.simpleName}: ${e.message}（shell 临时文件不可读）"
            }
        }
        runCatching { outFile.delete() }
        return error ?: "screencap 未生成图片"
    }

    /** Shizuku 已连接且已授权，可以执行 shell 命令 */
    fun shellAvailable(): Boolean = isAuthorized()

    /** 以 shell 身份执行命令并等待退出，返回标准输出；失败返回 null */
    fun execShell(cmd: Array<String>, timeoutMs: Long = 8000): String? {
        val service = try {
            val binder = Shizuku.getBinder()
            if (binder == null || !binder.pingBinder()) return null
            IShizukuService.Stub.asInterface(binder)
        } catch (_: Throwable) {
            return null
        }
        var proc: IRemoteProcess? = null
        return try {
            proc = service.newProcess(cmd, null, null) ?: return null
            val out = StringBuilder()
            val outThread = Thread {
                try {
                    val fd = proc.inputStream
                    if (fd != null) {
                        ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().use { reader ->
                            reader.forEachLine { out.append(it).append('\n') }
                        }
                    }
                } catch (_: Throwable) {
                }
            }
            outThread.start()
            proc.waitFor()
            outThread.join(1000)
            if (out.isNotEmpty()) out.toString() else null
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { proc?.destroy() }
        }
    }

    /** 通过 dumpsys 读取当前前台应用包名（优先 mResumedActivity，回退 mCurrentFocus） */
    fun foregroundPackage(): String? {
        val resumed = execShell(arrayOf("dumpsys", "activity", "activities"))
        if (resumed != null) {
            for (line in resumed.lineSequence()) {
                val m = Regex("ResumedActivity[^\\n]*u0\\s+(\\S+)/").find(line)
                if (m != null) return m.groupValues[1]
            }
        }
        val focus = execShell(arrayOf("dumpsys", "window", "windows"))
        if (focus != null) {
            for (line in focus.lineSequence()) {
                val m = Regex("mCurrentFocus[^\\n]*u0\\s+(\\S+)/").find(line)
                if (m != null) return m.groupValues[1]
            }
        }
        return null
    }

    /** 把指定应用切回前台（shell 执行 monkey 启动其主入口），返回是否成功 */
    fun bringToFront(pkg: String): Boolean {
        if (pkg.isBlank()) return false
        return runShell(
            arrayOf("monkey", "-p", pkg, "-c", "android.intent.category.LAUNCHER", "1"),
            timeoutMs = 5000
        )
    }

    /** 以 shell 身份执行命令并等待退出，返回退出码是否为 0 */
    private fun runShell(cmd: Array<String>, timeoutMs: Long = 8000): Boolean {
        val service = try {
            val binder = Shizuku.getBinder()
            if (binder == null || !binder.pingBinder()) return false
            IShizukuService.Stub.asInterface(binder)
        } catch (_: Throwable) {
            return false
        }
        var proc: IRemoteProcess? = null
        return try {
            proc = service.newProcess(cmd, null, null) ?: return false
            proc.waitFor() == 0
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { proc?.destroy() }
        }
    }

    private fun runScreencap(service: IShizukuService, path: String): String? {
        var proc: IRemoteProcess? = null
        return try {
            proc = service.newProcess(arrayOf("screencap", "-p", path), null, null)
                ?: return "Shizuku 未返回进程"
            val err = StringBuilder()
            val errThread = Thread {
                try {
                    val fd = proc.errorStream
                    if (fd != null) {
                        ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().use { reader ->
                            reader.forEachLine { err.append(it).append('\n') }
                        }
                    }
                } catch (_: Throwable) {
                }
            }
            errThread.start()
            val code = proc.waitFor()
            errThread.join(1000)
            val file = File(path)
            when {
                code != 0 -> "screencap 退出码 $code：${err.toString().trim()}"
                !file.exists() || file.length() < 100L -> "screencap 未生成图片：${err.toString().trim()}"
                else -> null
            }
        } catch (e: Exception) {
            "${e.javaClass.simpleName}: ${e.message}"
        } finally {
            runCatching { proc?.destroy() }
        }
    }
}
