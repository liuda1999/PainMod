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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    private var speaker: TtsModel? = null

    /** 问题 B(用户实测 2026-12-10):speaker 创建时的 TTS 选择;用户换了声音模型则跨会话重建。 */
    private var speakerRef: VoiceModelRef? = null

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

    /** [WakeService] 对话态每块 PCM 调用:算 RMS 入滑窗;播报期间连续突增超自播基线即判插话。 */
    fun reportMicLevel(chunk: ShortArray) {
        if (!speechGuardActive) return
        val rms = kotlin.math.sqrt(chunk.fold(0.0) { s, v -> s + v.toDouble() * v } / chunk.size)
        val hit = synchronized(micLevels) {
            micLevels.addLast(rms)
            if (micLevels.size > MIC_WINDOW) micLevels.removeFirst()
            if (micLevels.size >= MIC_WINDOW && !bargeIn) bargeInHit(micLevels.toList(), BARGE_RATIO) else false
        }
        if (hit) {
            bargeIn = true
            android.util.Log.i("WakeConv", "barge-in detected during speech")
        }
    }

    /** 唤醒命中:开一场对话(已开着就重来一轮听)。
     *  [prePcm] 是唤醒预缓冲(T2.1,问题 6):命中点前 ~600ms 的 PCM——首字丢修复的数据侧已打通,
     *  ASR 会话注入接口(stt.start 加参)下轮接入后这里传入识别会话起始。 */
    fun start(prePcm: ShortArray = ShortArray(0)) {
        pendingPrePcm = prePcm
        job?.cancel()
        job = scope.launch(Dispatchers.Default) { run() }
    }

    /** 结束当前对话并收起浮层。 */
    fun stop() {
        val current = job
        job = null
        current?.cancel()
        overlay.hide()
        active = false
    }

    private suspend fun run() {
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
                for (sentence in ttsQueue) {
                    // D6:用户已插话——丢弃剩余播报段(排干队列防错位到下一轮),立即回收听
                    if (bargeIn) {
                        runCatching { while (ttsQueue.tryReceive().isSuccess) { pending.decrementAndGet() } }
                        break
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
                        // 本句播到一半被打断:剩余段同上丢弃
                        if (bargeIn) {
                            runCatching { while (ttsQueue.tryReceive().isSuccess) { pending.decrementAndGet() } }
                            break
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
            overlay.show()
            val model = runCatching { deskModel(context) }.getOrNull()
            if (model == null) {
                overlay.assistant("对话模型还没配置:打开应用,在模型设置里录入 DeepSeek 的 API Key 再叫我", final = true)
                overlay.speaking()
                hold(5000)
                return
            }
            // 每场唤醒对话绑一条真实会话:派出的任务挂它下面,聊天页可查看结果
            if (conversationId == null || executor == null) {
                val id = ConversationStore.shared(context).newConversation()
                conversationId = id
                executor = app.desks.executor(id, deskWords)
                saidLines.clear()
            }
            if (brain == null) {
                val id = conversationId!!
                brain = LlmBrain(
                    model = model,
                    // 前台全量提示词(人格+派单工具索引):与聊天页/语音通话同一套,模型知道自己能派单办什么事
                    system = DeskPrompt.user(spoken = true, persona = com.wangzan101.mika.frontdesk.deskPersona(app), toolIndex = DeskToolIndex.text),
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
            }
            // TTS speaker 预热(2026-12-11 用户实测):懒创建把首条回复的合成启动排到播放期,
            // 实测 26s 后才建 speaker,首句前后间隔被拉长成「两次回复」的观感;会话开始即后台预创建
            scope.launch { runCatching { ensureSpeaker(false) } }
            overlay.listening()
            // 流式播报(2026-12-09 重构):模型每生成完一句(句末标点)立刻合成播放,不再等全文。
            // 管道与播放协程声明在 run() 顶部(见上);每轮收听前等 pending 归零(见回复完成后)。
            // 压测修复(2026-12-10,资源异常实锤):SenseVoice 对静音/环境音输出幻觉标点「。」,
            // 被过滤后若不计数,对话每 ~12s 空跑一轮识别推理永不结束(CPU/电池持续消耗)——
            // 连续 3 轮无有效内容即结束本场对话(屏锁随 finally 释放);用户开口即清零。
            var emptyTurns = 0
            while (coroutineContext.isActive) {
                val heard = listenOnce() ?: break // 总静默:会话结束
                if (heard.isEmpty()) {
                    if (++emptyTurns >= 3) {
                        android.util.Log.i("WakeConv", "conversation closed after $emptyTurns empty turns")
                        break
                    }
                    continue
                }
                emptyTurns = 0
                if (heard.isNotEmpty()) {
                    // 每轮开口后续期屏幕锁(上限再给 15 分钟;对话彻底结束在 finally 放开)
                    runCatching { screenLock?.acquire(15 * 60_000L) }
                    saidLines.addLast(heard)
                    while (saidLines.size > SAID_LINES_KEEP) saidLines.removeFirst()
                    overlay.user(heard, final = true)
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
                    brain!!.reply(heard, object : ReplyContext {
                        override suspend fun say(delta: String) {
                            if (reply.isEmpty()) draftSeen = true
                            reply.append(delta)
                            sentenceBuf.append(delta)
                            overlay.assistant(reply.toString(), final = false)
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
                                    if (!sleepAfterReply) {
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
                            // 语音休眠(2026-12-10 D7/D12):用户明确说退下/隐藏 → 本轮回完即结束对话态。
                            // 告别只此一条(2026-12-12 用户实测「睡下吧」后连听两条告别):模型常先说一句
                            // 「好的,我也睡下了」再调工具——它说过话就以那句为告别,这里只在模型什么都没说、
                            // 直接调了工具时才补一条;sleepAfterReply 会把模型后续的话静默(不重复 TTS)。
                            if (name == DeskTools.SLEEP) {
                                sleepAfterReply = true
                                if (reply.isBlank()) {
                                    val bye = "好的,我先退下了。定时的和要监测的事我会自己出来,叫我爱丽丝就能找到我。"
                                    overlay.assistant(bye, final = true)
                                    pending.incrementAndGet()
                                    ttsQueue.trySend(bye)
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
                    if (text.isNotEmpty()) overlay.assistant(text, final = true)
                    // 播完才回到收听:避免 TTS 回声被下一轮识别收进去
                    // (真机实测 2026-12-10:收听衔接的真空期=drain 粒度+静默期+stt.start 初始化;
                    //  粒度提到 20ms、静默期压到 250ms——playWav 内已有 400ms 尾音余量,双层足够)
                    while (coroutineContext.isActive && pending.get() > 0) delay(20)
                    // 播后静默期(问题 2,用户实测):扬声器尾音比 AudioTrack 播完判定多留的窗口,
                    // 期间不开麦,防播报后半截被误识别为用户输入再次发给智能体
                    if (recentSpoken.isNotEmpty()) {
                        delay(POST_SPEAK_GUARD_MS)
                        synchronized(recentSpoken) { recentSpoken.clear() }
                    }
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
            com.wangzan101.mika.frontdesk.DeskSpeechPipe.speaker = null
            slowWatcher?.cancel()
            runCatching { ttsQueue.close() }
            player.cancel()
            overlay.hide()
            active = false
            speechGuardActive = false
            bargeIn = false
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
        val session: SpeechSession = runCatching {
            env.stt.start(context, ref, "zh-CN", SttHooks(prePcm = pre))
        }.getOrElse {
            android.util.Log.w("WakeConv", "stt start failed for $ref, fallback to system", it)
            env.stt.start(context, SttSelectionController.SYSTEM_STT_REF, "zh-CN", SttHooks(prePcm = pre))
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
                                val text = (event.stable + event.tail).trim()
                                if (text != lastPartial) {
                                    lastPartial = text
                                    lastPartialChange = System.currentTimeMillis()
                                }
                                lastVoice = System.currentTimeMillis()
                                overlay.user(text, final = false)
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
            failure?.let {
                overlay.assistant("麦克风这轮没听清(${it.why}),再说一次", final = true)
                hold(2000)
                return ""
            }
            // 三级过滤(2026-12-10,问题 7):语气词/无意义文本/过短输入直接丢弃——
            // 不上屏、不进对话轮次;返回空串=这轮没听清,继续收听。
            val text = finalText?.trim().orEmpty()
            // 第 1/2 层(漏洞 1 修复,压测 2026-12-10):电平持续 <400ms 丢弃短促尖峰/环境噪声——
            // 只对整段引擎(!live,Level 由 PcmRecorder 逐块可靠发出)生效;流式引擎(系统识别等)
            // Level 事件频率不定,靠事件计数会误杀正常输入,由黑名单+partial 稳定性兜底
            // 2026-12-11 用户实测修复:电平表会早切(软语音尾音低于门限),「没事了。」(实测 350ms)
            // 这类多字有效文本被误杀后智能体失聪——识别已产出 ≥2 个字/数字时以文本为准放行,
            // 语气词黑名单与回声过滤仍会兜底;纯标点/单字尖峰照旧丢弃
            if (!session.live && liveVoiceMs < 400 && !rescueShortVoice(text)) {
                android.util.Log.d("WakeConv", "drop: voice too short (${liveVoiceMs}ms) text=${text.take(12)}")
                return ""
            }
            if (!session.live && liveVoiceMs < 400) {
                android.util.Log.i("WakeConv", "rescue: level ${liveVoiceMs}ms below gate but text is meaningful, accept")
            }
            if (isMeaningless(text)) return ""
            // 回声过滤(问题 2):识别文本含最近播报的 ≥12 字连续片段 → 播报尾音回声,丢弃
            val recent = synchronized(recentSpoken) { recentSpoken.toString() }
            if (isEchoOfSpeechForTest(text, recent)) return ""
            return text
        } finally {
            session.cancel()
        }
    }

    /** 无意义/语气词判定(问题 7):逻辑在 companion.isMeaningless,静态便于单测。 */
    private fun isMeaningless(text: String): Boolean = isMeaninglessForTest(text)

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
            // D6:本句播报期间开启插话判别;新句重置打断标志并清电平窗(上一段/收听期的电平不污染基线)
            speechGuardActive = true
            bargeIn = false
            synchronized(micLevels) { micLevels.clear() }
            val model = ensureSpeaker(rebuild = attempt > 0)
            if (model == null) {
                // 漏洞 2 修复(压测 2026-12-10):守卫必须随出口重置,否则收听期电平入库污染判别
                speechGuardActive = false
                return
            }
            overlay.speaking()
            val response = runCatching { model.synthesize(TtsRequest(text, voice, speed, "wav")) }.getOrNull()
            val wav = response?.let { Pcm16.parseWav(it.bytes) }
            if (wav == null) {
                if (attempt >= 1) {
                    android.util.Log.w("WakeConv", "tts synthesize failed twice, skip sentence (len=${text.length})")
                    return
                }
                attempt++
                android.util.Log.w("WakeConv", "tts synthesize failed, rebuilding speaker (attempt=$attempt)")
                continue
            }
            playWav(wav.samples, wav.sampleRate)
            speechGuardActive = false
            return
        }
    }

    private suspend fun ensureSpeaker(rebuild: Boolean): TtsModel? {
        val env = VoiceModelEnvironment.get(context)
        // 问题 B(用户实测 2026-12-10):用用户当前选择的 TTS(没选过才是系统默认),不再写死 SYSTEM_TTS_REF——
        // 唤醒对话与收尾播报/朗读必须是同一个声音;选择变了跨会话重建,不留旧引擎(conversation 是 Service 单例)
        val ref = runCatching { env.tts.current() }.getOrNull() ?: TtsSelectionController.SYSTEM_TTS_REF
        if (rebuild || speakerRef != ref) speaker = null
        val existing = speaker
        if (existing != null) return existing
        return runCatching {
            env.tts.createSpeaker(context, ref, TtsCapabilities())
        }.getOrNull()?.also {
            speaker = it
            speakerRef = ref
            android.util.Log.i("WakeConv", "tts speaker created (ref=${ref.serviceId}/${ref.modelId}, engine=${it::class.java.simpleName})")
        }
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
            while (position < samples.size && isActive && !bargeIn) {
                val written = track.write(samples, position, minOf(WRITE_CHUNK, samples.size - position))
                if (written <= 0) break
                position += written
            }
            // 音频写完等它真正播完,别截尾(2026-12-09 修:playbackHeadPosition 单位是帧=sample 数,
            // 原来误乘 2 导致提前判定播完、release 吃掉最后一个字;另留余量给输出链缓冲——
            // 问题 2(用户实测 2026-12-10):150ms 不够,扬声器尾音被麦克风收回当作用户输入,放宽到 400ms)
            // 漏洞 3 修复(压测 2026-12-10):打断时跳过播完等待与余量——否则剩余缓冲继续播数秒,打断名存实亡
            if (!bargeIn) {
                while (track.playbackHeadPosition < position && isActive) delay(50)
                delay(400)
            }
        } finally {
            runCatching { track.stop() }
            track.release()
        }
    }

    private suspend fun hold(ms: Long) = delay(ms)

    /** 锁屏判定:门控 v1 用它拦截复杂任务(解锁后放行)。 */
    private fun locked(): Boolean =
        context.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true

    /**
     * 锁屏辅助解锁的手势与等待(D9/D12 升级,2026-12-10):点亮屏幕(KEYCODE_WAKEUP)+按分辨率
     * 从屏幕下方 80% 滑到 30% 进人脸/密码/指纹验证界面——adb/shell 注入实测可行(非安全锁屏
     * 直接解锁,安全锁屏进 bouncer);≤60s 轮询(2s 间隔,D12 同款)。返回是否已解锁。
     */
    private suspend fun slideUpAndAwait(): Boolean {
        val shell = runCatching { app.phone.shellManager.commandRunner }.getOrNull()
        if (shell != null) {
            runCatching { shell.exec("input keyevent 224") }
            hold(600)
            val dims = runCatching {
                shell.exec("wm size").trim().substringAfter(" ").split("x").mapNotNull { it.trim().toIntOrNull() }
            }.getOrNull()
            val (w, h) = if (dims != null && dims.size == 2) dims[0] to dims[1] else 1080 to 2400
            runCatching { shell.exec("input swipe ${w / 2} ${(h * 0.8).toInt()} ${w / 2} ${(h * 0.3).toInt()} 250") }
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
        const val THINKER_WATCH_MS = 120_000L

        /** 说过话后等识别结果的上限:小米云端识别(上传+往返+回传)需要 5~8s,放宽到 30s。 */
        const val RESULT_WAIT_MS = 30_000L

        const val WRITE_CHUNK = 8_192
    }
}

/** 无意义识别黑名单(问题 7,2026-12-10):精确命中即丢弃,不触发对话。文件级便于单测。 */
internal val MEANINGLESS_WORDS = setOf(
    "嗯", "啊", "哦", "好", "滴", "呃", "噢", "诶", "欸", "哎", "哈", "嘿", "喂",
    "嗯嗯", "哦哦", "嗯啊", "啊这", "嗯哼", "好嘞", "好吧", "哦对", "啊对",
    "句号", "空格", "逗号", "问号", "句.", "空格.", "点", "句",
)

/** 无意义/语气词判定:黑名单精确命中、单字符语气字、纯标点空白一律丢弃。 */
internal fun isMeaninglessForTest(text: String): Boolean {
    val t = text.replace(Regex("[\\s。,，.、!！?？~…]+$"), "").trim()
    if (t.isEmpty()) return true
    if (t in MEANINGLESS_WORDS) return true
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
 *  (playWav 内已有 400ms 尾音余量,此层是双保险;若真机回声复现再回调)。 */
internal const val POST_SPEAK_GUARD_MS = 250L

/** 回声判定(问题 2):识别文本取 12 字滑窗与最近播报比对,任一命中即为播报回声。 */
internal fun isEchoOfSpeechForTest(text: String, recent: String): Boolean {
    val t = text.replace(Regex("[\\s。,，.、!！?？~…]+$"), "").trim()
    if (t.length < 12 || recent.isEmpty()) return false
    var i = 0
    while (i + 12 <= t.length) {
        if (recent.contains(t.substring(i, i + 12))) return true
        i += 4
    }
    return false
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
