package com.beefloat.capture

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle

/**
 * 透明跳板：悬浮球被系统强杀后，Shizuku 守护进程以 shell 身份拉起此页
 * （shell 可启动处于 stopped 状态的应用），本页随即在后台启动悬浮球
 * 服务并立即 finish——透明主题 + 无动画，用户全程无页面感知，
 * 悬浮球直接恢复。
 */
class GuardTrampoline : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val svc = Intent(this, CaptureService::class.java)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svc)
            } else {
                startService(svc)
            }
        } catch (_: Exception) {
        }
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
