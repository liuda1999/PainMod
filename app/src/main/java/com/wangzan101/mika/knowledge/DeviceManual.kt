package com.wangzan101.mika.knowledge

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Vibrator
import android.provider.Settings
import android.util.Log
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 设备执行手册(2026-12-09 用户要求):安装启动后**强制**给自己做环境体检,写成
 * 分节的详细本机操作手册,注入任务提示词靠前位置。核心约束:
 * - 每个章节有独立时间戳——所有事实都可能过期,章节级标记新旧;
 * - 手册随实际变动增量更新:AI 装了/卸了应用,应用章节立即重采并只刷新该章时间戳
 *   (经 PACKAGE_ADDED/REMOVED/REPLACED 广播),其他章节不动;
 * - 无障碍能力逐项自检(模拟点击手势/OCR 图像文字识别/屏幕朗读 TTS/声音调整/
 *   震动/亮度显示),智能体动手前知道自己能做什么。
 * 纯代码采集,零模型成本;shell 未就绪也允许先采(API 部分),shell 可用后补全。
 */
@Serializable
data class ManualSection(val name: String, val updatedAtMs: Long, val content: String)

@Serializable
data class MediaDir(val dir: String, val note: String, val samples: List<String> = emptyList())

/** 系统设置的可写性探测与当前显示状态(用户 2026-12-09:智能体要能任意调整「设置」里的内容)。 */
@Serializable
data class SettingsChecks(
    val settingsPutWorks: Boolean = false,
    val mediaVolumeCli: Boolean? = null,
    val stayOnPlugged: String? = null,
    val nightMode: Boolean? = null,
    val autoBrightness: Boolean? = null,
    val screenOffTimeoutMs: Long? = null,
    val checkedAtMs: Long = 0,
)

/** 显示环境自适配的执行记录(一次性动作+时间戳;壁纸纯色/充电常亮/浅色模式)。 */
@Serializable
data class DisplayTuning(
    val wallpaperSet: Boolean = false,
    val stayOnSet: Boolean = false,
    val lightModeSet: Boolean = false,
    val timeoutRaised: Boolean = false,
    val doneAtMs: Long = 0,
)

@Serializable
data class DeviceFacts(
    val deviceLabel: String,
    val androidVersion: String,
    val osOverlay: String? = null,
    val defaultBrowser: String? = null,
    val galleryPackage: String? = null,
    val screenResolution: String? = null,
    val timezone: String? = null,
    val thirdPartyAppCount: Int = 0,
    val appFingerprint: String,
    val mediaDirs: List<MediaDir> = emptyList(),
    val shellReady: Boolean = false,
    val a11yReady: Boolean = false,
    val caps: CapabilityChecks? = null,
    val settings: SettingsChecks? = null,
    val tuning: DisplayTuning? = null,
    val collectedAtMs: Long,
)

/** 手册的分节存储;md 是渲染结果,quickRef 从 md 标记段提取。version 是手册内容版本(见 [DeviceManualStore.MANUAL_VERSION])。 */
@Serializable
data class ManualState(
    val appFingerprint: String = "",
    val sections: List<ManualSection> = emptyList(),
    val version: String = "",
)

/** 无障碍与环境能力自检结果(六项,全部实测)。 */
@Serializable
data class CapabilityChecks(
    val gesture: Boolean = false,
    val ocrReady: Boolean = false,
    val ttsEngine: String? = null,
    val volume: String? = null,
    val vibrator: Boolean = false,
    val brightness: String? = null,
    val checkedAtMs: Long = 0,
) {
    fun lines(): List<String> = listOf(
        "- 模拟实操(点击/滑动手势): ${if (gesture) "可用(无障碍手势能力已授权)" else "不可用——无障碍服务缺手势能力或未连接,点击类任务将失败"}",
        "- 图像文字识别(OCR): ${if (ocrReady) "可用(MLKit 中文识别)" else "不可用——识别不到文字时只能依赖元素树"}",
        "- 屏幕朗读(TTS): ${ttsEngine?.let { "可用(默认引擎 $it)" } ?: "未检测到默认 TTS 引擎——语音朗读回复将失败"}",
        "- 声音调整: ${volume ?: "未采集"}(可按任务静音/恢复目标应用的声音)",
        "- 震动: ${if (vibrator) "可用" else "不可用"}",
        "- 显示(亮度可调范围): ${brightness ?: "未采集"}",
    )
}

class DeviceManualStore(private val dir: File) {
    private val stateFile = File(dir, "device-manual.json")
    private val mdFile = File(dir, "device-manual.md")

    /** 体检阶段(2026-12-14 用户要求):首次启动给「体检中,请稍候/完成」提示用。 */
    enum class ManualPhase { NotStarted, Running, Done, Failed }

    private val _phase = kotlinx.coroutines.flow.MutableStateFlow(
        if (mdFile.exists()) ManualPhase.Done else ManualPhase.NotStarted,
    )
    /** 界面据此显示体检等待卡;完成时带节数。 */
    val phase: kotlinx.coroutines.flow.StateFlow<ManualPhase> = _phase.asStateFlow()

