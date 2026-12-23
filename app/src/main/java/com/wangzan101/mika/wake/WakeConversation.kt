package com.wangzan101.mika.wake

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.core.workspace.AtomicFiles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import com.wangzan101.mika.voice.Pcm16
import com.wangzan101.mika.core.frontdesk.DeskPersona
import com.wangzan101.mika.core.frontdesk.DeskPrompt
import com.wangzan101.mika.core.assembly.DeskToolIndex
import com.wangzan101.mika.core.frontdesk.DeskTools
import com.wangzan101.mika.core.frontdesk.DeskToolSet
import com.wangzan101.mika.core.frontdesk.DeskWords
import com.wangzan101.mika.core.frontdesk.LlmBrain
import com.wangzan101.mika.core.frontdesk.ReplyContext
import com.wangzan101.mika.core.model.TtsCapabilities
import com.wangzan101.mika.core.model.TtsModel
import com.wangzan101.mika.core.model.TtsRequest
import com.wangzan101.mika.frontdesk.deskModel
import com.wangzan101.mika.voice.SpeechEvent
import com.wangzan101.mika.voice.SpeechSession
import com.wangzan101.mika.voice.model.SttSelection
import com.wangzan101.mika.voice.model.SttSelectionController
import com.wangzan101.mika.voice.model.TtsSelectionController
import com.wangzan101.mika.voice.model.VoiceModelEnvironment
import com.wangzan101.mika.voice.model.VoiceModelRef
import com.wangzan101.mika.voice.model.adapters.SttHooks
import com.wangzan101.mika.voice.model.settingsProtocol
import com.wangzan101.mika.settings.ttsModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import com.wangzan101.mika.i18n.tr
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 唤醒后的免提语音对话:说唤醒词 → 浮层亮起 → 直接说话 → 系统 ASR 识别 → 对话模型回答 → 系统 TTS 朗读。
 * 听、想、说全部复用 PainMod 的语音组件(system STT / deskModel / system TTS / LlmBrain),这里只编排循环:
 * 听:系统识别是「按住说话」形态,免提模式下用「说完 1.5 秒没声音」自动 release 收尾;
 * 想:LlmBrain 保留跨轮历史,支持连续追问;
 * 说:TTS 合成 WAV 经 AudioTrack 播完,再回到听。
 * 总静默 12 秒(唤醒后没开口、或说完没追问)整个会话收起,服务回唤醒监听;
 * 对话期间 [active] 为真,WakeService 的唤醒录音循环让出麦克风,收起后自动重开。
 * 第一版不带工具(纯对话):锁屏拒复杂任务、敏感操作门控在接入任务派单时一并挂上。
 */
class WakeConversation(private val context: Context, private val scope: CoroutineScope) {
    val overlay = WakeOverlay(context)
    private var job: Job? = null
    private var brain: LlmBrain? = null
    /** 建 brain 时的人格指纹(称呼+人格层);设置里改了名字/人格,下一次唤醒必须重建,不能沿用旧系统提示词。 */
    private var brainPersonaKey: String? = null
    private var speaker: TtsModel? = null

    /** 问题 B(用户实测 2026-12-10):speaker 创建时的选择键;用户换了声音模型则跨会话重建。 */
    private var speakerKey: String? = null
    /** 预热和首句合成可能同时到达:串行化创建，避免重复实例与旧选择覆盖新选择。 */
    private val speakerMutex = Mutex()

    /** 应用容器:任务派单(registry/executor)从这里接。lazy:Service 构造期 context 尚未 attach。 */
    private val app: MikaApp by lazy { context.applicationContext as MikaApp }

    /** 本轮唤醒会话绑定的对话编号:派单任务挂它下面,聊天页能看到结果。 */
    private var conversationId: String? = null
    private var executor: com.wangzan101.mika.core.frontdesk.DeskToolExecutor? = null

    /** 用户最近说过的整句(DeskWords 核对源):模型的片段必须落在其中,派单交的是整句原话。 */
    private val saidLines = ArrayDeque<String>()

    /** 锁屏挂起的派单任务(解锁后用户说"继续"即接续执行;经 background 提示给模型)。
     *  进程被杀也要不断链(2026-12-11):落到 wake/pending_dispatch.json,首次使用时读回——
     *  挂起的原话一并恢复进 [saidLines],DeskWords 派单核对才能匹配到整句。
     *  Service 构造期 base context 还没 attach,getFilesDir 会 NPE:路径与读回都延迟到首次使用。 */
    private val pendingFile: File by lazy { File(context.filesDir, "wake/pending_dispatch.json") }
    private val pendingDispatch = ArrayDeque<String>()

    private var pendingLoaded = false

    // 任务完成主动开口(2026-12-14):耗时任务收尾时用户已走开,由 TaskCompletionFollowUp 经
    // [WakeBridge.startSpeaking] 直接开口播报结果并收听;用户没接话(onUnheard)时回落到渠道通知。
    /** 待开场白:主动开口的那句话,run 起来后先播它再收听。 */
    @Volatile private var pendingOpening = ""
    /** 主动开口等待用户接话中:空一轮(用户没回应)就收场,不等常规的三次空轮。 */
    @Volatile private var openingAwait = false
    /** 主动开口后用户真的说话了(本轮或 pendingInputs)。 */
    @Volatile private var openingHeard = false
    /** 开场后用户一直没接话的回调(回落渠道通知);仅在主动开口的会话收尾时触发一次。 */
    @Volatile private var openingUnheard: (() -> Unit)? = null

    /**
     * 任务完成主动开口:对话没在运行时直接播报 [opening] 并进入收听;用户接话就继续正常对话,
     * 一直没接话由 [onUnheard] 通知调用方回落。会话已在运行时返回 false(结果走正常管道)。
     */
    fun startSpeaking(opening: String, onUnheard: (() -> Unit)? = null): Boolean {
        if (active) return false
        pendingOpening = opening
        openingUnheard = onUnheard
        openingAwait = true
        openingHeard = false
        start()
        return true
    }

    /** 首次用到挂起队列时读回上次进程留下的任务(会话期调用,context 已就绪)。 */
    private fun ensurePendingLoaded() {
        if (pendingLoaded) return
        pendingLoaded = true
        loadPendingDispatch()
    }

