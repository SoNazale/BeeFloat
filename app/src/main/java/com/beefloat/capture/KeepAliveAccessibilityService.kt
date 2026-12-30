package com.beefloat.capture

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

/**
 * 保活辅助无障碍服务（空壳）：
 * - 不读取任何屏幕内容（canRetrieveWindowContent=false）
 * - 不处理任何无障碍事件
 * - 仅声明为系统"屏幕朗读"（SelectToSpeakService）同名服务，尝试进入
 *   厂商 ROM 清理加速的豁免名单（参考咔皮记账的拆解结论）
 * - 顺带由 system_server 绑定提升进程优先级
 * 悬浮球恢复由 Shizuku 守护进程负责，本服务不做任何拉起逻辑。
 */
class KeepAliveAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 空实现：不读取、不解析任何界面内容
    }

    override fun onInterrupt() {
    }

    override fun onUnbind(intent: Intent?): Boolean {
        return super.onUnbind(intent)
    }
}
