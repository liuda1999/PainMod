package com.wangzan101.mika.voiceprint

import android.content.Context

/**
 * 声纹监听的开关与阈值。常驻监听默认开:被动服务随应用启动自动加载、常驻后台、始终等待触发
 * (与唤醒词共用同一常驻服务,任一路命中都进免提对话);用户在设置里显式关掉才停。
 * 还没录入声纹时验证一律返回 NotEnrolled,静默不触发,录入后自动生效。
 * 阈值交给 [VoiceprintManager.threshold],这里只存用户改过的值。
 */
object VoiceprintPrefs {
    private const val PREFS = "voiceprint"
    private const val KEY_LISTEN = "listen_enabled"
    private const val KEY_THRESHOLD = "verify_threshold"

    /** 注册页正在录模板:进程内标志,监听循环见到就暂停声纹判定,避免把注册语音当成验证触发。 */
    @Volatile
    var recordingPaused: Boolean = false
        private set

    /** 注册录音开始/结束:挂起或恢复监听侧的声纹判定。 */
    fun setRecordingPaused(value: Boolean) {
        recordingPaused = value
    }

    /** 常驻监听开关(默认开:随应用启动自动加载,始终等待触发)。 */
    fun listen(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_LISTEN, true)

    fun setListen(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_LISTEN, value).commit()
    }

    /** 用户校准过的阈值;没改过返回 null(用 [VoiceprintManager.DEFAULT_THRESHOLD])。 */
    fun threshold(context: Context): Float? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).takeIf { it.contains(KEY_THRESHOLD) }
            ?.getFloat(KEY_THRESHOLD, VoiceprintManager.DEFAULT_THRESHOLD)

    fun setThreshold(context: Context, value: Float) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putFloat(KEY_THRESHOLD, value).commit()
    }
}
