package com.wangzan101.mika.wake

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 开机自启:手机重启后自动恢复唤醒监听与模型预加载(MikaApp.onCreate 的预加载协程
 * 会在进程拉起时跑)。RECEIVE_BOOT_COMPLETED 权限已声明;HyperOS 上用户还需在
 * 「自启动管理」里允许本应用(保活四件套之一)。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            WakeService.ensureStarted(context)
        }
    }
}
