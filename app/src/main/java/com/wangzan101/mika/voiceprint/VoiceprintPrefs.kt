package com.wangzan101.mika.voiceprint

import android.content.Context

/**
 * 声纹监听的开关与阈值。开关默认关:常驻持麦耗电且敏感,用户在设置里显式打开才生效;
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

    /** 常驻监听开关(默认关)。 */
    fun listen(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_LISTEN, false)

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