    /** 读回上次进程留下的挂起派单:解锁后甚至重启后说「继续」,链路照样接得上(任务链路连续可追溯)。 */
    private fun loadPendingDispatch() {
        runCatching {
            if (!pendingFile.isFile) return
            val words = Json.parseToJsonElement(pendingFile.readText()).jsonArray
                .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }
            words.takeLast(PENDING_KEEP).forEach {
                pendingDispatch.addLast(it)
                if (saidLines.none { s -> s == it }) saidLines.addLast(it)
            }
        }.onFailure { android.util.Log.w("WakeConv", "could not load pending dispatch", it) }
    }

    /** 挂起/接续时落盘:只存挂着的任务原话,上限 [PENDING_KEEP] 条。 */
    private fun savePendingDispatch() {
        ensurePendingLoaded()
        val words = synchronized(pendingDispatch) {
            while (pendingDispatch.size > PENDING_KEEP) pendingDispatch.removeFirst()
            pendingDispatch.toList()
        }
        runCatching {
            AtomicFiles.write(pendingFile, buildJsonArray { words.forEach { add(it) } }.toString(), durable = false)
        }.onFailure { android.util.Log.w("WakeConv", "could not save pending dispatch", it) }
    }

    /** 语音休眠标志(用户说退下/隐藏):本轮回回复完即结束对话态,浮层随 finally 隐藏;WakeService/定时任务不动。 */
    @Volatile private var sleepAfterReply = false

    /** 本场是否已经播过告别:reply 现在与并行收听并发,标记必须跨协程可见。 */
    @Volatile private var farewellSent = false

    /** 用户在思考/播报期间插话:立即打断当前播报,缓存的话在回复合完后作为下一轮输入。 */
    @Volatile private var interruptedByUser = false

    /**
     * 播报期间允许唤醒词打断(用户要求 2026-12-13):WakeService 据此保持麦克风并继续喂 KWS。
     * 只在真正播报时开启(speechGuardActive),思考/收听期麦克风让给识别会话。
     */
    /** 进行中的回复任务:思考期唤醒词打断用它取消回复、立即回收听。 */
    @Volatile private var replyJobField: Job? = null

    /**
     * 播报/思考期间允许唤醒词打断(用户要求 2026-12-13):WakeService 据此保持麦克风并继续喂 KWS。
     * 播报期(speechGuardActive)与思考期(reply 进行中)麦克风都空闲——识别会话只在收听期占用;
     * 纯收听期不开打断,避免用户对话里提到唤醒词造成误打断。
     */
    fun wakeWordBargeInEnabled(): Boolean = speechGuardActive || replyJobField?.isActive == true

    /** 服务侧 KWS 命中唤醒词:播报期打断当前播报;思考期取消正在进行的回复;立即回收听。
     *  播报期命中先过回声校验(2026-12-14):模型回复念出唤醒词(如「我是痛苦模组」)时,
     *  扬声器声音会被 KWS 再次命中——那是自播回声,不是用户开口,不得打断播报
     *  (「播报总被莫名截断」的根因之一);用户真要打断,下一句再唤即可,日志可观测。 */
    fun interruptFromWakeWord(hit: String) {
        if (speechGuardActive) {
            val recent = synchronized(recentSpoken) { recentSpoken.toString() }
            if (isLikelyEchoForTest(hit, recent)) {
                android.util.Log.i("WakeConv", "ignore echo wake-word hit during speech")
                return
            }
            interruptedByUser = true
            android.util.Log.i("WakeConv", "wake word barge-in during speech")
            return
        }
        val job = replyJobField
        if (job?.isActive == true) {
            android.util.Log.i("WakeConv", "wake word barge-in during thinking")
            job.cancel()
            return
        }
    }

    /** 最近一轮收听是否因识别服务失败而空手而归:失败轮不计入「用户没说话」的空轮关闭计数。 */
    @Volatile private var lastListenFailed = false

    /** 最近一轮识别到的只是语气词/噪声(嗯、啊、咳嗽等),用户确实出声了:不计入空轮,也不触发自动关窗。 */
    @Volatile private var lastHeardWasNoise = false

    /** 最近一轮只拿到系统识别的残片(说了一长句只回最后几个字):不送给模型,提示重说一遍。 */
    @Volatile private var lastListenIncomplete = false

    /** 本场对话的 STT 临时覆盖:本机语音包加载失败时降级到系统识别,下一场再重新尝试本机模型。 */
    @Volatile private var sessionSttOverride: VoiceModelRef? = null

    /** 语音模型不可用的引导提示已展示过(2026-12-15):识别/TTS 失败时各提示一次,不刷屏。 */
    @Volatile private var voiceHintShown = false

    /** 唤醒预缓冲(T2.1):命中点前 ~600ms PCM;ASR 注入接口接入后传给识别会话起始。 */
    @Volatile private var pendingPrePcm: ShortArray = ShortArray(0)

    /** 最近播报文本尾窗(问题 2):收听层比对丢弃播报回声;播后静默期结束清空。 */
    private val recentSpoken = StringBuilder()
    private val deskWords = object : DeskWords {
        override fun said(fragment: String): String? {
            val f = fragment.trim()
            if (f.isBlank()) return null
            return saidLines.lastOrNull { it.contains(f, ignoreCase = true) }
        }
        override fun saidNow(fragment: String): String? = said(fragment)
    }

    /** 对话是否进行中;[WakeService] 的录音循环据此让路。 */
    @Volatile
    var active = false
        private set

    // ---- D6 播报打断(2026-12-10):播报期间检测用户开口,立即暂停转收听 ----
    /** 麦克风电平滑窗(KWS 流每块上报,~50ms/块)。 */
    private val micLevels = ArrayDeque<Double>()

    /** 播报期间为 true:电平上报开始参与打判决别。 */
    @Volatile private var speechGuardActive = false

    /** 用户插话判定成立:当前句停、剩余播报丢弃,回 listenOnce 收听。 */
    @Volatile private var bargeIn = false

    /** [WakeService] 对话态每块 PCM 调用:只更新波形电平。播报期的插话打断由唤醒词 KWS 承接——
     *  原电平突增判插话(2026-12-13 实测)会被 TTS 自身起伏/环境音误触发,把正常播报打断。 */
    fun reportMicLevel(chunk: ShortArray) {
        if (!speechGuardActive) return
        val rms = kotlin.math.sqrt(chunk.fold(0.0) { s, v -> s + v.toDouble() * v } / chunk.size)
        synchronized(micLevels) {
            micLevels.addLast(rms)
            if (micLevels.size > MIC_WINDOW) micLevels.removeFirst()
        }
        // 波形电平(PcmRecorder 同款归一):播报期没有识别会话,波形数据源只有这里
        overlay.level((rms / 8_000.0).coerceIn(0.0, 1.0).toFloat())
    }

    /** 会话代际:旧任务的 finally 不得清掉新任务的 active/播报口,也不得隐藏新会话浮层。 */
    private var generation = 0

    /** 最近一场结束的时间;WakeService 在保护窗内丢弃麦克风音频,防告别尾音自唤醒。 */
    @Volatile var endedAt = 0L
        private set

    /** 唤醒命中:开一场对话(已开着就重来一轮听)。
     *  [prePcm] 是唤醒预缓冲(T2.1,问题 6):命中点前 ~600ms 的 PCM——首字丢修复的数据侧已打通,
     *  ASR 会话注入接口(stt.start 加参)下轮接入后这里传入识别会话起始。 */
    fun start(prePcm: ShortArray = ShortArray(0)) {
        pendingPrePcm = prePcm
        job?.cancel()
        val myGeneration = ++generation
        // 先占住麦克风:run 初始化 STT/模型期间 WakeService 也不能重开 KWS 录音。
        active = true
        job = scope.launch(Dispatchers.Default) { run(myGeneration) }
    }

    /** 结束当前对话并收起浮层。 */
    fun stop() {
        val current = job
        job = null
        generation++
        current?.cancel()
        overlay.hide()
        active = false
    }

    private suspend fun run(myGeneration: Int) {
        // 每场对话开始必须复位上一场的状态:否则上一场的 sleepAfterReply=true 会让这一场
        // 所有回复都被静音,残留的 bargeIn 会让播放器一开场就丢句
        sleepAfterReply = false
        farewellSent = false
        interruptedByUser = false
        bargeIn = false
        speechGuardActive = false
        synchronized(recentSpoken) { recentSpoken.setLength(0) }
        // 熄屏常亮(用户 2026-12-09):对话期间屏幕点亮并保持——熄屏后开口,屏幕直接亮起,
        // 直到对话彻底结束(run 退出)才放开;15 分钟上限,每轮说话后续期,任务执行另有自己的锁。
        @Suppress("DEPRECATION")
        val screenLock = runCatching {
            context.getSystemService(android.os.PowerManager::class.java)?.newWakeLock(
                android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "PainMod:WakeConvScreen",
            )?.apply { acquire(15 * 60_000L) }
        }.getOrNull()
        // 流式播报管道(2026-12-09):模型每生成一句(句末标点)立刻合成播放,不等全文。
        // 管道/播放协程声明在 try 外,finally 统一收尾,任何退出路径都不泄漏播放协程。
        val ttsQueue = Channel<String>(Channel.UNLIMITED)
        // 未播完的句子数(排队+播放中):归零才回到收听,防 TTS 回声被下一轮识别收进去
        val pending = AtomicInteger(0)
        // 流式切句缓冲:没凑满一句(句末标点)的部分留在这里,回复结束时残余也入队播完
        val sentenceBuf = StringBuilder()
        var slowWatcher: Job? = null
        val player = scope.launch(Dispatchers.IO) {
            try {
                // 打断后不得退出(用户实测 2026-12-13:打断一次后 TTS 全哑、告别语无人播报
                // 导致 pending 永不归零、会话永不结束)——打断只排空当前队列,循环继续等下一句;
                // 队列关闭(会话收尾)才是唯一退出条件。
                while (coroutineContext.isActive) {
                    val sentence = ttsQueue.receiveCatching().getOrNull() ?: break
                    // D6:用户已插话——丢弃已排队段(防错位到下一轮),然后继续等后续回复
                    if (bargeIn || interruptedByUser) {
                        runCatching { while (ttsQueue.tryReceive().isSuccess) { pending.decrementAndGet() } }
                        continue
                    }
                    try {
                        overlay.speaking()
                        // 2026-12-11 用户实测:短回复被逐句切成「有事再叫我」「好」两次播报,中间的合成间隙
                        // 听起来像追加了一条单独回复——出队时把已排队的相邻句并成本次合成的同一 utterance
                        // (最多再并 2 句、总长 ≤120 字);长回复的流式即时性不受影响(后到的句子下一轮合成),
                        // 「生成完一句立刻播」的用户指令针对的是长回复的即时性,不适用于两三句的短收尾。
                        var utterance = sentence
                        var merged = 0
                        while (merged < 2 && utterance.length < 120) {
                            val next = ttsQueue.tryReceive().getOrNull() ?: break
                            pending.decrementAndGet()
                            merged++
                            utterance += next
                        }
                        // 回声过滤依据(问题 2):记录最近播报文本,收听层比对丢弃播报回声
                        synchronized(recentSpoken) {
                            recentSpoken.append(utterance)
                            if (recentSpoken.length > 400) recentSpoken.delete(0, recentSpoken.length - 400)
                        }
                        speak(utterance)
                        // 本句播到一半被打断:剩余段同上丢弃,循环继续
                        if (bargeIn || interruptedByUser) {
                            runCatching { while (ttsQueue.tryReceive().isSuccess) { pending.decrementAndGet() } }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        android.util.Log.w("WakeConv", "tts sentence failed", error)
                    } finally {
                        pending.decrementAndGet()
                    }
                }
            } finally {
                pending.set(0)
            }
        }
        active = true
        // 任务收尾结果语音交付管道(2026-12-10,问题 11/D5):对话活跃时注册播报口,
        // DeskNotifier 收尾(办好了/没办成)直接经队列整条念出;对话结束注销,落回通知兜底。
        com.wangzan101.mika.frontdesk.DeskSpeechPipe.speaker = { s ->
            pending.incrementAndGet()
            ttsQueue.trySend(s)
        }
        try {
            sessionSttOverride = null
            overlay.show()
            // 2026-12-15 用户要求:模型加载期间浮层变灰并提示等待,失败变红,真正可对话时才恢复正常蓝紫。
            overlay.loading(tr(com.wangzan101.mika.R.string.voice_model_loading_hint))
            val model = runCatching { deskModel(context) }.getOrNull()
            if (model == null) {
                overlay.assistant("对话模型还没配置:打开应用,在模型设置里录入 DeepSeek 的 API Key 再叫我", final = true)
                overlay.speaking()
                hold(5000)
                return
            }
            // 每场唤醒对话绑定当天的主会话:语音内容与派出的任务都归到每日主会话体系(跨天自动切换);
            // 主会话不可用时才退回新建会话,保证语音对话仍可用。
            val todayMain = runCatching { app.daily.ensureTodayMain() }.getOrNull()
            val bound = conversationId
            if (todayMain != null && (bound == null || bound != todayMain || executor == null)) {
                conversationId = todayMain
                executor = app.desks.executor(todayMain, deskWords)
                saidLines.clear()
            } else if (bound == null || executor == null) {
                val id = ConversationStore.shared(context).newConversation()
                conversationId = id
                executor = app.desks.executor(id, deskWords)
                saidLines.clear()
            }
            // 人格每一场重新取:设置里改了称呼/人格立即生效(此前 brain 只建一次,旧名字会一直留着)
            val persona = com.wangzan101.mika.frontdesk.deskPersona(app)
            val systemPrompt = DeskPrompt.user(spoken = true, persona = persona, toolIndex = DeskToolIndex.text)
            // 提示词正文 + 唤醒词配置版本:改名、改人格层、单独改唤醒词都必然触发重建。
            val personaKey = systemPrompt + "\n\u0000wake=" + WakeStore.configVersion(app)
            if (brain == null || brainPersonaKey != personaKey) {
                val id = conversationId!!
                brain = LlmBrain(
                    model = model,
                    // 前台全量提示词(人格+派单工具索引):与聊天页/语音通话同一套,模型知道自己能派单办什么事
                    system = systemPrompt,
                    tools = DeskTools.specs(DeskToolSet.User).map(LlmBrain::toolSpec),
                    background = { _ ->
                        val now = "[设备上下文,每轮刷新] 当前时间:" +
                            java.text.SimpleDateFormat("yyyy-MM-dd HH:mm EEEE", java.util.Locale.CHINA)
                                .format(java.util.Date()) +
                            "。时间/日期类问题直接以此回答。"
                        // 设备速查(启动体检生成):前台派单/答路径问题时设备结构就在上下文里
                        val manual = runCatching { app.deviceManual.quickRef() }.getOrNull()
                        val desk = runCatching { app.desks.background(id).render("") }.getOrNull()
                        // 锁屏挂起的任务:用户解锁后说"继续"即由模型重新派单接续(原话已在 saidLines 核对源里);
                        // 最多提示最近 3 条,防背景膨胀
                        ensurePendingLoaded()
                        val pendingHint = synchronized(pendingDispatch) {
                            pendingDispatch.takeLast(3).joinToString("；") { it.take(80) }.takeIf { it.isNotBlank() }
                        }?.let { "[挂起任务]:用户解锁后说\"继续\"即执行:$it" }
                        listOfNotNull(now, desk, manual?.let { "[这台手机的速查]\n$it" }, pendingHint).joinToString("\n\n")
                    },
                    recordRequest = false,
                )
                brainPersonaKey = personaKey
                android.util.Log.i("WakeConv", "brain (re)built")
            }
            // 本机识别模型加载门禁(2026-12-15 实测):先等引擎真正就绪再放行收听,
            // 期间保持灰色;加载失败/超时变红并降到系统识别,不再让用户对着卡死的窗口干等。
            var sttFallbackNotice: String? = null
            val sttForSession = sttRef()
            if (sttForSession.serviceId == com.wangzan101.mika.voice.ondevice.OnDeviceCatalog.SERVICE_ID) {
                val warmStart = System.currentTimeMillis()
                val prepared = runCatching {
                    VoiceModelEnvironment.get(context).stt.prepareOnDevice(sttForSession, 30_000L)
                }.getOrNull()
                android.util.Log.i("WakeConv", "on-device STT warmup result=$prepared in ${System.currentTimeMillis() - warmStart}ms")
                if (prepared != true) {
                    android.util.Log.w("WakeConv", "on-device STT warmup failed; fallback to system STT")
                    sessionSttOverride = SttSelectionController.SYSTEM_STT_REF
                    val failedText = tr(com.wangzan101.mika.R.string.voice_model_load_failed_hint)
                    overlay.error(failedText)
                    sttFallbackNotice = failedText
                    delay(1_600)
                }
            }
            // TTS speaker 预热(2026-12-11 用户实测):懒创建把首条回复的合成启动排到播放期,
            // 实测 26s 后才建 speaker,首句前后间隔被拉长成「两次回复」的观感;会话开始即后台预创建
            scope.launch { runCatching { ensureSpeaker(false) } }
            overlay.listening()
            sttFallbackNotice?.let { overlay.notice(it) }
            // 流式播报(2026-12-09 重构):模型每生成完一句(句末标点)立刻合成播放,不再等全文。
            // 管道与播放协程声明在 run() 顶部(见上);每轮收听前等 pending 归零(见回复完成后)。
            // 压测修复(2026-12-10,资源异常实锤):SenseVoice 对静音/环境音输出幻觉标点「。」,
            // 被过滤后若不计数,对话每 ~12s 空跑一轮识别推理永不结束(CPU/电池持续消耗)——
            // 连续 3 轮无有效内容即结束本场对话(屏锁随 finally 释放);用户开口即清零。
            var emptyTurns = 0
            // 识别服务失败(未听清/SystemFailed)单独计数:失败轮不算「用户没说话」,
            // 不再出现「连续说几句话遇识别抖动就被强制结束会话」;连续 5 次失败才收场。
            var failedTurns = 0
            // 连续语气词/咳嗽轮次:不立刻关窗(避免一声「嗯」结束对话),但连续噪声也要有上限,
            // 否则静音/环境音被识别成「嗯」时会每 12s 空转识别,耗电且屏幕常亮不释放(2026-12-15 日志核查)。
            var noiseTurns = 0
            // 开场播报(2026-12-14):主动开口的任务结果,或上次无人收听的完成记录落盘——
            // 对话开始时先念一遍再收听,兑现「下次对话开始时主动告知」。
            val openingLine: String? = run {
                val manual = pendingOpening
                pendingOpening = ""
                manual.takeIf { it.isNotBlank() } ?: runCatching {
                    val stored = com.wangzan101.mika.frontdesk.TaskCompletionFollowUp.takePending(context)
                    stored.takeIf { it.isNotEmpty() }?.joinToString(" ") { p ->
                        tr(com.wangzan101.mika.R.string.task_finish_opening, p.title, p.text)
                    }
                }.getOrNull()
            }
            if (openingLine != null) {
                overlay.assistant(openingLine, final = true)
                pending.incrementAndGet()
                ttsQueue.trySend(openingLine)
                // 开场白播完+播后静默窗过完才进主循环收听(2026-12-14):原来入队后立即 listenOnce,
                // 开场白还在播,回声/尾音被第一轮识别收进去,智能体开口念完结果又「听见自己」继续答。
                var openingWait = 0
                while (coroutineContext.isActive && pending.get() > 0 && openingWait < 15_000) {
                    delay(20); openingWait += 20
                }
                if (recentSpoken.isNotEmpty()) delay(postSpeakGuardMs())
            }
            // 思考/播报期间用户紧接着说的话缓存于此(并行收听捕获),回复合完后立即作为下一轮,不再丢失
            val pendingInputs = ArrayDeque<String>()
            while (coroutineContext.isActive) {
                val heard: String
                if (pendingInputs.isNotEmpty()) {
                    heard = pendingInputs.removeFirst()
                    emptyTurns = 0
                    failedTurns = 0
                    noiseTurns = 0
                    android.util.Log.i("WakeConv", "queued input processed: len=${heard.length}")
                } else {
                    val h = listenOnce() ?: break // 总静默:会话结束
                    // 来源门(2026-12-15 实机日志):收听本不该在播报态运行——listenOnce 期间播报重启
                    // (ttsQueue 残留/迟到的播报协程)意味着这轮「识别文本」极可能是扬声器自己的声音,
                    // 角色校验不通过,绝不进用户队列;丢掉这轮继续收听,不影响正常多轮。
                    if (speechGuardActive && h.isNotEmpty()) {
                        android.util.Log.i("WakeConv", "drop: text arrived while speech guard active (echo safety): len=${h.length}")
                        continue
                    }
                    if (h.isEmpty()) {
                        // 系统识别只回了残片(说了长句只识别到最后几个字):不把这些字交给模型,
                        // 上屏提示用户重说完整的话,也不推进空轮/失败计数(2026-12-15 实测截断)。
                        if (lastListenIncomplete) {
                            lastListenIncomplete = false
                            overlay.assistant(tr(com.wangzan101.mika.R.string.voice_incomplete_hint), final = true)
                            android.util.Log.i("WakeConv", "incomplete system-stt fragment rejected; asked user to repeat")
                            continue
                        }
                        // 语气词/咳嗽/噪声(嗯、啊、咳等)不算「用户没说话」:只丢弃这一小段继续听,
                        // 不推进空轮计数、不触发主动开口收场,避免一声「嗯」或咳嗽把对话结束掉(2026-12-15 实测)。
                        if (lastHeardWasNoise) {
                            lastHeardWasNoise = false
                            if (++noiseTurns >= NOISE_TURNS_LIMIT) {
                                android.util.Log.i("WakeConv", "conversation closed after $noiseTurns noise turns")
                                break
                            }
                            android.util.Log.i("WakeConv", "noise/filler turn ignored (#$noiseTurns); session stays open")
                            continue
                        }
                        // 主动开口后用户没接话:一轮空轮就收场,不按常规等三次——
                        // 收场触发 onUnheard 回落渠道通知(任务完成通知链,2026-12-14)
                        if (openingAwait) break
                        if (lastListenFailed) {
                            // 失败静默等待:环境音/识别抖动不打扰;8 次(约 30s+)才收场
                            if (++failedTurns >= 8) {
                                // 连续失败(2026-12-15 荣耀实测):系统识别不可用/不兼容时主动引导下载语音包,不是干等收场。
                                // 只上屏不播报:ttsQueue/pending 是 run() 的局部,识别失败的场景 TTS 往往也不可用。
                                overlay.assistant(tr(com.wangzan101.mika.R.string.voice_model_missing_hint), final = true)
                                android.util.Log.i("WakeConv", "conversation closed after $failedTurns failed listens; voice-pack hint shown")
                                break
                            }
                        } else {
                            if (++emptyTurns >= 3) {
                                android.util.Log.i("WakeConv", "conversation closed after $emptyTurns empty turns")
                                break
                            }
                        }
                        continue
                    }
                    heard = h
                }
                emptyTurns = 0
                failedTurns = 0
                noiseTurns = 0
                lastListenFailed = false
                lastHeardWasNoise = false
                // 用户真的接话了(主动开口场景):转正常对话,不再回落渠道通知
                if (openingAwait) {
                    openingHeard = true
                    openingAwait = false
                }
                // 确认是用户的真实输入(非回声):播报回声滑窗的使命完成,清空,
                // 避免用户下一轮说相似内容被误判成回声(2026-12-14 播后静默修复配套)
                synchronized(recentSpoken) { recentSpoken.setLength(0) }
                run {
                    // 每轮开口后续期屏幕锁(上限再给 15 分钟;对话彻底结束在 finally 放开)
                    runCatching { screenLock?.acquire(15 * 60_000L) }
                    saidLines.addLast(heard)
                    while (saidLines.size > SAID_LINES_KEEP) saidLines.removeFirst()
                    overlay.user(heard, final = true)
                    // 结束指令必须确定、只执行一次:不能依赖云端模型是否调用 sleep_mode。
                    // 模型漏调工具时旧逻辑会继续听,甚至把回声当成第二句,出现无限告别。
                    if (isFarewellCommandForTest(heard, listOf(persona.assistant, WakeStore.keyword(app)))) {
                        sleepAfterReply = true
                        val bye = SLEEP_FAREWELL
                        farewellSent = true
                        overlay.assistant(bye, final = true)
                        pending.incrementAndGet()
                        ttsQueue.trySend(bye)
                        android.util.Log.i("WakeConv", "local farewell detected; ending once: len=${heard.length}")
                        // 播完兜底上限 10s:player 正常时几秒归零;异常(如引擎死掉)时不至于卡死会话
                        var farewellWait = 0
                        while (coroutineContext.isActive && pending.get() > 0 && farewellWait < 10_000) {
                            delay(20); farewellWait += 20
                        }
                        // 告别后 WakeService 重开 KWS:同样按 STT 来源分级留尾音窗口,防告别语余音误唤醒
                        delay(postSpeakGuardMs())
                        return
                    }
                    // 思考占位:让用户知道模型在干活(本地大模型思考/重载可长达数十秒)
                    overlay.thinking()
                    overlay.assistant("（思考中…）", final = false)
                    var draftSeen = false
                    val thinkStart = System.currentTimeMillis()
                    slowWatcher = scope.launch {
                        while (!draftSeen && System.currentTimeMillis() - thinkStart < THINKER_WATCH_MS && isActive) {
                            delay(2000)
                            if (!draftSeen && System.currentTimeMillis() - thinkStart >= SLOW_HINT_MS) {
                                overlay.assistant("还在思考,模型响应较慢…", final = false)
                            }
                        }
                    }
                    val reply = StringBuilder()
                    // 思考/播报期间并行收听(用户实测 2026-12-13):本地模型思考慢,原来这段时间没有任何
                    // 组件在录音,用户紧接着说的话全部丢失。回复放到独立协程,同时开一路后台收听——
                    // 用户的话实时上屏、入队缓存并打断当前播报,回复合完后立即作为下一轮处理。
                    val back = Channel<String>(Channel.UNLIMITED)
                    interruptedByUser = false
                    val replyJob = scope.launch(Dispatchers.Default) {
                        try {
                    val finished = withTimeoutOrNull(REPLY_TIMEOUT_MS) {
                    brain!!.reply(heard, object : ReplyContext {
                        override suspend fun say(delta: String) {
                            if (reply.isEmpty()) draftSeen = true
                            reply.append(delta)
                            sentenceBuf.append(delta)
                            // 已进入休眠收尾后，模型后续工具轮次的客套话不再上屏/播报，
                            // 否则最后一次覆盖会把唯一告别气泡换成另一句。
                            if (!sleepAfterReply) overlay.assistant(reply.toString(), final = false)
                            // 句末标点即切句入队:上一段说完再说下一段(用户指令,2026-12-09)
                            while (true) {
                                val buf = sentenceBuf.toString()
                                val cut = buf.indexOfFirst { it in SENTENCE_ENDS }
                                if (cut < 0) break
                                val sentence = buf.substring(0, cut + 1).trim()
                                sentenceBuf.setLength(0)
                                sentenceBuf.append(buf.substring(cut + 1))
                                if (sentence.isNotEmpty()) {
                                    // 问题 1(用户实测):单句 >200 字先按逗号/硬切分再入队,防超长文本轰炸
                                    // 休眠告别(2026-12-12 用户实测):sleep_mode 已由工具层播告别语,模型的收尾回信
                                    // 只上屏不再播——提示词的「别复述」是软约束,拦不住模型照例客套一句,听感就是重复回复
                                    // 用户已插话(interruptedByUser):后续句子不再入队,让位给用户的下一轮
                                    if (!sleepAfterReply && !interruptedByUser) {
                                        for (chunk in splitLongSentenceForTest(sentence)) {
                                            pending.incrementAndGet()
                                            ttsQueue.trySend(chunk)
                                        }
                                    }
                                }
                            }
                        }

                        /**
                         * 前台工具(派单/补话/回答/取消/读结果)。
                         * 痛苦模组(2026-12-10 D9/D12):派单前即时锁屏预检——锁屏时所有派单一律先语音
                         * 引导解锁(自然话术,含密码/指纹/扫脸),不派单不尝试;≤60s 轮询解锁即自动继续;
                         * 超时语音收尾"等你解锁好了再叫我",任务挂起不取消(原话登记进上下文,
                         * 用户解锁后说"继续"即由模型重新派单接续)。
                         */
                        override suspend fun callTool(name: String, arguments: JsonObject): JsonObject? {
                            android.util.Log.i("WakeConv", "tool call: $name")
                            // 语音休眠(2026-12-10 D7/D12):用户明确说退下/隐藏 → 本轮回完即结束对话态。
                            // 告别只此一条(2026-12-12 用户实测「睡下吧」后连听两条告别):模型常先说一句
                            // 「好的,我也睡下了」再调工具——它说过话就以那句为告别,这里只在模型什么都没说、
                            // 直接调了工具时才补一条;sleepAfterReply 会把模型后续的话静默(不重复 TTS)。
                            if (name == DeskTools.SLEEP) {
                                // 用户最后一句话只是语气词/噪声/咳嗽时,模型可能误判成要退下:不让它结束对话。
                                if (isMeaninglessForTest(saidLines.lastOrNull().orEmpty())) {
                                    android.util.Log.i("WakeConv", "ignore sleep_mode: last utterance was filler/noise")
                                    return buildJsonObject {
                                        put("ok", true); put("status", "ignored_noise"); put("spoken", false)
                                    }
                                }
                                sleepAfterReply = true
                                if (!farewellSent) {
                                    if (reply.isBlank()) {
                                        val bye = SLEEP_FAREWELL
                                        farewellSent = true
                                        overlay.assistant(bye, final = true)
                                        pending.incrementAndGet()
                                        ttsQueue.trySend(bye)
                                    } else {
                                        // 模型已经说过告别语:那一句就是本场唯一告别,不再补第二条。
                                        farewellSent = true
                                    }
                                }
                                return buildJsonObject { put("ok", true); put("status", "sleeping"); put("spoken", true) }
                            }
                            val words = (arguments["words"] as? JsonPrimitive)?.content.orEmpty()
                            // 锁屏辅助解锁(D9/D12 升级,2026-12-10 用户实测):派单遇锁屏不再"条件复述+空等"——
                            // 话术说明的同时直接点亮屏幕上滑进人脸/密码/指纹验证界面(实测 adb/shell 注入可行),
                            // 非安全锁屏上滑即解锁;解锁后原派单自动继续,超时挂起不取消(D12)
                            if ((name == DeskTools.DISPATCH || name == DeskTools.ADD) && locked()) {
                                val guide = "手机锁着呢,我帮你把屏幕滑到验证界面——你按一下指纹、扫个脸或输密码就行,解锁后我马上接着做。"
                                overlay.assistant(guide, final = true)
                                pending.incrementAndGet()
                                ttsQueue.trySend(guide)
                                if (!slideUpAndAwait()) {
                                    val bye = "等你解锁好了再叫我。这件事我挂着,不会取消——解锁后你说\"继续\",我就接着做。"
                                    overlay.assistant(bye, final = true)
                                    pending.incrementAndGet()
                                    ttsQueue.trySend(bye)
                                    if (words.isNotBlank()) saidLines.addLast(words)
                                    ensurePendingLoaded()
                                    pendingDispatch.addLast(words)
                                    savePendingDispatch()
                                    return buildJsonObject {
                                        put("status", "suspended")
                                        put("spoken", true)
                                        put("reason", "device locked; unlock assist swiped up but user not verified within 60s; task suspended not cancelled; user will say 继续 after unlocking")
                                    }
                                }
                                val exec = executor ?: return buildJsonObject { put("status", "failed"); put("reason", "session not ready") }
                                val result = exec.execute(name, arguments)
                                ensurePendingLoaded()
                                pendingDispatch.removeAll { it == words }
                                savePendingDispatch()
                                return result
                            }
                            // 锁屏辅助解锁工具(D9/D12):用户表达解锁意愿(「请解锁屏幕」「我要扫脸」「按指纹」)时模型调用——
                            // 上滑进验证界面+等待验证,状态机一次闭环;已解锁直接返回让模型继续,不产生循环提示
                            if (name == DeskTools.UNLOCK_ASSIST) {
                                if (!locked()) return buildJsonObject { put("ok", true); put("status", "already_unlocked") }
                                val guide = "好,我帮你把屏幕滑到验证界面——你按指纹、扫脸或输密码就行,我在这儿等。"
                                overlay.assistant(guide, final = true)
                                pending.incrementAndGet()
                                ttsQueue.trySend(guide)
                                if (slideUpAndAwait()) {
                                    val done = "解锁了,我接着办。"
                                    overlay.assistant(done, final = true)
                                    pending.incrementAndGet()
                                    ttsQueue.trySend(done)
                                    return buildJsonObject { put("ok", true); put("status", "unlocked") }
                                }
                                val bye = "等你解锁好了再叫我,那时候直接吩咐就行。"
                                overlay.assistant(bye, final = true)
                                pending.incrementAndGet()
                                ttsQueue.trySend(bye)
                                return buildJsonObject { put("ok", false); put("status", "timeout"); put("spoken", true) }
                            }
                            val exec = executor ?: return buildJsonObject {
                                put("status", "failed"); put("reason", "session not ready")
                            }
                            return exec.execute(name, arguments)
                        }
                    })
                    true
                    }
                    if (finished == null) {
                        android.util.Log.i("WakeConv", "reply timed out after ${REPLY_TIMEOUT_MS}ms")
                        val msg = "模型响应超时了，请稍后再试。"
                        overlay.assistant(msg, final = true)
                        if (!sleepAfterReply) {
                            pending.incrementAndGet()
                            ttsQueue.trySend(msg)
                        }
                    } else {
                        android.util.Log.i("WakeConv", "reply done len=${reply.length}")
                    }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            android.util.Log.w("WakeConv", "reply failed", error)
                            val msg = "出了点问题:${error.message ?: error::class.java.simpleName}"
                            overlay.assistant(msg, final = true)
                            pending.incrementAndGet()
                            ttsQueue.trySend(msg)
                        }
                    }
                    replyJobField = replyJob // 思考期唤醒词打断据此取消回复
                    // 后台收听与回复并发;回复结束后不停——播报期间继续收,用户紧跟着说的话
                    // 直接被捕获打断并缓存,播完立即处理,不再丢「下一秒」的内容
                    val listenJob = scope.launch(Dispatchers.IO) { listenDuringReply(back) }
                    runCatching { replyJob.join() }
                    slowWatcher.cancel()
                    // 全文生成完:残余半句也入队播完
                    val tail = sentenceBuf.toString().trim()
                    sentenceBuf.setLength(0)
                    if (tail.isNotEmpty() && !sleepAfterReply) {
                        // 尾句可能没有句末标点,同样走超长切分(问题 1);休眠告别后静默(同上)
                        for (chunk in splitLongSentenceForTest(tail)) {
                            pending.incrementAndGet()
                            ttsQueue.trySend(chunk)
                        }
                    }
                    val text = reply.toString().trim()
                    if (text.isNotEmpty() && !sleepAfterReply) overlay.assistant(text, final = true)
                    // 播完才回到收听:避免 TTS 回声被下一轮识别收进去;兜底上限 15s 防异常卡死
                    var pendingWait = 0
                    while (coroutineContext.isActive && pending.get() > 0 && pendingWait < 15_000) {
                        delay(20); pendingWait += 20
                    }
                    // 播报结束才停后台收听:整段播报期间用户的插话已被缓存
                    listenJob.cancel()
                    // 播后静默期(问题 2,用户实测):扬声器尾音比 AudioTrack 播完判定多留的窗口,
                    // 期间不开麦,防播报后半截被误识别为用户输入再次发给智能体。窗口分级:
                    // 本机识别有并行收听全程覆盖(playWav 里另留 400ms 余量),120ms 足够;
                    // 系统识别(小米 AIVS 单会话)没有并行收听,播完直接开麦,尾音余量放宽到 500ms。
                    // 回声滑窗此处**不再清空**:窗口刚过时新轮开麦仍可能收进余音回声,
                    // 保留滑窗给下一轮 listenOnce 的回声判定用;确认是用户真实输入后才清(见主循环)。
                    if (recentSpoken.isNotEmpty()) delay(postSpeakGuardMs())
                    // 思考/播报期间用户说的话入队,下一轮立即处理(不经过空轮收听,不再丢失)。
                    // 此刻回声滑窗还在:残留文本若与最近播报互含,是系统识别在停听前的最后
                    // 一批 Final 或扬声器余音——丢弃,绝不生成虚假用户输入(2026-12-14 用户实测)。
                    runCatching {
                        val recent = synchronized(recentSpoken) { recentSpoken.toString() }
                        while (true) {
                            val t = back.tryReceive().getOrNull() ?: break
                            if (isEchoOfSpeechForTest(t, recent) || isLikelyEchoForTest(t, recent)) {
                                android.util.Log.i("WakeConv", "drop backchannel echo: len=${t.length}")
                                continue
                            }
                            pendingInputs.addLast(t)
                        }
                    }
                    interruptedByUser = false
                    // 语音休眠(2026-12-10):告别语已播完,结束对话态;浮层随 finally 隐藏,WakeService/定时任务不动
                    if (sleepAfterReply) return
                }
                overlay.listening()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w("WakeConv", "conversation failed", error)
            overlay.assistant("出了点问题:${error.message ?: error::class.java.simpleName}", final = true)
            hold(3000)
        } finally {
            runCatching { screenLock?.release() }
            slowWatcher?.cancel()
            runCatching { ttsQueue.close() }
            player.cancel()
            // 只有当前会话才能收尾;被新 start 取消的旧会话不许关掉新会话的播报口/浮层/麦克风占用。
            if (generation == myGeneration) {
                com.wangzan101.mika.frontdesk.DeskSpeechPipe.speaker = null
                overlay.hide()
                active = false
                speechGuardActive = false
                bargeIn = false
                interruptedByUser = false
                // 主动开口后用户始终没接话(打断/静默收场):回调回落到渠道通知,任务结果不丢
                if (openingAwait && !openingHeard) openingUnheard?.invoke()
                openingAwait = false
                openingHeard = false
                openingUnheard = null
                endedAt = System.currentTimeMillis()
                // 下一场必须是干净上下文:不能让上一轮的「退下」和告别诱导模型再次结束。
                brain = null
                brainPersonaKey = null
                job = null
                android.util.Log.i("WakeConv", "session closed; generation=$myGeneration")
            }
        }
    }

    /**
     * 听一轮:系统识别,电平驱动波形;收句判据(2026-12-08 P0-3,双条件提前收,防截断又降延迟):
     * - 主判据:电平静默 ≥0.8s **且** partial 文本稳定 ≥1.2s → 识别引擎已定稿+用户已闭嘴,立即 release
     * - 兜底:整体静默 ≥[END_SILENCE_MS](无 partial 的引擎/慢启动场景)
     * 返回 null = 总静默到点,会话结束;空串 = 这轮没听清,继续;非空 = 用户的话。
     */
    /**
     * STT 来源(2026-12-09 P1):**已装的本机识别包优先**(SenseVoice 等,免提一句话 <1s,且完全绕开
     * 小米 AIVS 云端识别的会话泄漏/ERROR 循环);没装本机包才跟随设置页「语音输入」的选择,
     * 最后回退系统识别。所选来源起不来时由 [listenOnce] 再回退系统识别并落日志。
     */
    private fun sttRef(): VoiceModelRef {
        sessionSttOverride?.let { return it }
        return runCatching {
            val snapshot = VoiceModelEnvironment.get(context).catalog.state.value
            val onDevice = snapshot.models.firstOrNull {
                it.stt != null && it.serviceId == com.wangzan101.mika.voice.ondevice.OnDeviceCatalog.SERVICE_ID
            }?.let { VoiceModelRef(it.serviceId, it.id, com.wangzan101.mika.voice.model.VoiceCapability.STT) }
            onDevice ?: ((snapshot.selections.stt as? SttSelection.Model)?.ref)
        }.getOrNull() ?: SttSelectionController.SYSTEM_STT_REF
    }

    private suspend fun listenOnce(): String? {
        val env = VoiceModelEnvironment.get(context)
        lastHeardWasNoise = false
        lastListenIncomplete = false
        var firstVoiceAt = 0L
        var usedPartialFallback = false
        var lastVoice = System.currentTimeMillis()
        var lastPartialChange = System.currentTimeMillis()
        var lastPartial = ""
        var heard = false
        var released = false
        var finalText: String? = null
        var failure: SpeechEvent.Failed? = null
        // 三级过滤第 2 层(问题 7):有效语音时长累计——电平过门限的 Level 事件每块 ~50ms,
        // 累计不足 400ms 的轮次视为短促尖峰/环境噪声,识别文本一并丢弃
        var liveVoiceMs = 0
        val ref = sttRef()
        // T2.1 ASR 注入(2026-12-10):唤醒预缓冲拼进识别会话起始,消灭首字丢失;取完即清,别串到下一轮。
        // 系统识别兜底(RecognizerIntent)注入不了 PCM,预缓冲只在 hooks 透传、系统引擎自然忽略。
        val pre = pendingPrePcm
        pendingPrePcm = ShortArray(0)
        if (pre.isNotEmpty()) {
            android.util.Log.d("WakeConv", "pre-buffer injected: ${pre.size} samples (~${pre.size * 1000 / 16_000}ms)")
        }
        // 真机实测数秒真空期(2026-12-10):识别会话启动耗时打点——真机日志看大头在哪个引擎/环节
        val sttStartAt = System.currentTimeMillis()
        // 系统识别兼容路径(2026-12-15 实机日志):小米默认入口反复报 CLIENT/NO_MATCH 且出现
        // 「startListening called while listening is in progress」;启用已验证机型的兼容路径,
        // 才允许换点名服务/按持有会话重试,和按住说话(VoiceInput)保持一致。
        val hooks = SttHooks(
            prePcm = pre,
            compatibility = com.wangzan101.mika.voice.SystemSpeech.serviceCompatibility(),
        )
        val session: SpeechSession = runCatching {
            env.stt.start(context, ref, "zh-CN", hooks)
        }.getOrElse {
            android.util.Log.w("WakeConv", "stt start failed for $ref, fallback to system", it)
            env.stt.start(context, SttSelectionController.SYSTEM_STT_REF, "zh-CN", hooks)
        }
        android.util.Log.i("WakeConv", "listen timing: stt.start=${System.currentTimeMillis() - sttStartAt}ms (engine=$ref, pre=${pre.size})")
        try {
            // 超时语义(2026-12-09 修正):小米系统识别是「release 后整段上传→云端往返→回传」,
            // 说完话后结果还要 5~8s 才回。超时从「最后一次活动」起算:
            // - 没说过话:静默 TOTAL_IDLE_MS 放弃本场(唤醒后没开口)
            // - 说过话:进「等结果」态,上限 RESULT_WAIT_MS(云端往返+回传足够),期间绝不误杀
            // 事件消费放子协程,主循环轮询动态超时(Flow collect 无法从外部提前退出)。
            coroutineScope {
                val collector = launch {
                    session.events.collect { event ->
                        when (event) {
                            is SpeechEvent.Level -> {
                                overlay.level(event.value)
                                if (event.value > VOICE_LEVEL_GATE) {
                                    if (firstVoiceAt == 0L) firstVoiceAt = System.currentTimeMillis()
                                    lastVoice = System.currentTimeMillis()
                                    liveVoiceMs += 50
                                    // 整段识别(ProviderSpeech)没有 partial 事件,电平过门限就是
                                    // 语音活动——不认它 heard 永远 false,release 永不触发,
                                    // 说完 12s 静默后会话收起、永远等不到转写(2026-12-09 修)
                                    heard = true
                                }
                            }
                            is SpeechEvent.Partial -> {
                                heard = true
                                if (firstVoiceAt == 0L) firstVoiceAt = System.currentTimeMillis()
                                val piece = (event.stable + event.tail).trim()
                                val merged = preferPartialForTest(lastPartial, piece)
                                if (merged != lastPartial) {
                                    lastPartial = merged
                                    lastPartialChange = System.currentTimeMillis()
                                    android.util.Log.i("WakeConv", "partial len=${merged.length}")
                                }
                                lastVoice = System.currentTimeMillis()
                                overlay.user(lastPartial, final = false)
                            }
                            is SpeechEvent.Final -> finalText = event.text
                            is SpeechEvent.Failed -> failure = event
                            else -> Unit
                        }
                        if (!released && heard) {
                            val now = System.currentTimeMillis()
                            val quietFor = now - lastVoice
                            // 收句判据按识别通道分流(2026-12-09 修):整段识别(SenseVoice)没有
                            // partial 流,partial 稳定条件恒满足,句内停顿 0.8s 就会过早收句——
                            // 它只看电平静默(放宽到 1.5s 容忍口述停顿);流式(系统识别)才用双条件。
                            val settled = if (session.live) {
                                quietFor >= PARTIAL_QUIET_MS &&
                                    now - lastPartialChange >= PARTIAL_STABLE_MS
                            } else {
                                quietFor >= NONLIVE_END_SILENCE_MS
                            }
                            if (settled || quietFor >= END_SILENCE_MS) {
                                released = true
                                session.release()
                            }
                        }
                    }
                }
                while (isActive) {
                    val now = System.currentTimeMillis()
                    val idle = now - maxOf(lastVoice, lastPartialChange)
                    if (finalText != null || failure != null) break
                    if (idle >= (if (heard) RESULT_WAIT_MS else TOTAL_IDLE_MS)) break
                    delay(100)
                }
                collector.cancel()
            }
            // partial 文本救回(用户实测 2026-12-13):云端识别的 partial 是流式假设、Final 才是权威结果,
            // 云端偶发判定无匹配/服务失败(SystemFailed)时,已正确转写的文本不能白白丢弃。
            // 转写内容过黑名单与回声检查后直接作为本轮输入,不再误报「没听清」。
            fun rescueFromPartial(): String? {
                val t = lastPartial.trim().replace(Regex("[\\s。,，.、!！?？~…]+$"), "")
                if (t.length < 2 || isMeaninglessForTest(t)) return null
                val recent = synchronized(recentSpoken) { recentSpoken.toString() }
                if (isEchoOfSpeechForTest(t, recent) || isLikelyEchoForTest(t, recent)) return null
                return t
            }
            val systemStt = ref.serviceId == SttSelectionController.SYSTEM_STT_REF.serviceId
            fun voiceMs() = if (firstVoiceAt > 0L) System.currentTimeMillis() - firstVoiceAt else 0L
            failure?.let {
                android.util.Log.w("WakeConv", "listen failed: ${it.why}")
                val rescued = rescueFromPartial()
                if (rescued != null) {
                    if (isTruncatedSystemFragmentForTest(rescued, partialFallback = true, speechMs = voiceMs(), systemStt = systemStt)) {
                        android.util.Log.i("WakeConv", "incomplete fragment after failed listen len=${rescued.length} ms=${voiceMs()}; not sent to model")
                        lastListenIncomplete = true
                        return ""
                    }
                    android.util.Log.i("WakeConv", "rescued text from failed listen: len=${rescued.length}")
                    lastListenFailed = false
                    return rescued
                }
                lastListenFailed = true
                // 「没听清」提示彻底移除(用户实测 2026-12-13):有转写内容的失败已被 partial 救回,
                // 走到这里的一律没有有效内容(环境音/识别服务故障)——静默等待用户真正开口,
                // 不再上屏/播报打扰;失败多歇一会再重开,给识别服务恢复时间
                hold(1200)
                return ""
            }
            // 三级过滤(2026-12-10,问题 7):语气词/无意义文本/过短输入直接丢弃——
            // 不上屏、不进对话轮次;返回空串=这轮没听清,继续收听。
            var text = finalText?.trim().orEmpty()
            // 展示不全修复(用户实测 2026-12-13):云端 Final 偶发比流式 partial 更短(重排/截断),
            // 用户看着自己刚说完的话在屏幕上变短——取两者中更完整的一份,识别结果只能多不能少。
            val partialText = lastPartial.trim()
            if (partialText.length > text.length && !isMeaninglessForTest(partialText)) {
                android.util.Log.i("WakeConv", "final shorter than partial; keep partial (${text.length} -> ${partialText.length})")
                text = partialText
                usedPartialFallback = true
            }
            // 等待超时且云端始终没回 Final(RESULT_WAIT 上限):partial 已转写出有效内容时同样救回,
            // 避免「说完半天没反应」——识别慢不代表内容无效。
            if (text.isEmpty() && heard) {
                val rescued = rescueFromPartial()
                if (rescued != null) {
                    android.util.Log.i("WakeConv", "rescued text after result timeout: len=${rescued.length}")
                    text = rescued
                    usedPartialFallback = true
                }
            }
            // 系统识别(小米云端)在长句里偶发只回最后几个字:用户说了几秒,结果只有一个残片;
            // 不能把这个碎片当完整指令交给模型(否则模型只能反问"什么趋势"),上屏提示重说一遍。
            if (usedPartialFallback && isTruncatedSystemFragmentForTest(text, partialFallback = true, speechMs = voiceMs(), systemStt = systemStt)) {
                android.util.Log.i("WakeConv", "incomplete system-stt fragment len=${text.length} ms=${voiceMs()}; rejected")
                lastListenIncomplete = true
                return ""
            }
            // 第 1/2 层(漏洞 1 修复,压测 2026-12-10):电平持续 <400ms 丢弃短促尖峰/环境噪声——
            // 只对整段引擎(!live,Level 由 PcmRecorder 逐块可靠发出)生效;流式引擎(系统识别等)
            // Level 事件频率不定,靠事件计数会误杀正常输入,由黑名单+partial 稳定性兜底
            // 2026-12-11 用户实测修复:电平表会早切(软语音尾音低于门限),「没事了。」(实测 350ms)
            // 这类多字有效文本被误杀后智能体失聪——识别已产出 ≥2 个字/数字时以文本为准放行,
            // 语气词黑名单与回声过滤仍会兜底;纯标点/单字尖峰照旧丢弃
            // 真正没听到任何字(静音/超时)按沉默计数,三次后自动关窗,不能当成语气词无限续命。
            if (text.isBlank()) return ""
            // 语气词/咳嗽/噪声先标记(不推进空轮计数):「嗯」「咳咳」这类识别结果是用户出了声,
            // 不能当成沉默把对话累计到自动关闭(2026-12-15 实测)。
            if (isMeaningless(text)) {
                lastHeardWasNoise = true
                return ""
            }
            if (!session.live && liveVoiceMs < 400 && !rescueShortVoice(text)) {
                android.util.Log.d("WakeConv", "drop: voice too short (${liveVoiceMs}ms) len=${text.length}")
                lastHeardWasNoise = true
                return ""
            }
            if (!session.live && liveVoiceMs < 400) {
                android.util.Log.i("WakeConv", "rescue: level ${liveVoiceMs}ms below gate but text is meaningful, accept")
            }
            // 回声过滤(问题 2):识别文本含最近播报的 ≥12 字连续片段 → 播报尾音回声,丢弃
            val recent = synchronized(recentSpoken) { recentSpoken.toString() }
            if (isEchoOfSpeechForTest(text, recent)) {
                lastHeardWasNoise = true
                return ""
            }
            // 短回声(2026-12-14):12 字滑窗对短播报(「现在六点」「好的,办妥了」)是盲区——
            // 系统识别路径播报期间没有并行收听,播报文本的云端 Final 常在播后静默窗结束、
            // 主循环开麦后才回传,短回声直通就被当成用户输入,模型重复回答自己内容的循环。
            // recent 非空=本轮尚在播后链上(确认真实输入才清窗),与最近播报互含的短文本不放行;
            // 用户正常应答不受影响:真实输入确认后滑窗即清空,后续轮次 recent 为空、不做此检查。
            if (recent.isNotEmpty() && isLikelyEchoForTest(text, recent)) {
                lastHeardWasNoise = true
                return ""
            }
            return text
        } finally {
            session.cancel()
        }
    }

    /** 无意义/语气词判定(问题 7):逻辑在 companion.isMeaningless,静态便于单测。 */
    private fun isMeaningless(text: String): Boolean = isMeaninglessForTest(text)

    /**
     * 回复生成/播报期间的后台收听(用户实测 2026-12-13):本地模型思考慢,思考与播报期间用户紧接着说
     * 的话原来完全没有组件在录——回复播完才重新收听,内容早已说完。这里开一路并行识别会话,
     * 把用户的话实时上屏并入队;收到插话同时打断当前播报,回复合完后立即作为下一轮处理。
     * 播报回声由回声滑窗过滤,防止智能体「听见自己」触发插话;识别引擎起不来时静默退出,
     * 主流程退化回原有的「播完再听」,只是收不进插话,不影响对话继续。
     */
    private suspend fun listenDuringReply(back: Channel<String>) {
        val env = VoiceModelEnvironment.get(context)
        val ref = sttRef()
        // 小米 AIVS 是系统级单会话识别服务(2026-12-13 实测):并行反复开关会话会把服务状态
        // 污染成持续 SystemFailed,用户说话全部收不到——表现成「TTS 不发声」「识别全失败」。
        // 只有本机识别包(每会话独立 AudioRecord+本地推理)支持并行;系统识别路径不开并行收听,
        // 思考/播报期的插话由唤醒词打断承接(与识别服务无关)。
        val onDevice = ref.serviceId == com.wangzan101.mika.voice.ondevice.OnDeviceCatalog.SERVICE_ID
        if (!onDevice) {
            android.util.Log.i("WakeConv", "reply-listen skipped: system recognizer is single-session")
            return
        }
        while (coroutineContext.isActive) {
            val hooks = SttHooks(compatibility = com.wangzan101.mika.voice.SystemSpeech.serviceCompatibility())
            val session = runCatching { env.stt.start(context, sttRef(), "zh-CN", hooks) }.getOrNull() ?: return
            var sawActivity = false
            try {
                // 每 4 秒一片:静默片段就地重开会话,避免长会话积累状态;有活动就继续在本片里收
                withTimeoutOrNull(REPLY_LISTEN_SLICE_MS) {
                    session.events.collect { event ->
                        when (event) {
                            is SpeechEvent.Level -> if (event.value > VOICE_LEVEL_GATE) sawActivity = true
                            is SpeechEvent.Partial -> {
                                sawActivity = true
                                val text = (event.stable + event.tail).trim()
                                val recent = synchronized(recentSpoken) { recentSpoken.toString() }
                                // 播报回声不上屏
                                if (text.isNotEmpty() && !isEchoOfSpeechForTest(text, recent)) {
                                    overlay.user(text, final = false)
                                }
                            }
                            is SpeechEvent.Final -> {
                                val text = event.text.trim()
                                if (text.isEmpty() || isMeaninglessForTest(text)) return@collect
                                // 播报中的插话不再一票否决(用户实测 2026-12-13:发言结束后下一秒紧跟对话
                                // 容易丢内容)——改为回声判定:与最近播报互含的是扬声器回声,丢弃;
                                // 不是回声的就是用户在播报期间抢着说的话,打断播报立即收录。
                                val recent = synchronized(recentSpoken) { recentSpoken.toString() }
                                if (isEchoOfSpeechForTest(text, recent) || isLikelyEchoForTest(text, recent)) return@collect
                                android.util.Log.i("WakeConv", "backchannel captured: len=${text.length}")
                                overlay.user(text, final = true)
                                interruptedByUser = true // 打断当前播报,让位给用户的下一轮
                                back.trySend(text)
                            }
                            is SpeechEvent.Failed -> Unit // 本片失败静默,下一片重开会话
                            else -> Unit
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.w("WakeConv", "reply-listen slice failed", error)
            } finally {
                runCatching { session.cancel() }
            }
            // 完全无活动的片段:短暂让路再重开,避免空转烧 CPU
            if (!sawActivity) delay(300)
        }
    }

    /**
     * 朗读:系统 TTS 合成 WAV,AudioTrack 播完。
     * 痛苦模组(2026-12-10 T3,问题 1):speaker 合成失败时以同参数重建一次——**禁止静默换
     * 引擎/换语音**;重建再失败跳过本句继续队列;创建/重建都落引擎日志,切换可观测。
     * 问题 B(用户实测 2026-12-10):音色/语速跟「声音设置」(与朗读同一套偏好),不再用引擎默认——
     * 否则任务收尾播报(ReadAloud 通道)是用户选的声音,唤醒对话却是系统默认,两种声音来回跳。
     */
    private suspend fun speak(text: String) {
        val prefs = runCatching {
            (context.applicationContext as? com.wangzan101.mika.settings.VoiceSettings.Owner)
                ?.voiceSettings?.state?.value
        }.getOrNull()
        val voice = prefs?.voice?.trim()?.takeIf { it.isNotEmpty() }
        val speed = prefs?.speed ?: 1f
        var attempt = 0
        while (coroutineContext.isActive) {
            // 用户已插话:剩余播报全部让路(并行收听已捕获用户的话,马上作为下一轮)
            if (interruptedByUser) {
                speechGuardActive = false
                return
            }
            // D6:本句播报期间开启插话判别;新句重置打断标志并清电平窗(上一段/收听期的电平不污染基线)
            speechGuardActive = true
            bargeIn = false
            synchronized(micLevels) { micLevels.clear() }
            val model = ensureSpeaker(rebuild = attempt > 0)
            if (model == null) {
                // 漏洞 2 修复(压测 2026-12-10):守卫必须随出口重置,否则收听期电平入库污染判别
                speechGuardActive = false
                // TTS 引擎不可用(2026-12-15 荣耀实测):主动引导下载语音包,只提示一次不刷屏。
                // pending/ttsQueue 是 run() 的局部,这里只上屏——TTS 挂了播报本来也不可用。
                if (!voiceHintShown) {
                    voiceHintShown = true
                    overlay.assistant(tr(com.wangzan101.mika.R.string.voice_model_missing_hint), final = true)
                }
                return
            }
            overlay.speaking()
            val response = runCatching { model.synthesize(TtsRequest(text, voice, speed, "wav")) }
                .onFailure { error ->
                    android.util.Log.w("WakeConv", "tts synthesize failed (attempt=${attempt + 1}, key=$speakerKey)", error)
                }.getOrNull()
            val wav = response?.let { Pcm16.parseWav(it.bytes) }
            if (wav == null) {
                if (attempt >= 1) {
                    android.util.Log.w("WakeConv", "tts synthesize failed twice, skip sentence (len=${text.length}, key=$speakerKey)")
                    return
                }
                attempt++
                android.util.Log.w("WakeConv", "tts synthesize failed, rebuilding same speaker selection (attempt=$attempt, key=$speakerKey)")
                continue
            }
            playWav(wav.samples, wav.sampleRate)
            speechGuardActive = false
            return
        }
    }

    private suspend fun ensureSpeaker(rebuild: Boolean): TtsModel? = speakerMutex.withLock {
        val env = VoiceModelEnvironment.get(context)
        val voiceSettings = runCatching { app.voiceSettings }.getOrNull()
        val state = voiceSettings?.state?.value
        val migrated = runCatching { env.catalog.state.value.legacyMigrationComplete && env.catalog.state.value.error == null }
            .getOrDefault(false)
        // 与朗读/通话同一来源:迁移后只认目录选择;迁移尚未成功时继续用旧 VoiceSettings.choice。
        // 旧实现在这里直接回退 SYSTEM_TTS_REF,所以用户明明选了云端音色,唤醒对话却变成系统默认声。
        val legacyChoice = if (!migrated) state?.choice else null
        val ref = if (migrated) env.tts.current() else null
        val systemEngine = if (migrated && ref == TtsSelectionController.SYSTEM_TTS_REF) env.tts.systemEngine() else ""
        val key = if (migrated) {
            (ref ?: TtsSelectionController.SYSTEM_TTS_REF).let {
                "catalog:${it.serviceId}/${it.modelId}" + if (systemEngine.isBlank()) "" else "/engine=$systemEngine"
            }
        } else {
            legacyChoice?.let { "legacy:${it.providerId}/${it.model}/${it.protocol.wire}" } ?: "catalog-system-default"
        }
        val previous = speaker
        val previousKey = speakerKey
        val selectionChanged = previousKey != null && previousKey != key
        if (rebuild || selectionChanged) {
            speaker = null
            if (selectionChanged) {
                android.util.Log.i("WakeConv", "tts selection changed: $previousKey -> $key")
            }
        }
        speakerKey = key
        speaker?.let { return it }
        val created = runCatching {
            when {
                migrated && ref != null -> {
                    val protocol = env.tts.requireModel(ref).model.tts?.protocol?.settingsProtocol()
                        ?: com.wangzan101.mika.settings.TtsProtocol.AndroidSystem
                    // 唤醒对话不使用跨引擎备援:主 TTS 失败时落到系统备援会让用户听到「突然换声」。
                    // 这里只重建同一个选择；合成失败由 speak() 重试并记录异常。
                    env.tts.createSpeaker(
                        context, ref, voiceSettings?.capabilities(protocol) ?: TtsCapabilities(), backups = emptyList(),
                    )
                }
                migrated -> env.tts.createSpeaker(
                    context, TtsSelectionController.SYSTEM_TTS_REF, TtsCapabilities(), backups = emptyList(),
                )
                legacyChoice != null -> app.providers.ttsModel(
                    legacyChoice, voiceSettings?.capabilities() ?: TtsCapabilities(),
                )
                else -> env.tts.createSpeaker(context, TtsSelectionController.SYSTEM_TTS_REF, TtsCapabilities())
            }
        }.onFailure { error ->
            android.util.Log.w("WakeConv", "tts createSpeaker failed (key=$key); refusing to silently switch voices", error)
        }.getOrNull()
        if (created == null) {
            // 同一选择重建失败:可沿用上一次成功实例，但绝不悄悄换成另一个引擎。
            // 用户主动换了声音却创建失败时，不能继续用旧声音冒充新选择。
            if (previous != null && !selectionChanged) {
                speaker = previous
                speakerKey = previousKey
                android.util.Log.w("WakeConv", "tts keep previous successful speaker (key=$previousKey)")
                return previous
            }
            android.util.Log.w("WakeConv", "tts unavailable and no reusable speaker (key=$key)")
            return null
        }
        speaker = created
        android.util.Log.i("WakeConv", "tts speaker created (key=$key, engine=${created::class.java.simpleName})")
        return created
    }

    private suspend fun playWav(samples: ShortArray, sampleRate: Int) = withContext(Dispatchers.IO) {
        val minBuffer = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
            AudioFormat.Builder()
                .setSampleRate(sampleRate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build(),
            maxOf(minBuffer, sampleRate),
            AudioTrack.MODE_STREAM,
            AudioManager.AUDIO_SESSION_ID_GENERATE,
        )
        try {
            track.play()
            var position = 0
            // D6:写块循环里每次检查打断标志——用户开口立即停掉剩余音频(当前句截断,由 player 丢弃队列)
            while (position < samples.size && isActive && !bargeIn && !interruptedByUser) {
                val written = track.write(samples, position, minOf(WRITE_CHUNK, samples.size - position))
                if (written <= 0) break
                position += written
            }
            // 音频写完等它真正播完,别截尾(2026-12-09 修:playbackHeadPosition 单位是帧=sample 数,
            // 原来误乘 2 导致提前判定播完、release 吃掉最后一个字;另留余量给输出链缓冲——
            // 问题 2(用户实测 2026-12-10):150ms 不够,扬声器尾音被麦克风收回当作用户输入,放宽到 400ms)
            // 漏洞 3 修复(压测 2026-12-10):打断时跳过播完等待与余量——否则剩余缓冲继续播数秒,打断名存实亡
            if (!bargeIn && !interruptedByUser) {
                while (track.playbackHeadPosition < position && isActive) delay(50)
                delay(400)
            }
        } finally {
            runCatching { track.stop() }
            track.release()
        }
    }

    private suspend fun hold(ms: Long) = delay(ms)

    /** 本场对话此刻的播后静默窗:按 STT 来源分级(本机识别短窗/系统识别长窗)。 */
    private fun postSpeakGuardMs(): Long =
        postSpeakGuardMsForTest(sttRef().serviceId == com.wangzan101.mika.voice.ondevice.OnDeviceCatalog.SERVICE_ID)

    /** 锁屏判定(2026-12-15 荣耀实测):单看 isKeyguardLocked 在部分新系统上语义不稳(锁屏通知页/AOD
     *  状态下可能漏判),叠加 isDeviceLocked(设备锁待验证)与息屏三个信号,任一为真即视为锁屏。 */
    private fun locked(): Boolean {
        val km = context.getSystemService(android.app.KeyguardManager::class.java)
        val keyguard = km?.isKeyguardLocked == true ||
            (android.os.Build.VERSION.SDK_INT >= 28 && km?.isDeviceLocked == true)
        val screenOff = context.getSystemService(android.os.PowerManager::class.java)?.isInteractive == false
        return keyguard || screenOff
    }

    /**
     * 锁屏辅助解锁的手势与等待:点亮屏幕(KEYCODE_WAKEUP)+按分辨率从屏幕下方滑到验证界面——
     * 有 shell(Shizuku/root)时用 input swipe;没有(荣耀等新机型未授权)用无障碍手势上滑,
     * 两路都试(2026-12-15:此前 shell 缺失时只干等,用户看到的就是「完全没动作」)。≤60s 轮询。
     */
    private suspend fun slideUpAndAwait(): Boolean {
        val shell = runCatching { app.phone.shellManager.commandRunner }.getOrNull()
        var swiped = false
        if (shell != null) {
            runCatching { shell.exec("input keyevent 224") }
            hold(600)
            val dims = runCatching {
                shell.exec("wm size").trim().substringAfter(" ").split("x").mapNotNull { it.trim().toIntOrNull() }
            }.getOrNull()
            val (w, h) = if (dims != null && dims.size == 2) dims[0] to dims[1] else 1080 to 2400
            runCatching { shell.exec("input swipe ${w / 2} ${(h * 0.8).toInt()} ${w / 2} ${(h * 0.3).toInt()} 250") }
            swiped = true
        }
        if (!swiped) {
            // 无 shell 授权:无障碍手势上滑(需要已开启无障碍,但不需要 Shizuku/root)。先点亮屏幕。
            val svc = com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility.instance.value
            if (svc != null) {
                runCatching {
                    @Suppress("DEPRECATION")
                    context.getSystemService(android.os.PowerManager::class.java)?.newWakeLock(
                        android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP,
                        "PainMod:WakeConvUnlock",
                    )?.acquire(5_000)
                }
                val dm = context.resources.displayMetrics
                val path = android.graphics.Path().apply {
                    moveTo(dm.widthPixels / 2f, dm.heightPixels * 0.82f)
                    lineTo(dm.widthPixels / 2f, dm.heightPixels * 0.30f)
                }
                val ok = runCatching { svc.gesture(0, path, 300) }.getOrDefault(false)
                if (ok) swiped = true
                hold(600)
            }
        }
        var unlocked = !locked()
        val deadline = System.currentTimeMillis() + 60_000L
        while (!unlocked && System.currentTimeMillis() < deadline) {
            hold(2000)
            unlocked = !locked()
        }
        return unlocked
    }

    private companion object {
        /** DeskWords 核对源保留的用户原话条数。 */
        const val SAID_LINES_KEEP = 8

        /** 磁盘上保留的挂起派单条数(跨进程接续「继续」;超过的丢最旧的)。 */
        const val PENDING_KEEP = 10

        /** 流式播报的句末切分标点:模型输出命中任一即立刻入队合成,不等全文生成完(2026-12-09)。 */
        val SENTENCE_ENDS = setOf('。', '！', '？', '；', '\n')

        /** 锁屏门控的「疑似复杂任务」提示词:已废弃(2026-12-10 预检前移替代,保留条目防误引)。 */
        @Deprecated("replaced by immediate keyguard precheck in callTool")
        val COMPLEX_HINTS = listOf("写", "整理", "搜索", "查一下并", "生成", "做一份", "计划", "分析", "邮件", "总结", "翻译", "对比")

        /** 这轮说完多久没声音就当说完了(自动收尾,免提不需要按住/松开)。
         *  2026-12-08 P0:1.5→2.0s——口音/慢语速用户的犹豫停顿不再被过早截断。 */
        const val END_SILENCE_MS = 2000L

        /** 双条件提前收句(见 [listenOnce]):电平静默 + partial 稳定,慢语速不截断、快语速不空等。 */
        const val PARTIAL_QUIET_MS = 800L
        const val PARTIAL_STABLE_MS = 1200L

        /** 整段识别(SenseVoice 等,live=false)的收句:只看电平静默,放宽容忍口述停顿。 */
        const val NONLIVE_END_SILENCE_MS = 1500L

        /** 唤醒后/说完后总共静默多久收起会话。 */
        const val TOTAL_IDLE_MS = 12_000L

        /** 电平超过这个值算「在说话」。 */
        const val VOICE_LEVEL_GATE = 0.10f

        /** 思考占位:超过这么久没出正文,气泡换成慢提示。 */
        const val SLOW_HINT_MS = 10_000L

        /** 慢提示观察的上限(超过后不再刷提示,等模型/请求自己收场)。 */
        /** 单轮模型回复总时限:模型/工具卡死时不让「思考中」无限悬挂,到点取消并语音提示(2026-12-15)。 */
        const val REPLY_TIMEOUT_MS = 45_000L

        /** 连续语气词/噪声轮次上限:允许几句「嗯/咳嗽」不结束对话,但长时间只有噪声时收场释放资源。 */
        const val NOISE_TURNS_LIMIT = 8

        const val THINKER_WATCH_MS = 120_000L

        /** 说过话后等识别结果的上限:小米云端识别(上传+往返+回传)正常 5~8s,网络慢时放宽到 15s——
         *  超时后 partial 救回仍能把已转写的内容交出去,不会出现「说完没反应」。 */
        const val RESULT_WAIT_MS = 15_000L

        /** 回复期间并行收听的单片时长:静默片段就地重开会话,防止长会话状态积累。 */
        const val REPLY_LISTEN_SLICE_MS = 4_000L

        const val WRITE_CHUNK = 8_192
    }
}

/** 无意义识别黑名单(问题 7,2026-12-10):精确命中即丢弃,不触发对话。文件级便于单测。 */
internal val MEANINGLESS_WORDS = setOf(
    "嗯", "啊", "哦", "好", "滴", "呃", "噢", "诶", "欸", "哎", "哈", "嘿", "喂",
    "嗯嗯", "哦哦", "嗯啊", "啊这", "嗯哼", "好嘞", "好吧", "哦对", "啊对",
    "句号", "空格", "逗号", "问号", "句.", "空格.", "点", "句",
)

/** 本地结束指令的统一告别:故意不包含唤醒词/助手名,避免扬声器把自己的名字念出来再次触发 KWS。 */
internal const val SLEEP_FAREWELL = "好的,我先退下了,有事再叫我。"

/**
 * 确定性结束判定(文件级便于单测)。去掉标点、空白和句末语气词后,整句必须由下面的收尾短语组成;
 * 只有「没事了」「退下」「可以结束了」这类明确收尾才算命中。
 * 不能用 substring 宽泛匹配:「没事了也别闲着,帮我查下明天天气」仍有后续任务。
 * [names] 是当前助手称呼/唤醒词,允许「退下吧琪亚娜」这种带称呼的说法;名字只在句首或句尾出现。
 */
internal fun isFarewellCommandForTest(text: String, names: List<String> = emptyList()): Boolean {
    val punctuation = Regex("[\\s。,，.、!！?？~～…—\\-]+")
    var t = text.trim().replace(punctuation, "")
    if (t.isEmpty()) return false
    // 「先这样吧/就这样吧」这类整体说法照旧算结束;单独的「这样」太容易被转写噪声/咳嗽击中,
    // 不再放进通配收尾词里(2026-12-15 实测误结束)。
    if (t in setOf("先这样", "先这样吧", "先这样了", "就这样", "就这样吧", "就这样了")) return true
    // 允许「琪亚娜你先退下」「退下吧飞轮」:称呼只在句首/句尾出现，不能夹在任务内容里。
    for (raw in names) {
        val name = raw.trim().replace(punctuation, "")
        if (name.length < 2 || name == t) continue
        if (t.startsWith(name)) t = t.substring(name.length)
        if (t.endsWith(name)) t = t.substring(0, t.length - name.length)
    }
    // 去掉不改变「结束」语义的礼貌词/语气词。剩余部分必须全部由收尾短语组成，
    // 所以「没事了帮我查天气」会剩下任务内容，不会被误判。
    for (word in listOf("我这边", "暂时", "现在", "好的", "好了", "那么", "可以", "先", "你", "您", "请", "那", "就", "我", "了", "吧", "啊", "呀")) {
        t = t.replace(word, "")
    }
    if (t.isEmpty()) return false
    val farewell = Regex("(?:没有事|没事|不需要|不用|结束|退下|睡下|隐藏|到此为止|辛苦|谢谢|感谢|再见|拜拜){1,3}")
    return farewell.matches(t)
}

/**
 * 系统云端识别残片判定(2026-12-15 实测):用的是系统识别、结果来自 partial 兜底、文本只有最后几个字,
 * 而用户实际说了至少 2 秒——几乎可以肯定是截断的尾片,不能当完整指令送模型。
 */
internal fun isTruncatedSystemFragmentForTest(text: String, partialFallback: Boolean, speechMs: Long, systemStt: Boolean): Boolean =
    systemStt && partialFallback && text.trim().length <= 6 && speechMs >= 2_000L

/** 部分识别结果合并:识别服务偶发回一个更短的尾部窗口/重排片段时,保留已有的更完整文本(2026-12-15 截断实测)。 */
internal fun preferPartialForTest(old: String, new: String): String {
    if (new.isEmpty()) return old
    if (old.isEmpty()) return new
    if (new == old) return old
    if (new.length >= old.length) return new
    if (old.contains(new) || old.endsWith(new)) return old
    if (new.length * 2 < old.length) return old
    return new
}

/** 连续语气词/咳嗽/拟声(嗯嗯嗯、咳咳、啊…、hmm 等):整句只有这些字符时按噪声处理(2026-12-15)。 */
private val NOISE_ONLY = Regex("^(?:[嗯啊哦呃噢诶欸哎哈嘿喂咳呵哼唔额]+|h+m+|a+h?|u+h?|[ue]?m+|u+m+|o+h?|e+r+)$", RegexOption.IGNORE_CASE)

/** 无意义/语气词判定:黑名单精确命中、语气/咳嗽噪声、单字符语气字、纯标点空白一律丢弃。 */
internal fun isMeaninglessForTest(text: String): Boolean {
    val t = text.replace(Regex("[\\s。,，.、!！?？~…]+$"), "").trim()
    if (t.isEmpty()) return true
    if (t in MEANINGLESS_WORDS) return true
    if (NOISE_ONLY.matches(t)) return true
    // 单字符:保留数字/英文字母/汉字数字(如"三"可能是数量指令),其余单字一律视为语气词丢弃
    if (t.length == 1) {
        val c = t[0]
        if (c in '0'..'9' || c in 'a'..'z' || c in 'A'..'Z') return false
        if (t in CHINESE_DIGIT_WORDS) return false
        return true
    }
    return false
}

/** 播后静默期(问题 2):扬声器尾音消失所需的保护窗。真机实测数秒真空期后压到 250ms
 *  (playWav 内已有 400ms 尾音余量,此层是双保险;若真机回声复现再回调)。
 *  2026-12-13 压到 120ms:整段播报已被并行收听覆盖,窗口越小,「发言结束后下一秒紧跟对话」丢字越少。 */
internal const val POST_SPEAK_GUARD_MS = 120L

/** 系统识别(小米 AIVS 单会话)路径的播后静默窗:没有并行收听覆盖,播完直接开麦,
 *  AudioTrack+扬声器尾音余量放宽到 500ms;配合不清空的回声滑窗(见主循环)防误收。 */
internal const val POST_SPEAK_GUARD_SYSTEM_MS = 500L

/** 播后静默窗口分级(2026-12-14 用户实测):本机识别路径有并行收听全程覆盖用短窗,
 *  系统识别路径无并行收听用长窗。 */
internal fun postSpeakGuardMsForTest(onDeviceListening: Boolean): Long =
    if (onDeviceListening) POST_SPEAK_GUARD_MS else POST_SPEAK_GUARD_SYSTEM_MS

/** 后台收听残留(停听一刻的 Final、扬声器余音)转用户输入前的最终过滤:
 *  与最近播报互含的一律丢弃,绝不生成虚假用户输入。 */
internal fun filterEchoBackchannelForTest(texts: List<String>, recentSpoken: String): List<String> =
    texts.filter { !isEchoOfSpeechForTest(it, recentSpoken) && !isLikelyEchoForTest(it, recentSpoken) }

/** 回声比对归一(2026-12-15 实机日志):识别引擎把「2026年」转写成「二零二六年」、「12月15日」
 *  转写成「十二月十五日」——原样互含比对全部落空,任务结果播报(日期/时长/金额密集)的回声
 *  漏进用户队列,模型重复回答自己内容。识别文本保持原样,播报文本对每个阿拉伯数字串生成
 *  「逐位读法/数值读法」两种变体(2026→二零二六,12→一二/十二),任一变体命中即判回声;
 *  专名/单位转写漂移由去数字的 4-gram 重合度兜底。 */
private val CN_NUM = mapOf('零' to 0, '一' to 1, '二' to 2, '三' to 3, '四' to 4, '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9)

private val ECHO_PUNCT = Regex("[\\s。,，.、!！?？~～…—\\-:：;；'\"“”()（）]+")

private fun cnDigitOf(c: Char): Char? = CN_NUM.entries.firstOrNull { it.value == (c - '0') }?.key

/** 数值读法(1-9999,变体用;12→十二,25→二十五,120→一百二十)。 */
private fun readCnValue(v: Int): String {
    if (v <= 0) return "零"
    val d = listOf("零", "一", "二", "三", "四", "五", "六", "七", "八", "九")
    var s = ""
    val qian = v / 1000; val bai = v % 1000 / 100; val shi = v % 100 / 10; val ge = v % 10
    if (qian > 0) s += d[qian] + "千"
    if (bai > 0) s += d[bai] + "百"
    if (shi > 1) s += d[shi] + "十" else if (shi == 1) s += "十"
    if (ge > 0) s += d[ge]
    return s
}

/** 播报文本的数字读法变体:每个数字串展开成 原样/逐位中文/数值中文,≤3 个数字串做笛卡尔组合。 */
internal fun digitVariantsForEchoForTest(recent: String): List<String> {
    val ms = Regex("\\d+").findAll(recent).toList()
    if (ms.isEmpty()) return listOf(recent)
    var acc = listOf(recent)
    if (ms.size <= 3) {
        for (m in ms) {
            val opts = listOfNotNull(m.value, m.value.map { cnDigitOf(it) ?: it }.joinToString(""), m.value.toIntOrNull()?.let(::readCnValue)).distinct()
            acc = acc.flatMap { base -> opts.map { o -> base.replaceFirst(m.value, o) } }.distinct()
        }
    } else {
        acc = listOf(recent, Regex("\\d+").replace(recent) { m -> m.value.map { cnDigitOf(it) ?: it }.joinToString("") })
    }
    return acc.take(64)
}

/** 4-gram 重合度兜底(忽略数字与中文数字字符):专名/单位转写漂移导致互含落空,但整体字词
 *  高度重合的仍是回声。真实用户应答与播报的汉字重合度远低于此(2026-12-15 实测场景)。 */
internal fun echoOverlapForTest(text: String, recent: String): Double {
    val strip = Regex("[0-9零一二三四五六七八九十百千]+")
    val t = strip.replace(ECHO_PUNCT.replace(text, ""), "")
    val r = strip.replace(ECHO_PUNCT.replace(recent, ""), "")
    if (t.length < 4 || r.length < 4) return 0.0
    var hit = 0; var total = 0; var i = 0
    while (i + 4 <= t.length) {
        total++
        if (r.contains(t.substring(i, i + 4))) hit++
        i += 2
    }
    return if (total == 0) 0.0 else hit.toDouble() / total
}

/** 回声判定(问题 2):识别文本取 12 字滑窗与最近播报比对(数字读法变体+去标点),任一命中即为播报回声。 */
internal fun isEchoOfSpeechForTest(text: String, recent: String): Boolean {
    val t = ECHO_PUNCT.replace(text, "").trim()
    if (t.length < 12 || recent.isEmpty()) return false
    return digitVariantsForEchoForTest(recent).any { v ->
        val dp = ECHO_PUNCT.replace(v, "")
        dp.contains(t.substring(0, 12)) || windowHitInVariant(t, dp)
    }
}

private fun windowHitInVariant(t: String, v: String): Boolean {
    var i = 0
    while (i + 12 <= t.length) {
        if (v.contains(t.substring(i, i + 12))) return true
        i += 4
    }
    return false
}

/**
 * 短文本回声判定(2026-12-13):12 字滑窗对短播报(「好的」「现在六点」)是盲区,而短句回声
 * 恰恰会触发插话打断,形成「回声→插话→打断播报→又回声」的死循环。这里对 ≥3 字的文本做
 * 与最近播报的互含检查——只用于并行收听的插话判定与失败救回,主收听仍用滑窗,
 * 避免把用户对模型话的正常应答误判成回声。
 */
internal fun isLikelyEchoForTest(text: String, recent: String): Boolean {
    val t = ECHO_PUNCT.replace(text, "")
    if (t.length < 2 || recent.isEmpty()) return false
    // 识别文本保持原样,播报侧生成数字读法变体(逐位/数值)任一互含即回声
    val variants = digitVariantsForEchoForTest(recent).map { ECHO_PUNCT.replace(it, "") }
    if (variants.any { it.contains(t) }) return true
    if (variants.any { t.contains(it.takeLast(24)) }) return true
    // 转写漂移兜底:专名/单位读音写法不同导致互含落空,但整体字词高度重合的仍是回声
    return echoOverlapForTest(t, recent) >= 0.6
}

/** 问题 1(用户实测 2026-12-10):单句超过 200 字即视为超长文本,播报前切分。 */
internal const val MAX_SENTENCE_CHARS = 200

/**
 * D6 打断判别核心(纯函数,供压力测试):滑窗按值排序,低半段作自播基线(下限 1.0 防"全静音播报
 * 除零"),最近 [tail] 块均值突增超 [ratio] 倍即判用户开口。窗口过短(<6 块)不判,防冷启动误判。
 */
internal fun bargeInHit(window: List<Double>, ratio: Double, tail: Int = 3): Boolean {
    if (window.size < 6) return false
    val sorted = window.sorted()
    val baseline = sorted.subList(0, sorted.size / 2).average().coerceAtLeast(1.0)
    val recent = sorted.takeLast(tail).average()
    return recent > baseline * ratio
}

/** D6 打断判别的滑窗块数(~50ms/块=500ms 窗口)与突增倍数(文件级供测试引用)。 */
internal const val MIC_WINDOW = 10
internal const val BARGE_RATIO = 2.5

/**
 * 超长句切分(问题 1):从第 max 字往前找最近的逗号/顿号/冒号断句(但不早于 40 字,
 * 避免切出过碎短句);找不到标点就按 max 硬切。无句末标点的长尾句同样适用。
 */
internal fun splitLongSentenceForTest(sentence: String, max: Int = MAX_SENTENCE_CHARS): List<String> {
    val clean = sentence.trim()
    if (clean.isEmpty()) return emptyList()
    if (clean.length <= max) return listOf(clean)
    val chunks = mutableListOf<String>()
    var rest = clean
    while (rest.length > max) {
        val cut = rest.substring(0, max).lastIndexOfAny(charArrayOf('，', ',', '、', '：', ':'))
        val at = if (cut >= 40) cut + 1 else max
        chunks.add(rest.substring(0, at).trim())
        rest = rest.substring(at).trim()
    }
    if (rest.isNotEmpty()) chunks.add(rest)
    return chunks
}

/** 单字汉字数字:数量指令场景保留(如"删三张")。 */
internal val CHINESE_DIGIT_WORDS = setOf("一", "二", "三", "四", "五", "六", "七", "八", "九", "十", "百", "千", "万")

/**
 * 电平门限放行判定(2026-12-11 用户实测修复):识别文本含 ≥2 个字/数字即视为真实语音——
 * 电平表对软语音尾音会早切(实测「没事了。」只剩 350ms),以识别结果为准;
 * 语气词黑名单(isMeaningless)与回声过滤在此之后仍会兜底。
 */
internal fun rescueShortVoice(text: String): Boolean = text.count { it.isLetterOrDigit() } >= 2