    /** 本进程这次体检实际跑了(完成提示只在这时短暂显示)。 */
    @Volatile var surveyedThisProcess: Boolean = false
        private set

    /** 手册章节数;还没生成时为 0。 */
    @Synchronized fun sectionCount(): Int = runCatching { readState().sections.size }.getOrDefault(0)

    /**
     * 界面可见的体检入口:包住 [ensureFresh] 设置阶段;失败不抛(界面显示可重试)。
     * [showBanner]=false 时静默增量。2026-12-15 用户要求:手册只在安装后首次体检时走「体检中→完成」
     * 流程([needsFullSurvey] 为假——已生成且版本/指纹未变——时秒回 Done,首页不再出现体检横幅);
     * 应用/媒体等变化走各节增量更新,shell 就绪后的补采由调用方静默进行。
     */
    suspend fun survey(context: Context, runCommand: com.wangzan101.mika.core.device.shell.ShellCommandRunner? = null, showBanner: Boolean = true) {
        if (!needsFullSurvey(context)) {
            surveyedThisProcess = true
            _phase.value = ManualPhase.Done
            return
        }
        if (showBanner) _phase.value = ManualPhase.Running
        try {
            ensureFresh(context, runCommand)
            surveyedThisProcess = true
            _phase.value = ManualPhase.Done
            if (showBanner) Log.i(TAG, "device survey finished: ${sectionCount()} sections")
        } catch (e: Exception) {
            Log.w(TAG, "device survey failed", e)
            if (showBanner) _phase.value = ManualPhase.Failed
        }
    }

    /** 已生成过手册且应用指纹/手册版本都没变:无需再走体检流程(增量刷新照常进行)。 */
    private fun needsFullSurvey(context: Context): Boolean {
        val state = readState()
        if (state.sections.isEmpty() || state.version != MANUAL_VERSION) return true
        if (state.appFingerprint != appFingerprint(context)) return true
        return state.sections.firstOrNull { it.name == SECTION_MEDIA }?.content?.contains("未采集") == true
    }

    @Synchronized
    private fun readState(): ManualState = runCatching {
        if (!stateFile.exists()) return ManualState()
        Json.decodeFromString(ManualState.serializer(), stateFile.readText())
    }.getOrDefault(ManualState())

    @Synchronized
    private fun writeState(state: ManualState, facts: DeviceFacts? = null) {
        dir.mkdirs()
        atomic(stateFile, Json.encodeToString(ManualState.serializer(), state))
        atomic(mdFile, render(state, facts ?: readFacts()))
        if (facts != null) atomic(factsFile, Json.encodeToString(DeviceFacts.serializer(), facts))
    }

    private val factsFile = File(dir, "device-facts.json")
    private fun readFacts(): DeviceFacts? = runCatching {
        if (!factsFile.exists()) return null
        Json.decodeFromString(DeviceFacts.serializer(), factsFile.readText())
    }.getOrNull()

