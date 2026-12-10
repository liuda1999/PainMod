package com.wangzan101.mika.wake

import android.content.Context
import android.os.Environment
import com.wangzan101.mika.voice.model.VoiceModelEnvironment
import com.wangzan101.mika.voice.ondevice.OnDeviceKws
import java.io.File

/**
 * 唤醒功能的设置与模型解析。模型正式路径走语音包体系(VoicePackCatalog/Store,设置页的语音包卡片
 * 管下载);开发阶段再留一个外部存储目录的兜底(adb 直接 push 进去就能用,不用打包清单)。
 */
object WakeStore {
    private const val PREFS = "wake"
    private const val KEY_ENABLED = "enabled"

    /** catalog.json 里唤醒词模型的包 id */
    const val PACK_ID = "kws-zh-en-3m"

    fun enabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, value).apply()
    }

    /**
     * 解析可用的唤醒模型:先语音包体系(装好了就用),不行再退外部存储的开发目录。
     * 都没有就 null,服务会提示模型未就位。
     */
    fun resolveEngine(context: Context, threads: Int = 2): OnDeviceKws? {
        runCatching {
            val env = VoiceModelEnvironment.get(context)
            val entry = env.voicePackCatalog?.invoke()?.entry(PACK_ID)
            if (entry != null) env.voicePacks?.installedAny(entry)?.let {
                return OnDeviceKws.fromPack(context, it, threads)
            }
        }
        return OnDeviceKws.fromDir(devModelDir(context), threads)
    }

    /** 开发兜底目录:外部存储的 MikaWake/(App 有 MANAGE_EXTERNAL_STORAGE,adb push 进去即可) */
    fun devModelDir(context: Context): File {
        val primary = File(Environment.getExternalStorageDirectory(), "MikaWake")
        if (primary.isDirectory) return primary
        val own = File(context.getExternalFilesDir(null), "wake")
        if (own.isDirectory) return own
        return primary
    }
}
