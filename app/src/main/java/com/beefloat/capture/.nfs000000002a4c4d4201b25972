package com.beefloat.capture

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * 纯保活用通知监听：不读取通知内容，仅借助系统绑定提升进程优先级，
 * 并在抓屏服务掉线时尝试拉起或发恢复通知。
 */
class KeepAliveNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        CaptureService.revive(this)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        CaptureService.revive(this)
    }
}