    private fun atomic(f: File, text: String) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) {
            f.writeText(text)
            tmp.delete()
        }
    }

    /** 注入任务系统提示词的速查段;手册还没生成时为 null(该任务不带,不影响运行)。 */
    @Synchronized fun quickRef(): String? = runCatching {
        if (!mdFile.exists()) return null
        val text = mdFile.readText()
        val start = text.indexOf(QUICK_START)
        val end = text.indexOf(QUICK_END)
        if (start < 0 || end <= start) return null
        text.substring(start + QUICK_START.length, end).trim().takeIf { it.isNotEmpty() }
    }.getOrNull()

    fun section(name: String): ManualSection? = readState().sections.firstOrNull { it.name == name }

    /**
     * 强制体检:缺失的章节补上,过时的(apps 指纹变化/media 之前没采到而现在 shell 可用/
     * device 节缺市场名——启动早期 shell 未就绪时 getprop 失败)重采对应章节并只刷它的时间戳。
     * 启动协程与 shell 首就绪都会调;shell 不在也能先采 API 部分。
     */
    suspend fun ensureFresh(context: Context, runCommand: com.wangzan101.mika.core.device.shell.ShellCommandRunner? = null) {
        val fingerprint = appFingerprint(context)
        val state = readState()
        val has = { name: String -> state.sections.firstOrNull { it.name == name } }
        val shellNow = runCommand != null || runCatching { phoneShellReady(context) }.getOrDefault(false)
        val apps = has(SECTION_APPS)
        val media = has(SECTION_MEDIA)
        val caps = has(SECTION_CAPS)
        val device = has(SECTION_DEVICE)
        val usage = has(SECTION_USAGE)
        // 问题 A(用户实测 2026-12-10):手册内容版本不匹配(装了新 APK,手册模板/指引升级过)→ 全量重采。
        // 否则增量机制下旧手册的 settings 等节永远不刷新,新写的音量/CLI 指引根本进不了设备上的手册——
        // 智能体第一次调音量只会凭直觉走死路(phone_press_key/input keyevent),失败一次后才自己摸索成功。
        val versionStale = state.version != MANUAL_VERSION
        val complete = device != null && apps != null && media != null && caps != null && usage != null &&
            has(SECTION_SETTINGS) != null && has(SECTION_SELFTUNE) != null &&
            state.appFingerprint == fingerprint && media.content.contains("未采集").not()
        // device 节在 shell 未就绪时拿不到市场名(只剩 Build.MODEL),shell 就绪后单独补采该节
        // 通用判定(2026-12-15):按当前 facts 重新渲染对比已存内容;品牌白名单扩到荣耀等常见厂商——
        // 此前荣耀(HONOR)机型不在名单里,每次启动都被误判为未采到市场名,device 节反复重刷。
        val factsNow = readFacts()
        val deviceFresh = device != null && factsNow != null && device.content == DeviceSurveyor.renderDevice(factsNow)
        val knownBrand = listOf("Redmi", "Xiaomi", "Pixel", "HUAWEI", "HONOR", "荣耀", "OnePlus", "OPPO", "vivo", "SAMSUNG", "Samsung", "realme", "Meizu")
            .any { device?.content?.contains(it) == true }
        val staleDevice = shellNow && !deviceFresh && !knownBrand
        // settings 节在 shell 未就绪时没做可写性探测,shell 就绪后需全量重采一次
        val staleSettings = shellNow && readFacts()?.settings?.settingsPutWorks != true
        if (complete && !staleDevice && !staleSettings && !versionStale) return
        // shell 可用时先执行显示环境自适配(一次性;已在 facts 记录过的不再做),再采集——
        // 这样 settings 节采到的 stay_on/night 等反映的是自适配后的真实状态
        val tuning = if (shellNow && readFacts()?.tuning?.doneAtMs?.takeIf { it > 0 } == null) {
            runCatching { applyDisplayTuning(context, runCommand) }.getOrNull()
        } else readFacts()?.tuning
        val facts = DeviceSurveyor.collect(context, runCommand, fingerprint).copy(tuning = tuning)
        writeFacts(facts)
        val now = System.currentTimeMillis()
        if (complete && staleDevice && !staleSettings && device != null) {
            val deviceContent = DeviceSurveyor.renderDevice(facts)
            if (deviceContent != device.content) {
                val sections = state.sections.map {
                    if (it.name == SECTION_DEVICE) ManualSection(SECTION_DEVICE, now, deviceContent) else it
                }
                writeState(ManualState(state.appFingerprint, sections, MANUAL_VERSION), facts)
                Log.i(TAG, "device section refreshed (market name now available)")
                return
            }
            return
        }
        val sections = buildList {
            add(ManualSection(SECTION_DEVICE, now, DeviceSurveyor.renderDevice(facts)))
            add(ManualSection(SECTION_APPS, now, DeviceSurveyor.renderApps(facts)))
            add(ManualSection(SECTION_MEDIA, now, DeviceSurveyor.renderMedia(facts)))
            add(ManualSection(SECTION_CAPS, now, facts.caps?.let { DeviceSurveyor.renderCaps(it) } ?: "能力自检未完成"))
            add(ManualSection(SECTION_SETTINGS, now, DeviceSurveyor.renderSettings(facts)))
            add(ManualSection(SECTION_SELFTUNE, now, DeviceSurveyor.renderSelftune(tuning)))
            add(ManualSection(SECTION_USAGE, now, DeviceSurveyor.renderUsage()))
        }
        writeState(ManualState(fingerprint, sections, MANUAL_VERSION), facts)
        Log.i(TAG, "device manual refreshed: ${facts.deviceLabel}, apps=${facts.thirdPartyAppCount}, shell=${facts.shellReady}")
    }

    /** 应用装/卸广播触发的增量更新:只重采 apps 章节并刷新它的时间戳,其余章节不动。 */
    @Synchronized fun refreshAppsSection(context: Context) {
        val state = readState()
        val fingerprint = appFingerprint(context)
        val now = System.currentTimeMillis()
        // 浏览器/相册的包名也可能随安装变化,一并重采;媒体结构不变,别的章节不动
        val browser = runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.example.com"))
            context.packageManager.resolveActivity(intent, 0)?.activityInfo?.packageName?.takeIf { it != "android" }
        }.getOrNull()
        val count = runCatching {
            context.packageManager.getInstalledPackages(0).count { it.applicationInfo?.flags?.and(android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0 }
        }.getOrDefault(0)
        val gallery = DeviceSurveyor.knownGallery(context)
        val content = DeviceSurveyor.renderAppsFromParts(browser, gallery, count, fingerprint)
        val sections = state.sections.map { if (it.name == SECTION_APPS) ManualSection(SECTION_APPS, now, content) else it }
            .ifEmpty { listOf(ManualSection(SECTION_APPS, now, content)) }
        // 版本沿用 state 的(只刷 apps 节不升版本;版本不匹配的全量重采由 ensureFresh 负责)
        writeState(ManualState(fingerprint, sections, state.version), readFacts())
        Log.i(TAG, "apps section refreshed on package event")
    }

    private fun writeFacts(facts: DeviceFacts) {
        dir.mkdirs()
        atomic(factsFile, Json.encodeToString(DeviceFacts.serializer(), facts))
    }

    /**
     * 显示环境自适配(用户 2026-12-09:桌面背景/显示模式调整到智能体最适合操作的状态):
     * - 壁纸设为纯色深灰:截图 OCR 的背景对比度稳定,桌面图标文字识别不再受花哨壁纸干扰;
     * - 接通电源时常亮(stay_on_while_plugged_in=7):插电测试机上任务/对话永不熄屏,拔电恢复原策略;
     * - 浅色模式:黑字白底,元素树与 OCR 都更稳;
     * 一次性执行,结果记入手册「已执行的自适配」节(时间戳);字体大小与图标布局不自动改(风险大,P2 派实操任务)。
     */
    suspend fun applyDisplayTuning(context: Context, runCommand: com.wangzan101.mika.core.device.shell.ShellCommandRunner?): DisplayTuning {
        suspend fun shell(cmd: String): Boolean = runCatching {
            runCommand?.exec(cmd)?.replace("\r", "")?.trim() != null
        }.getOrDefault(false)
        val wallpaper = runCatching {
            val wm = android.app.WallpaperManager.getInstance(context)
            val size = wm.desiredMinimumWidth.coerceAtLeast(720) to wm.desiredMinimumHeight.coerceAtLeast(1280)
            val bmp = android.graphics.Bitmap.createBitmap(size.first, size.second, android.graphics.Bitmap.Config.ARGB_8888)
            bmp.eraseColor(0xFF1A1A1A.toInt())
            wm.setBitmap(bmp)
            bmp.recycle()
            true
        }.getOrDefault(false)
        val stayOn = shell("settings put global stay_on_while_plugged_in 7")
        val light = shell("cmd uimode night no")
        return DisplayTuning(wallpaper, stayOn, light, timeoutRaised = false, doneAtMs = System.currentTimeMillis())
    }

    private fun phoneShellReady(context: Context): Boolean =
        (context.applicationContext as? com.wangzan101.mika.MikaApp)?.let { app ->
            runCatching { app.phone.hub.shell.value != null }.getOrDefault(false)
        } == true

    companion object {
        private const val TAG = "MikaDeviceManual"

        /**
         * 手册内容版本(问题 A,2026-12-10):手册模板/指引在代码里升级时**必须递增**——
         * 设备上的手册是持久化文件,增量机制只在装/卸应用时刷 apps 节,版本不匹配才会全量重采,
         * 否则新写的指引(settings 结构/音量 CLI 等)永远进不了旧手册。
         */
        const val MANUAL_VERSION = "2026-12-23-a"

        internal const val QUICK_START = "<!--quick-ref-start-->"
        internal const val QUICK_END = "<!--quick-ref-end-->"
        internal const val SECTION_DEVICE = "device"
        internal const val SECTION_APPS = "apps"
        internal const val SECTION_MEDIA = "media"
        internal const val SECTION_CAPS = "capabilities"
        internal const val SECTION_SETTINGS = "settings"
        internal const val SECTION_SELFTUNE = "selftune"
        internal const val SECTION_USAGE = "usage"

        /** 应用清单指纹:装/卸应用后变化,触发 apps 章节增量重采。 */
        fun appFingerprint(context: Context): String {
            val names = runCatching {
                context.packageManager.getInstalledPackages(0).map { it.packageName }.sorted()
            }.getOrDefault(emptyList())
            val digest = MessageDigest.getInstance("SHA-256").digest(names.joinToString("\n").toByteArray())
            return names.size.toString(16) + "-" + digest.take(8).joinToString("") { "%02x".format(it) }
        }

        /** 渲染手册全文:每节标题带自己的更新时间戳;quick-ref 标记段嵌在最前。 */
        fun render(state: ManualState, facts: DeviceFacts?): String {
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
            fun at(ms: Long) = fmt.format(Date(ms))
            val quick = buildString {
                appendLine("## 这台设备的速查(各节都有采集时间,过期先重验)")
                state.sections.firstOrNull { it.name == SECTION_DEVICE }?.content?.let { appendLine(it) }
                state.sections.firstOrNull { it.name == SECTION_APPS }?.content?.let { appendLine(it) }
                state.sections.firstOrNull { it.name == SECTION_CAPS }?.content?.let { c ->
                    c.lines().take(3).forEach { appendLine(it) }
                }
                state.sections.firstOrNull { it.name == SECTION_SETTINGS }?.content?.lines()
                    ?.firstOrNull()?.let { appendLine(it) }
                appendLine("- 调音量: shell `media volume --stream 3 --set 0~15`(3=媒体;音量键 KEYCODE_VOLUME_* 被禁,别试);设置页跳转与 CLI 全集见「系统设置能力矩阵」节。")
                state.sections.firstOrNull { it.name == SECTION_SELFTUNE }?.content?.lines()
                    ?.filter { it.contains("已设") }?.take(2)?.forEach { appendLine(it) }
                appendLine("- 找不到目标时:先对照本速查的包名/路径换入口,不要原地反复重试;两次仍失败就换路线或如实 end_not_done,绝不等待用户动手。")
                appendLine("- 各节时间戳见下方章节标题;与实际屏幕不符时以实际屏幕为准,重新 observe 后继续。")
            }
            return buildString {
                appendLine("# 这台设备的执行手册(章节独立更新,标题即该节时间戳)")
                appendLine()
                // 整册生成/最近一次全量更新的时间戳(2026-12-15 用户要求):安装后首次体检生成并保存,
                // 之后仅变化的章节单独刷新自己的时间戳,这里的时间只在全量重采时变化。
                appendLine("_生成于 ${at(state.sections.maxOfOrNull { it.updatedAtMs } ?: 0L)};应用或媒体变化只增量更新对应章节,其余保持原样。_")
                appendLine()
                appendLine(QUICK_START)
                appendLine(quick.trim())
                appendLine(QUICK_END)
                appendLine()
                state.sections.forEach { s ->
                    val title = when (s.name) {
                        SECTION_DEVICE -> "设备与系统"
                        SECTION_APPS -> "应用清单与默认应用"
                        SECTION_MEDIA -> "媒体与文件路径"
                        SECTION_CAPS -> "无障碍与环境能力自检"
                        SECTION_SETTINGS -> "系统设置能力矩阵"
                        SECTION_SELFTUNE -> "已执行的显示自适配"
                        SECTION_USAGE -> "使用规则"
                        else -> s.name
                    }
                    appendLine("## $title(更新于 ${at(s.updatedAtMs)})")
                    appendLine(s.content)
                    appendLine()
                }
            }
        }
    }
}

