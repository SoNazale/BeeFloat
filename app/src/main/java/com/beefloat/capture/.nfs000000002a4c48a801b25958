package com.beefloat.capture

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * 纯保活用无障碍服务：不读取屏幕内容（canRetrieveWindowContent=false），
 * 仅借助系统绑定提升进程优先级，并在抓屏服务掉线时尝试拉起或发恢复通知。
 */
class KeepAliveAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        CaptureService.revive(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        CaptureService.revive(this)
    }

    override fun onInterrupt() {}
}
