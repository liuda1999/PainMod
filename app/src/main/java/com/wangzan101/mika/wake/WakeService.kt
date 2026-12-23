package com.wangzan101.mika.wake

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import com.wangzan101.mika.enterForeground
import com.wangzan101.mika.ui.MainActivity
import com.wangzan101.mika.voice.ondevice.OnDeviceKws
import com.wangzan101.mika.voice.PcmRecorder
import com.wangzan101.mika.voiceprint.VoiceprintGate
import com.wangzan101.mika.voiceprint.VoiceprintManager
import com.wangzan101.mika.voiceprint.VoiceprintPrefs
import com.wangzan101.mika.voiceprint.VerifyResult
import com.wangzan101.mika.voiceprint.toFloatArray
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 唤醒词前台服务:常驻监听麦克风,说出唤醒词(默认「爱丽丝」)就自动进入语音通话。
 * 模型经 [WakeStore.resolveEngine] 解析:语音包体系优先,开发目录兜底。
 *
 * 生命周期:MainActivity onResume 时经 [ensureStarted] 拉起(Android 14+ 麦克风型前台服务
 * 只能在前台起;开机自启被系统禁止,重启手机后打开一次 App 即可恢复)。
 *
 * 与通话互斥:语音通话接走麦克风时系统会把这里静音([PcmRecorder.silenced]),
 * 看到静音就释放录音,等它解除后自动重开——单循环自愈,麦克风忙/被占/恢复都走同一条路。
 *
 * 命中动作:亮屏 + 弹「灵动岛」式对话浮层([WakeConversation]),免提开始语音对话,不跳转应用。
 */