/**
 * 应用装/卸/替换广播:手册的应用章节增量更新(每章节独立时间戳的要求)。
 * 这些是受保护的系统广播,manifest 注册 + exported 即可收到;只在本进程活着时收,
 * 不活跃时由下次启动/任务开工的 ensureFresh 兜底(指纹比对补采)。
 */
class PackageEventsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_REMOVED, Intent.ACTION_PACKAGE_REPLACED -> Unit
            else -> return
        }
        val pending = goAsync()
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            try {
                (context.applicationContext as? com.wangzan101.mika.MikaApp)?.deviceManual?.refreshAppsSection(context)
            } catch (e: Exception) {
                Log.w("MikaDeviceManual", "package event refresh failed", e)
            } finally {
                pending.finish()
            }
        }
    }
}

/** 体检采集:android API 优先,shell 只补 API 拿不到的(媒体目录、系统属性)。任何一条失败只缺那一条。 */
object DeviceSurveyor {
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())

    internal fun knownGallery(context: Context): String? = listOf(
        "com.miui.gallery", "com.google.android.apps.photos", "com.sec.android.gallery3d", "com.oppo.gallery3d",
    ).firstOrNull { known ->
        runCatching { context.packageManager.getPackageInfo(known, 0) }.isSuccess
    }

    suspend fun collect(
        context: Context,
        runCommand: com.wangzan101.mika.core.device.shell.ShellCommandRunner?,
        fingerprint: String,
    ): DeviceFacts {
        suspend fun shell(cmd: String): String? = runCatching {
            runCommand?.exec(cmd)?.replace("\r", "")?.trim()?.take(4000)
        }.getOrNull()?.takeIf { it.isNotBlank() }
        suspend fun lines(cmd: String, max: Int): List<String> =
            runCatching { runCommand?.exec(cmd)?.replace("\r", "")?.trim() }.getOrNull()
                ?.lineSequence()?.map { it.trim() }?.filter { it.isNotBlank() }?.take(max)?.toList()
                .orEmpty()

        val market = shell("getprop ro.product.marketname").orEmpty().ifBlank {
            shell("getprop ro.vendor.product.marketname").orEmpty().ifBlank { Build.MODEL }
        }
        val deviceLabel = listOf(market.ifBlank { Build.MANUFACTURER }, Build.MODEL.takeIf { it != market } ?: "")
            .filter { it.isNotBlank() }.distinct().joinToString(" ")

        val browser = runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.example.com"))
            context.packageManager.resolveActivity(intent, 0)?.activityInfo?.packageName?.takeIf { it != "android" }
        }.getOrNull() ?: shell("cmd package resolve-activity --brief -c android.intent.category.BROWSABLE https://www.example.com")
            ?.lineSequence()?.lastOrNull { it.contains("/") }?.substringBefore("/")

        val gallery = knownGallery(context)

        val shotsDir = listOf("/sdcard/DCIM/Screenshots", "/sdcard/Pictures/Screenshots")
            .firstOrNull { dir -> shell("ls -1t $dir 2>/dev/null")?.isNotBlank() == true }

        val mediaDirs = buildList {
            shotsDir?.let { add(MediaDir(it, "截图(MIUI 相册在「影集 › 截图」)", lines("ls -1t $it 2>/dev/null", 3))) }
            add(MediaDir("/sdcard/DCIM/Camera", "相机照片", lines("ls -1t /sdcard/DCIM/Camera 2>/dev/null", 3)))
            add(MediaDir("/sdcard/DCIM", "DCIM 根目录(相册「影集」多按它分组)", lines("ls -1 /sdcard/DCIM 2>/dev/null", 10)))
            add(MediaDir("/sdcard/Pictures", "图片根目录", lines("ls -1 /sdcard/Pictures 2>/dev/null", 8)))
            add(MediaDir("/sdcard/Download", "下载", lines("ls -1 /sdcard/Download 2>/dev/null", 5)))
        }.filter { it.samples.isNotEmpty() }

        val a11yReady = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                ?.contains(context.packageName) == true
        }.getOrDefault(false)
        val shellReady = shell("echo ok") == "ok"

        // 系统设置可写性实测(shell uid 带 WRITE_SECURE_SETTINGS,绝大多数 settings 键可写):
        // 写一个无害键再读回验证;顺手采集显示相关的当前状态。
        val nightMode = runCatching {
            Settings.System.getString(context.contentResolver, "ui_night_mode")?.toIntOrNull()
                ?.let { it == 2 } // UiModeManager.MODE_NIGHT_YES = 2
        }.getOrNull()
        val stayOn = shell("settings get global stay_on_while_plugged_in")
        val timeout = shell("settings get system screen_off_timeout")?.toLongOrNull()
        val autoB = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE) ==
                Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
        }.getOrNull()
        val probeKey = "mika_probe_write"
        // 注意:settings put/delete 成功时输出是空串,不能走过滤空输出的 shell() helper,直接 exec 判定
        val settingsPutWorks = if (shellReady && runCommand != null) runCatching {
            runCommand.exec("settings put system $probeKey 1")
            runCommand.exec("settings get system $probeKey").trim() == "1" &&
                runCatching { runCommand.exec("settings delete system $probeKey") }.isSuccess
        }.getOrDefault(false) else false
        // 音量 CLI 自检(问题 3,用户实测 2026-12-10):media volume 是调音量的正道,
        // 音量键注入(phone_press_key/input keyevent)被按键白名单刻意拒绝;探测 --get 是否可用
        val mediaVolumeCli = if (shellReady && runCommand != null) runCatching {
            val out = runCommand.exec("media volume --stream 3 --get")?.trim().orEmpty()
            out.isNotBlank() && !out.contains("usage", ignoreCase = true) &&
                !out.contains("not found", ignoreCase = true) && !out.contains("error", ignoreCase = true)
        }.getOrDefault(false) else null

        return DeviceFacts(
            deviceLabel = deviceLabel,
            androidVersion = shell("getprop ro.build.version.release") ?: Build.VERSION.RELEASE,
            osOverlay = shell("getprop ro.mi.os.version.name") ?: shell("getprop ro.miui.ui.version.name"),
            defaultBrowser = browser,
            galleryPackage = gallery,
            screenResolution = shell("wm size")?.substringAfter(" "),
            timezone = shell("getprop persist.sys.timezone"),
            thirdPartyAppCount = shell("pm list packages -3 | wc -l")?.trim()?.toIntOrNull()
                ?: runCatching {
                    context.packageManager.getInstalledPackages(0).count { it.applicationInfo?.flags?.and(android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0 }
                }.getOrDefault(0),
            appFingerprint = fingerprint,
            mediaDirs = mediaDirs,
            shellReady = shellReady,
            a11yReady = a11yReady,
            caps = checkCapabilities(context),
            settings = SettingsChecks(
                settingsPutWorks = settingsPutWorks,
                mediaVolumeCli = mediaVolumeCli,
                stayOnPlugged = stayOn,
                nightMode = nightMode,
                autoBrightness = autoB,
                screenOffTimeoutMs = timeout,
                checkedAtMs = System.currentTimeMillis(),
            ),
            collectedAtMs = System.currentTimeMillis(),
        )
    }

    /** 无障碍与环境能力六项自检(用户 2026-12-09 要求:模拟实操/OCR/屏幕朗读/声音/震动/显示)。 */
    fun checkCapabilities(context: Context): CapabilityChecks {
        val gesture = runCatching {
            val svc = ScreenAccessibility.instance.value ?: return@runCatching false
            svc.serviceInfo.capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES != 0
        }.getOrDefault(false) && a11yEnabled(context)
        val ocrReady = runCatching {
            val recognizer = com.google.mlkit.vision.text.TextRecognition.getClient(
                com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions.Builder().build())
            recognizer.close()
            true
        }.getOrDefault(false)
        val ttsEngine = probeTts(context)
        val volume = runCatching {
            val am = context.getSystemService(AudioManager::class.java) ?: return@runCatching null
            "媒体 ${am.getStreamVolume(AudioManager.STREAM_MUSIC)}/${am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)}, " +
                "系统 ${am.getStreamVolume(AudioManager.STREAM_SYSTEM)}/${am.getStreamMaxVolume(AudioManager.STREAM_SYSTEM)}, " +
                "铃响 ${am.getStreamVolume(AudioManager.STREAM_RING)}/${am.getStreamMaxVolume(AudioManager.STREAM_RING)}"
        }.getOrNull()
        val vibrator = runCatching {
            val v = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(android.os.VibratorManager::class.java))?.defaultVibrator
            } else {
                @Suppress("DEPRECATION") context.getSystemService(android.os.Vibrator::class.java)
            }
            v?.hasVibrator() == true
        }.getOrDefault(false)
        val brightness = runCatching {
            val cur = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
            "$cur/255(上限 255;阳光屏机型 HBM 下实际可更高)"
        }.getOrDefault(null)
        return CapabilityChecks(gesture, ocrReady, ttsEngine, volume, vibrator, brightness, System.currentTimeMillis())
    }

    /**
     * 探测默认 TTS 引擎的中文可用性:等初始化回调之后再问 setLanguage。
     * 旧写法 new TextToSpeech(context, null) 后立刻 setLanguage,引擎进程还没连上时 setLanguage 抢先返回 ERROR,
     * 会被误记成「中文缺语言数据」——实际语言数据可能是好的。
     */
    private fun probeTts(context: Context): String? = runCatching {
        val ready = java.util.concurrent.CountDownLatch(1)
        var status = android.speech.tts.TextToSpeech.ERROR
        val tts = android.speech.tts.TextToSpeech(context) { s ->
            status = s
            ready.countDown()
        }
        try {
            // 引擎冷启动要拉起进程,最多等 8 秒;CountDownLatch 保证状态可见
            if (!ready.await(8, java.util.concurrent.TimeUnit.SECONDS)) return "系统语音合成初始化超时"
            if (status != android.speech.tts.TextToSpeech.SUCCESS) return "系统语音合成不可用(初始化失败)"
            val name = runCatching { tts.defaultEngine }.getOrNull()?.takeIf { it.isNotBlank() } ?: "未知引擎"
            val ok = tts.setLanguage(java.util.Locale.SIMPLIFIED_CHINESE).let {
                it == android.speech.tts.TextToSpeech.LANG_AVAILABLE || it == android.speech.tts.TextToSpeech.LANG_COUNTRY_AVAILABLE
            }
            "$name${if (ok) "(中文可用)" else "(中文缺语言数据)"}"
        } finally {
            runCatching { tts.shutdown() }
        }
    }.getOrNull() ?: "系统语音合成不可用(探测失败)"

    private fun a11yEnabled(context: Context): Boolean = runCatching {
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?.contains(context.packageName) == true
    }.getOrDefault(false)

    // ---------- 各章节渲染(每章独立文本,时间戳在组装层) ----------
    internal fun renderDevice(f: DeviceFacts): String {
        val os = listOfNotNull(f.androidVersion.takeIf { it.isNotBlank() }?.let { "Android $it" }, f.osOverlay).joinToString(" · ")
        return listOf(
            "- 设备/系统: ${f.deviceLabel}${if (os.isNotBlank()) " · $os" else ""}${f.screenResolution?.let { " · $it" } ?: ""}",
            f.timezone?.let { "- 时区: $it" },
        ).filterNotNull().joinToString("\n")
    }

    internal fun renderApps(f: DeviceFacts): String = renderAppsFromParts(f.defaultBrowser, f.galleryPackage, f.thirdPartyAppCount, f.appFingerprint)

    internal fun renderAppsFromParts(browser: String?, gallery: String?, count: Int, fingerprint: String): String = buildString {
        appendLine("- 应用清单指纹: $fingerprint(装/卸应用后本节自动重采并刷新时间戳)")
        browser?.let { appendLine("- 默认浏览器: $it (打开网页用它的包名 phone_launch_app,不要猜)") }
        gallery?.let { appendLine("- 相册: $it (删图/找图从这里进)") }
        appendLine("- 三方应用 $count 个;装了/卸了应用后本节时间戳会更新,其余章节保持不变")
    }.trim()

    internal fun renderMedia(f: DeviceFacts): String = buildString {
        f.mediaDirs.forEach { d ->
            appendLine("- ${d.dir}(${d.note}):${d.samples.take(3).joinToString(", ").ifBlank { "(空)" }}")
        }
        // 文件级媒体操作(痛苦模组 D2=A):首选 phone_data_write kind=media_delete 一次闭环;
        // shell 手工路径作备选(工具不可用时)
        appendLine("- 删除媒体(照片/视频/音频/文件通用):首选 `phone_data_write kind=media_delete id=<项id>`——一次完成删 MediaStore 记录+删文件+复查,结果带 recordDeleted/fileDeleted;id 来自 `phone_data_read kind=media`。删除不可逆,会先经语音确认。")
        appendLine("  备选(shell 手工):`content delete --uri content://media/external/images/media/<ID>` 删记录,`rm '<路径>'` 删文件;移动/重命名用 mv,查询用 ls/phone_data_read。")
        appendLine("  UI 备选(前两条都不可用时):phone_launch_app 打开相册(com.miui.gallery),在相册界面里用元素树逐项点选删除。")
    }.ifBlank { "- 媒体目录未采集(shell 未就绪;下次启动或任务开工自动补)" }

    internal fun renderCaps(c: CapabilityChecks): String = c.lines().joinToString("\n") +
        "\n- 能力自检时间: ${fmt.format(Date(c.checkedAtMs))}"

    /**
     * 系统设置能力矩阵:哪些走 shell 快捷命令、哪些走设置页实操、哪些改不了。
     * 问题 3(用户实测 2026-12-10)扩充:调音量正道、settings 三张表结构、
     * 设置页 am start 跳转对照、本机可用 CLI 全集——智能体不再"不知道怎么改设置"。
     */
    internal fun renderSettings(f: DeviceFacts): String {
        val s = f.settings
        return buildString {
            appendLine("- settings 键直写(shell): ${if (s?.settingsPutWorks == true) "可用——绝大多数系统设置可经 settings put/cmd 直改,改完用 settings get 验证" else "未验证(shell 不在时跳过)"}")
            s?.mediaVolumeCli?.let {
                appendLine("- 调音量(首选 phone_set_volume 工具):App 层 AudioManager 直调,不开界面、shell 不在也能用——stream: 0=铃声 1=系统 3=媒体(默认) 4=闹钟 5=通知;volume 直接设档、adjust up|down 步进、都不给就是查询,结果带前后档位。${if (it) "本机 media 命令可用,shell 也可 `media volume --stream N --set 0~15`(边界外值系统自动截断)" else "本机 shell 无 media 命令(实测 inaccessible),调音量一律走 phone_set_volume 工具,不要试 shell"}")
            }
            appendLine("- 音量键是死路:phone_press_key 与 shell input 的 KEYCODE_VOLUME_* 被按键白名单刻意拒绝(整机按键防误触),不要尝试这两条路,调音量只用 media volume 或设置页滑条。")
            appendLine("- settings 三张表: settings get|put|delete|list <system|global|secure>——system 放显示/声音/输入等本地项(screen_off_timeout/screen_brightness_mode),global 放全局项(stay_on_while_plugged_in/蓝牙开关),secure 是敏感表一般只读;不知道键名先 `settings list system`(或 global)全列出来找。")
            appendLine("- 设置页直达(am start -a <action>): android.settings.SETTINGS 总入口 · SOUND_SETTINGS 声音振动 · DISPLAY_SETTINGS 显示 · WIFI_SETTINGS WLAN · BLUETOOTH_SETTINGS 蓝牙 · APPLICATION_SETTINGS 应用管理 · INTERNAL_STORAGE_SETTINGS 存储 · SECURITY_SETTINGS 安全 · DATE_SETTINGS 日期时间。首次执行会收到「改用 phone_launch_app」的提醒属预期,照样执行;高频操作优先 phone_launch_app com.android.settings 再用元素树逐页点。")
            appendLine("- 本机可用 CLI 全集: settings get|put|delete|list · svc wifi|data|bluetooth enable|disable · cmd uimode night yes|no · am start|force-stop · pm list packages|grant · dumpsys audio|battery · content query|insert|delete --uri · wm size|density · media volume。input tap/swipe/keyevent 类会被命令引导拦截,一律改用专用工具(phone_tap/phone_swipe/phone_press_key)。")
            s?.stayOnPlugged?.let { appendLine("- 接电常亮(stay_on_while_plugged_in): $it") }
            s?.nightMode?.let { appendLine("- 深色模式当前: ${if (it) "开" else "关"}(cmd uimode night yes|no 可切)") }
            s?.autoBrightness?.let { appendLine("- 自动亮度: ${if (it) "开(settings put system screen_brightness_mode 0|1 可切)" else "关"}") }
            s?.screenOffTimeoutMs?.let { appendLine("- 息屏超时: ${it / 1000}s(settings put system screen_off_timeout 毫秒)") }
            appendLine("- 设置页实操兜底:任何 shell 改不了的设置项,打开 com.android.settings 用元素树逐页点;MIUI 私有页也在其中。")
            appendLine("- 改不了的:需要密码/指纹确认的设置页、企业策略锁定的项——改不了就如实报告,不要反复重试。")
            appendLine("- 常用快捷命令:svc wifi enable|disable · svc data enable|disable · svc bluetooth enable|disable · cmd uimode night yes|no · settings put system screen_brightness N · media volume --stream 3 --set N")
        }.trim()
    }

    internal fun renderSelftune(t: DisplayTuning?): String {
        if (t == null || t.doneAtMs == 0L) return "自适配尚未执行(shell 未就绪;下次启动自动执行)"
        return buildString {
            appendLine("- 壁纸 → 纯色深灰(截图 OCR 背景稳定): ${if (t.wallpaperSet) "已设" else "失败"}")
            appendLine("- 接电常亮 stay_on_while_plugged_in=7: ${if (t.stayOnSet) "已设(插电时任务/对话不熄屏)" else "失败"}")
            appendLine("- 浅色模式(cmd uimode night no): ${if (t.lightModeSet) "已设" else "失败"}")
            appendLine("- 字体大小/桌面图标布局:未自动改(风险项;待派实操任务整理,记 P2)")
            appendLine("- 自适配执行时间: ${fmt.format(Date(t.doneAtMs))};执行一次不重复(重装后重新体检时再评估)")
        }.trim()
    }

    internal fun renderUsage(): String = listOf(
        "1. 速查是快照:与实际屏幕不符时,以 phone_observe 的实际为准,重新探索后继续。",
        "2. 每个章节标题就是它的时间戳;过了很久的事实(尤其应用清单/媒体路径)先重验再用。",
        "3. 装了/卸了应用会自动刷新「应用清单」章节;系统结构大变可派体检任务全量重采。",
        "4. 找不到目标先对照本手册的包名/路径换入口;两次仍失败就换路线或如实 end_not_done,绝不等待用户动手。",
        "5. 能力自检说不某项不可用时,别尝试依赖它的路线(如无手势能力就别规划纯手势点击)。",
    ).joinToString("\n")
}