class WakeService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val conversation = WakeConversation(this, CoroutineScope(SupervisorJob() + Dispatchers.Default))
    private var recorder: PcmRecorder? = null
    /** 监听循环的引擎槽(引擎与配置版本绑定);服务收场时从这里关。 */
    private var slots: WakeEngineSlot<OnDeviceKws>? = null
    private var chunksJob: kotlinx.coroutines.Job? = null
    /** 进前台的重试协程:重试期间再收到 onStartCommand(如 onResume 的补拉)就取消它并立即重试。 */
    private var promoteJob: kotlinx.coroutines.Job? = null
    private var lastTrigger = 0L
    /** 录音连续失败计数(自愈重试);恢复成功清零。 */
    private var micFails = 0
    /** 「麦克风被限制」通知只发一次,恢复后重置。 */
    private var micFailNotified = false

    /** 声纹监听:段检测器与上次触发时刻;开关在 [VoiceprintPrefs],与唤醒词并行判定。 */
    private var voiceprintGate: VoiceprintGate? = null
    private var lastVoiceprintTrigger = 0L
    /** 声纹模型没就位时只提示一次,恢复后重置。 */
    private var vpMissingNotified = false

    /** 引擎是否已就位;前台通知按它说「在听」还是「待就绪」,不谎报。 */
    @Volatile private var speechReady = false

    private fun setSpeechReady(value: Boolean) {
        if (speechReady == value) return
        speechReady = value
        runCatching {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
        }
    }

    /** 唤醒语音就绪状态(2026-12-15 荣耀实测):首页横幅据此主动提示下载语音包,不再只靠通知。
     *  流本体在 [Companion]——首页(HUD)需要用类引用直接读,不能挂在服务实例上。 */
    enum class Readiness { Ready, MissingModel, MicDenied }

    /** 唤醒预缓冲(T2.1,问题 6):喂 KWS 的 chunk 环形副本,命中时交对话,消灭首字丢失。 */
    private val preBuffer = ArrayDeque<ShortArray>()
    private var preBufferSamples = 0
    private val preBufferMaxSamples = 16_000 * PRE_BUFFER_MS / 1000

    /** 麦克风被系统限制(覆盖安装重置「始终允许」档位):发通知引导用户去设置恢复。 */
    private fun notifyMicRestricted() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, com.wangzan101.mika.i18n.tr(com.wangzan101.mika.R.string.wake_channel), NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(
            this, 13,
            Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(android.net.Uri.fromParts("package", packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(com.wangzan101.mika.i18n.tr(com.wangzan101.mika.R.string.wake_mic_restricted_title))
            .setContentText(com.wangzan101.mika.i18n.tr(com.wangzan101.mika.R.string.wake_mic_restricted_body))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_ID + 2, n)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // 任务完成主动开口的静态桥:服务活着才连得上(2026-12-14)
        WakeBridge.attach(conversation)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            promoteJob?.cancel()
            promoteJob = null
            stopSelf(startId)
            return START_NOT_STICKY
        }
        // 再收到一次启动(如 onResume 的补拉):取消等待中的重试,立刻按当前状态重试进前台
        promoteJob?.cancel()
        promoteJob = null
        if (promote()) {
            startListening()
            return START_STICKY
        }
        // Android 15 的麦克风前台服务要求「应用此刻可访问(TOP)」:进程冷启动时 Application.onCreate
        // 抢先拉起,界面还没 resume,startForeground 会吃 SecurityException。在系统 5 秒 startForeground
        // 窗口内分几次重试撑到界面就绪(3 x 1.5s = 4.5s);同时 onResume 的 ensureStarted 看到还没进前台
        // 会再发一次启动,这里立即重试。仍不行才收场并复位 running(下一次 ensureStarted 还能拉起)。
        Log.w("WakeEval", "enter foreground deferred; retry within startForeground window")
        promoteJob = scope.launch {
            repeat(PROMOTE_RETRIES) { i ->
                delay(PROMOTE_RETRY_DELAY_MS)
                if (!running.get()) return@launch
                if (promote()) {
                    Log.i("WakeEval", "enter foreground succeeded on retry ${i + 1}")
                    startListening()
                    return@launch
                }
            }
            Log.w("WakeEval", "enter foreground retries exhausted; releasing service so a later start can try again")
            promoteJob = null
            running.set(false)
            stopSelf()
        }
        return START_STICKY
    }

    /** 进前台(麦克风型);成功置 [promoted],失败留给调用方决定重试。 */
    private fun promote(): Boolean {
        val ok = enterForeground(
            NOTIFICATION_ID,
            type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            typeSince = Build.VERSION_CODES.R,
            onFailure = { Log.w("WakeEval", "enter foreground failed", it) },
        ) { notification() }
        if (ok) promoted.set(true)
        return ok
    }

    /** 单循环自愈:先解析模型(后台线程,可能要建语音环境),录音器没了就重开,被静音就退让,持续喂唤醒引擎;
     *  唤醒词/开关配置变了([WakeStore.configVersion] 前进)就现场重建引擎,不用重启应用。 */
    private fun startListening() {
        if (chunksJob != null) return
        chunksJob = scope.launch {
            // 顶层兜底:解析/重建引擎里的任何异常都不许炸掉进程(炸了就是「应用一打开就闪退」)
            try {
                listenLoop()
            } catch (e: Exception) {
                Log.w("WakeEval", "listening loop crashed; stopping service", e)
                notifyModelMissing()
                stopSelf()
            }
        }
    }

    private suspend fun CoroutineScope.listenLoop() {
        // 启动校准(2026-12-13 用户反馈):称呼改了、唤醒词仍留旧值的存量不一致,在监听启动时
        // 以称呼为准对齐一次——旧版本只改提示词不碰 KWS,新版同步又只在保存动作时触发,
        // 升级后不重新保存就对不齐;称呼不可用作唤醒词时保留现有词并留日志。
        runCatching {
            (application as? com.wangzan101.mika.MikaApp)?.personas?.active()?.let { persona ->
                WakeStore.reconcileWithPersona(this@WakeService, persona.nickname)
            }
        }.onFailure { Log.w("WakeEval", "persona wake-word reconcile failed", it) }
        // 引擎和配置版本绑在一起,每轮按当前版本取:改唤醒词时旧引擎会被关掉,
        // 关闭后 feed 永远返回 null——把实例存进局部变量继续喂,就是「改词后新旧词都不响」的根因
        val slot = WakeEngineSlot<OnDeviceKws>(
            open = { WakeStore.resolveEngine(this@WakeService) },
            close = { runCatching { it.close() } },
        )
        slots = slot
        // 启动即加载声纹模型(常驻预加载,零等待):监听开着就在起循环前把 CAM++ 引擎建好,别等第一段语音才加载
        if (VoiceprintPrefs.listen(this@WakeService)) {
            runCatching {
                val vp = VoiceprintManager.getInstance(this@WakeService)
                Log.i("WakeEval", "voiceprint model preloaded; ready=${vp.ready} enrolled=${vp.isEnrolled()}")
            }.onFailure { Log.w("WakeEval", "voiceprint preload failed", it) }
        }
        var seenVersion = Int.MIN_VALUE
        var ready = false
        var lastMissingNotice = 0L
        var lastSwapped = Int.MIN_VALUE
        var lastConv = false
        var resetEndedAt = 0L
        var lastSilenced = false
        var heartbeatAt = 0L
        var testedEngine: OnDeviceKws? = null
        while (isActive && running.get()) {
            val version = WakeStore.configVersion(this@WakeService)
            if (version != seenVersion) {
                seenVersion = version
                Log.i("WakeEval", "engine sync; v=$version")
            }
            val eng = slot.forVersion(version)
            if (eng != null && slot.version != lastSwapped) {
                lastSwapped = slot.version
                Log.i("WakeEval", "engine swapped -> v=${slot.version}")
            }
            if (eng == null) {
                // 唤醒词模型没就位(语音包没下、开发目录没文件):提示一次,歇一会儿再试解析。
                // 声纹监听(开关独立)照常在下面跑——模型缺失不再挡住整条循环,只少唤醒词这一路
                ready = false
                setSpeechReady(false)
                _speechReadiness.value = Readiness.MissingModel
                Log.w("WakeEval", "engine resolve failed; kws disabled, voiceprint still listening")
                val now = System.currentTimeMillis()
                if (now - lastMissingNotice > 60_000) {
                    lastMissingNotice = now
                    notifyModelMissing()
                }
            }
            if (!ready) {
                ready = true
                setSpeechReady(true)
                _speechReadiness.value = Readiness.Ready
                Log.i("WakeEval", "listening started; v=$version")
            }
            // 调参/排障用:每台引擎就绪后用 /sdcard/waketest*.wav 直接喂一遍,日志里能看到
            // 引擎到底听不听得出这个词(绕开麦克风与真人发音)。只在 debug 包里跑
            if (eng != null && testedEngine !== eng) {
                testedEngine = eng
                if (com.wangzan101.mika.BuildConfig.DEBUG) runVoiceSelfTest(eng)
            }
            if (conversation.active != lastConv) {
                lastConv = conversation.active
                Log.i("WakeEval", "conversation active=$lastConv")
            }
            if (conversation.active) {
                if (conversation.wakeWordBargeInEnabled()) {
                    // 播报中:保持麦克风并继续喂 KWS——唤醒词就是打断词(用户要求 2026-12-13)。
                    // 命中即打断当前播报;命中只打断不重开对话,收听由会话自己的主循环接回。
                    var rec = recorder
                    if (rec == null) {
                        rec = PcmRecorder(maxMs = 60_000, streaming = true, unbounded = true)
                        if (!rec.start()) {
                            delay(300)
                            continue
                        }
                        recorder = rec
                    }
                    val chunk = rec.chunks.receiveCatching().getOrNull()
                    if (chunk == null) {
                        rec.cancel()
                        if (recorder === rec) recorder = null
                        delay(500)
                        continue
                    }
                    if (rec.silenced.value) {
                        rec.cancel()
                        recorder = null
                        delay(500)
                        continue
                    }
                    val hit = eng?.feed(chunk)
                    if (hit != null) {
                        Log.i("WakeEval", "barge-in wake word hit")
                        conversation.interruptFromWakeWord(hit)
                    }
                    conversation.reportMicLevel(chunk)
                    continue
                }
                // 非播报期(思考/收听):让出麦克风给识别会话。必须把唤醒录音器彻底关掉并排空缓冲——
                // 否则 PcmRecorder 的 unbounded 通道会攒下整场对话的音频,浮层收起后旧音频喂给 KWS,
                // 表现为「刚说完退下又自己触发」「要喊好几次才轮到一次」。
                if (recorder != null) {
                    recorder?.cancel()
                    recorder = null
                }
                synchronized(preBuffer) { preBuffer.clear() }
                preBufferSamples = 0
                delay(300)
                continue
            }
            if (conversation.endedAt != resetEndedAt) {
                resetEndedAt = conversation.endedAt
                eng?.reset()
            }
            val sinceEnd = System.currentTimeMillis() - conversation.endedAt
            if (conversation.endedAt > 0 && sinceEnd in 0..POST_CONVERSATION_GUARD_MS) {
                // 对话刚结束:recorder 已在 active 分支关闭。这里继续丢弃保护窗内的环境声与扬声器尾音,
                // 并保持预缓冲为空;否则告别语里的唤醒词可能立刻开启下一轮,造成无限「再叫我」。
                if (recorder != null) {
                    recorder?.cancel()
                    recorder = null
                }
                synchronized(preBuffer) { preBuffer.clear() }
                preBufferSamples = 0
                delay(100)
                continue
            }
            var rec = recorder
            if (rec == null) {
                rec = PcmRecorder(maxMs = 60_000, streaming = true, unbounded = true)
                if (!rec.start()) {
                    // 2026-12-09:启动失败要留痕(静默重试曾让「唤醒无反应」排查了 6 分钟空窗),
                    // 且连续失败说明 MIUI 把麦克风档位重置回「仅在使用中」——发通知引导用户点「始终允许」
                    Log.w("WakeEval", "mic start failed; retry in 3s")
                    micFails++
                    if (!micFailNotified && micFails >= 10) {
                        micFailNotified = true
                        _speechReadiness.value = Readiness.MicDenied
                        notifyMicRestricted()
                    }
                    delay(3_000)
                    continue
                }
                micFails = 0
                micFailNotified = false
                recorder = rec
            }
            val chunk = rec.chunks.receiveCatching().getOrNull()
            if (chunk == null) {
                // 流断了(读失败):丢掉这份录音器,下一圈重开
                rec.cancel()
                if (recorder === rec) recorder = null
                delay(1_000)
                continue
            }
            if (rec.silenced.value != lastSilenced) {
                lastSilenced = rec.silenced.value
                Log.w("WakeEval", "mic silenced=$lastSilenced")
            }
            if (rec.silenced.value) {
                // 通话接管了麦克风:退位让麦,等通话结束
                rec.cancel()
                recorder = null
                delay(3_000)
                continue
            }
            // 低频心跳:排查「念了没反应」时看这一条就够——peak 是这块 PCM 的最大振幅(静音≈个位数,
            // 正常说话几千到几万);sil 是系统是否把麦克风静音了。5 秒一条,不刷屏
            val hbNow = System.currentTimeMillis()
            if (hbNow - heartbeatAt >= 5_000) {
                heartbeatAt = hbNow
                val peak = if (chunk.isEmpty()) 0 else chunk.maxOf { kotlin.math.abs(it.toInt()) }
                Log.i("WakeEval", "hb peak=$peak conv=${conversation.active} sil=${rec.silenced.value}")
            }
            // 唤醒预缓冲(T2.1,问题 6):每次喂 KWS 前留一份环形副本(最近 ~600ms),
            // 命中时交给对话——消灭「唤醒词刚落用户立刻说话,开头几个字已丢」的根因
            preBuffer.addLast(chunk)
            preBufferSamples += chunk.size
            while (preBufferSamples > preBufferMaxSamples && preBuffer.isNotEmpty()) {
                preBufferSamples -= preBuffer.removeFirst().size
            }
            val hit = eng?.feed(chunk)
            // 冷却只用于挡同一次呼唤的重复命中(引擎 reset 后仍可能补命中),20s 会把用户紧接着的
            // 第二次唤醒也挡掉——这正是「要连说五次才有反应」的原因之一;1.5s 足够去重。
            if (hit != null && System.currentTimeMillis() - lastTrigger > 1_500) {
                lastTrigger = System.currentTimeMillis()
                // 唤醒评估数据点(语音增强方案 §2.3):挂机统计命中率/误触,logcat 过滤 WakeEval
                Log.i("WakeEval", "hit at=${System.currentTimeMillis()}")
                triggerCall(hit)
            }
            // 声纹监听(开关独立于唤醒词):同一块 PCM 喂给段检测器,攒成一段话就验证是不是机主;
            // 命中动作与唤醒词完全一致(conversation.start 带整段 PCM,零等待进入免提对话)。
            // CAM++ 单段验证百毫秒级,内联 suspend 会短暂让出 chunk 消费,可接受
            if (VoiceprintPrefs.listen(this@WakeService)) {
                val gate = voiceprintGate ?: VoiceprintGate().also { voiceprintGate = it }
                gate.paused = VoiceprintPrefs.recordingPaused
                val chunkMs = chunk.size * 1000L / VoiceprintGate.SAMPLE_RATE
                val segment = gate.feed(chunk, chunkMs)
                if (segment != null && System.currentTimeMillis() - lastVoiceprintTrigger > VP_COOLDOWN_MS) {
                    val vp = runCatching { VoiceprintManager.getInstance(this@WakeService) }.getOrNull()
                    val result = if (vp != null && vp.isEnrolled())
                        runCatching { vp.verify(segment.toFloatArray()) }.getOrNull() ?: VerifyResult.NotEnrolled
                    else VerifyResult.NotEnrolled
                    Log.i("WakeEval", "voiceprint segment verified: $result")
                    if (result is VerifyResult.Owner) {
                        lastVoiceprintTrigger = System.currentTimeMillis()
                        triggerVoiceprint(segment)
                    }
                }
            } else if (voiceprintGate != null) {
                // 开关关掉:清掉半截段,下次打开从头攒
                voiceprintGate?.reset()
                voiceprintGate = null
            }
            // D6(2026-12-10):对话态把麦克风电平持续报给会话——播报打断判据的数据源
            if (conversation.active) conversation.reportMicLevel(chunk)
        }
    }

    /**
     * 排障自测(仅 debug 包):把 /sdcard/waketest*.wav(16k 单声道 16 位)按 100ms 分块喂给引擎,
     * 记录每段音频引擎给出的命中词。用来区分「模型听不出这个词」和「麦克风/链路问题」。
     */
    private fun runVoiceSelfTest(eng: OnDeviceKws) {
        val dir = java.io.File("/sdcard")
        val files = dir.listFiles { f -> f.isFile && f.name.startsWith("waketest") && f.name.endsWith(".wav") }
            ?: return
        for (f in files.sortedBy { it.name }) {
            val pcm = runCatching { com.wangzan101.mika.voice.Wav.decode(f.readBytes()) }.getOrNull() ?: continue
            val peak = if (pcm.isEmpty()) 0 else pcm.maxOf { kotlin.math.abs(it.toInt()) }
            var hit: String? = null
            var i = 0
            while (i < pcm.size && hit == null) {
                val end = minOf(i + 1_600, pcm.size)
                hit = eng.feed(pcm.copyOfRange(i, end))
                i = end
            }
            Log.i("WakeEval", "selftest ${f.name} samples=${pcm.size} peak=$peak hit=${hit != null}")
        }
    }

    /** 唤醒命中:亮屏 + 顶部/中央弹对话浮层,开始免提语音对话;不跳转应用 */
    private fun triggerCall(keyword: String) {
        wakeScreen()
        // 预缓冲随命中交给对话(T2.1):数据侧先打通,ASR 会话注入接口下轮接入
        val pre = synchronized(preBuffer) { preBuffer.flatMap { it.asIterable() }.toShortArray() }
        conversation.start(pre)
    }

    /** 声纹命中:亮屏 + 同一个免提对话浮层;整段话已经说完,PCM 全量带入(声纹判定耗时含在段内),零等待。 */
    private fun triggerVoiceprint(pcm: ShortArray) {
        wakeScreen()
        conversation.start(pcm)
    }

    /** 息屏时命中唤醒词:点亮屏幕(不解锁),让反馈胶囊可见;5 秒后自动回息屏 */
    private fun wakeScreen() {
        val pm = getSystemService(PowerManager::class.java) ?: return
        @Suppress("DEPRECATION")
        pm.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
            WAKELOCK_TAG,
        ).acquire(5000)
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "语音唤醒", NotificationManager.IMPORTANCE_LOW).apply { setSound(null, null) })
        val open = PendingIntent.getActivity(this, 10, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 12, Intent(this, WakeService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(if (speechReady) "${WakeStore.keyword(this)}在听" else "语音唤醒待就绪")
            .setContentText(if (speechReady) "说出唤醒词即可对话" else "下载离线语音包后会自动开始")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "停止监听", stop).build())
            .setOngoing(true)
            .build()
    }

    private fun notifyModelMissing() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, com.wangzan101.mika.i18n.tr(com.wangzan101.mika.R.string.wake_channel), NotificationManager.IMPORTANCE_LOW).apply { setSound(null, null) })
        // 点通知直达语音模型设置页(2026-12-15 荣耀实测):不再只进应用首页,
        // extra 驱动 MainActivity 直接推 Route.SpeechModel,用户少找三层
        val open = PendingIntent.getActivity(
            this, 17,
            Intent(this, com.wangzan101.mika.ui.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(com.wangzan101.mika.ui.MainActivity.EXTRA_OPEN_VOICE_MODELS, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(com.wangzan101.mika.i18n.tr(com.wangzan101.mika.R.string.wake_model_missing_title))
            .setContentText(com.wangzan101.mika.i18n.tr(com.wangzan101.mika.R.string.wake_model_missing_body, WakeStore.DEV_DIR_HINT))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_ID + 1, n)
    }

    override fun onDestroy() {
        WakeBridge.detach(conversation)
        conversation.stop()
        promoteJob?.cancel()
        promoteJob = null
        chunksJob?.cancel()
        chunksJob = null
        recorder?.cancel()
        recorder = null
        slots?.closeCurrent()
        slots = null
        promoted.set(false)
        running.set(false)
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        /** 唤醒语音就绪状态流:MissingModel=语音包没装,MicDenied=麦克风受限,Ready=正在监听。 */
        private val _speechReadiness = kotlinx.coroutines.flow.MutableStateFlow(Readiness.MissingModel)
        val speechReadiness: kotlinx.coroutines.flow.StateFlow<Readiness> = _speechReadiness.asStateFlow()

        private const val CHANNEL = "wake"
        private const val NOTIFICATION_ID = 9001
        private const val ACTION_STOP = "com.tongkumozu.app.wake.STOP"
        private const val WAKELOCK_TAG = "mika:wake_screen"

        /**
         * 唤醒预缓冲时长(T2.1,2026-12-13 从 600ms 放宽到 2000ms):命中时交对话避免首字丢失。
         * 用户实测:KWS 判定有延迟,唤醒词后紧接着说的话开头落在 pre-buffer 之外被丢;
         * 放宽到 2s 覆盖「唤醒词+紧接语句开头」——本机识别包(SenseVoice)经 SttHooks 注入生效,
         * 系统识别不支持 PCM 注入自然忽略,无害。
         */
        const val PRE_BUFFER_MS = 2000

        /** 对话结束后不把扬声器尾音喂给 KWS 的保护窗;正常用户紧接着再唤醒不受长期冷却影响。 */
        private const val POST_CONVERSATION_GUARD_MS = 1_500L

        /** 声纹触发冷却:段切分器自己的静音收尾已去重,这里再挡连续误触发的连发。 */
        private const val VP_COOLDOWN_MS = 6_000L
        /** 进前台失败后的重试次数与间隔:3 次 × 1.5s = 4.5s,留在系统 5 秒 startForeground 窗口内。 */
        private const val PROMOTE_RETRIES = 3
        private const val PROMOTE_RETRY_DELAY_MS = 1_500L
        private val running = AtomicBoolean(false)
        /** 服务已成功进前台(麦克风型);onDestroy 复位。ensureStarted 据此判断要不要补发一次启动。 */
        private val promoted = AtomicBoolean(false)

        /** 前台时调用:唤醒词或声纹监听任一开着就起;模型没就位会在服务里提示并自愈 */
        fun ensureStarted(context: android.content.Context) {
            if (!WakeStore.enabled(context) && !VoiceprintPrefs.listen(context)) return
            if (running.compareAndSet(false, true)) {
                try {
                    context.startForegroundService(Intent(context, WakeService::class.java))
                } catch (e: Exception) {
                    running.set(false)
                    android.util.Log.w("WakeEval", "start wake service failed", e)
                }
                return
            }
            // 已在起/在重试里但还没真正进前台(进程冷启动时 Application.onCreate 抢跑被拒):
            // 此时界面已 resume,补发一次启动让 onStartCommand 立即重试进前台。
            if (!promoted.get()) {
                runCatching { context.startForegroundService(Intent(context, WakeService::class.java)) }
                    .onFailure { android.util.Log.w("WakeEval", "re-kick wake service failed", it) }
            }
        }

        fun stop(context: android.content.Context) {
            context.startService(Intent(context, WakeService::class.java).setAction(ACTION_STOP))
        }

        val isRunning: Boolean get() = running.get()
    }
}
