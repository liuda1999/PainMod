package com.wangzan101.mika.card

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.ui.geometry.Rect
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.voice.HoldToTalk
import com.wangzan101.mika.voice.SpeechEndDetector
import com.wangzan101.mika.voice.SpeechEngineSpec
import com.wangzan101.mika.voice.SpeechEvent
import com.wangzan101.mika.voice.VoiceSource
import com.wangzan101.mika.voice.ui.VoiceCopy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 按住说话(助手面板与各处输入共用):松开时手指落在哪([drop])、发出后闪的那句([sent]),
 * 一次说话的会话和界面状态([HoldTalk],状态机用和输入栏同一个 [HoldToTalk])。
 * 说完交给谁、怎么发由调用方定。
 */
class HoldTalk(
    private val context: Context,
    private val voice: () -> VoiceSource,
    private val scope: CoroutineScope,
    private val onResult: (Drop, HoldToTalk.State) -> Unit,
    /** 有没有录音权限(测试里换掉,不用真的去授权)。 */
    private val micGranted: () -> Boolean = { context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED },
) {
    /** 松开时:直接发出、打开输入框接着改、丢掉。 */
    enum class Drop { Send, Edit, Cancel }

    /** [begin] 的结果:开始了,或者为什么没开始。 */
    sealed interface Begin {
        data object Started : Begin
        data object NoPermission : Begin
        data class Unavailable(val why: SpeechEngineSpec.Why) : Begin
    }

    // 「太短」从手指按下算:开始听时已经按了 HOLD_MS,状态机只再数剩下的
    val hold = HoldToTalk(clock = SystemClock::elapsedRealtime, maxMs = MAX_MS, minMs = MIN_TOTAL_MS - HOLD_MS)

    /** 面板在显示(按着、或松开后在转)。 */
    var active by mutableStateOf(false)
        private set
    /** 已松开(或读屏的「发出」),在等字。 */
    var released by mutableStateOf(false)
        private set
    var byTouch by mutableStateOf(true)
        private set
    var aim by mutableStateOf(Drop.Send)
        private set
    var title by mutableStateOf("")
    var engine by mutableStateOf("")
        private set

    /** 两个落点在屏幕上的位置,面板排好版后报上来。 */
    var cancelAt = Rect.Zero
    var editAt = Rect.Zero

    private var drop: Drop? = null
    private var collector: Job? = null
    private var ticker: Job? = null
    private var watcher: Job? = null
    /** 松开后等结果的兜底,见 [armWatchdog];[waitMs] 按这次用的引擎定。 */
    private val watchdog = VoiceWait(scope) {
        if (!active || !released) return@VoiceWait
        val at = drop ?: aim
        abort()
        onResult(at, HoldToTalk.State.Problem(null))
    }
    private var waitMs = WAIT_PROVIDER_MS
    private var startedAt = 0L

    /** 能不能用、有没有录音权限:都行才开始听。 */
    fun begin(title: String, byTouch: Boolean): Begin {
        if (active && !released) return Begin.Started
        val source = voice()
        val spec = source.spec()
        if (spec is SpeechEngineSpec.Unavailable) return Begin.Unavailable(spec.why)
        if (!micGranted()) return Begin.NoPermission
        // 上一段松开后还在转(服务商卡住、或自带识别在收尾):用户重新按,上一段不要了;会话由 press 取消
        if (active) stop()
        hold.reset()
        val session = source.start()
        this.title = title
        this.byTouch = byTouch
        engine = VoiceCopy.engine(spec)
        waitMs = when (spec) {
            is SpeechEngineSpec.System -> WAIT_SYSTEM_MS
            is SpeechEngineSpec.Provider -> WAIT_PROVIDER_MS
            else -> WAIT_STREAM_MS
        }
        aim = Drop.Send
        drop = null
        released = false
        cancelAt = Rect.Zero
        editAt = Rect.Zero
        startedAt = SystemClock.elapsedRealtime()
        hold.press(session)
        active = true
        // 没有手指按着、引擎又不会自己断句(除手机自带识别以外的都不会):按音量判断说完了,和会话自己结束一样当「发出」
        val endOf = if (!byTouch && spec !is SpeechEngineSpec.System) SpeechEndDetector() else null
        collector = scope.launch {
            session.events.collect {
                hold.onEvent(it)
                if (it is SpeechEvent.Level && endOf?.onLevel(it.value, SystemClock.elapsedRealtime()) == true) finish(Drop.Send)
            }
        }
        watcher = scope.launch {
            hold.state.collect { s ->
                // 读屏没有手指可等:会话自己结束了就当按了「发出」
                if (s is HoldToTalk.State.Listening && s.ended && !this@HoldTalk.byTouch) finish(Drop.Send)
                if (s is HoldToTalk.State.Done || s is HoldToTalk.State.Problem) {
                    val d = drop ?: aim
                    stop()
                    hold.reset()
                    onResult(d, s)
                }
            }
        }
        ticker = scope.launch {
            while (active && !released) {
                delay(TICK_MS)
                // 到点按此刻的落点收尾(状态机到点也会自己松开,但它不知道落点)
                val unlimited = (hold.state.value as? HoldToTalk.State.Listening)?.unlimited == true
                if (!unlimited && SystemClock.elapsedRealtime() - startedAt >= MAX_MS) finish(aim) else hold.tick()
            }
        }
        return Begin.Started
    }

    /** 手指移到了屏幕上的 ([x],[y])。 */
    fun move(x: Float, y: Float, slopPx: Int) {
        if (!active || released || !byTouch) return
        aim = drop(x, y, cancelAt, editAt, slopPx)
        // 状态机也要知道手指在不在取消上:会话在按着时出错,停在取消上就不提示
        hold.armCancel(aim == Drop.Cancel)
    }

    /** 松开(或读屏的「发出」):取消就丢掉,否则收尾等字。 */
    fun finish(at: Drop) {
        if (!active || released) return
        if (at == Drop.Cancel) {
            abort()
            return
        }
        aim = at
        drop = at
        released = true
        hold.armCancel(false)
        hold.release()
        armWatchdog()
    }

    /**
     * 松开后的兜底:引擎自己的收尾时限(自带识别 2 秒,流式连接加收尾约 20 秒,整段转写 30 秒)之外再留一点余量,
     * 到点还没交出结果就收起面板、当没听清。会话卡住时面板不会一直停在「转文字…」留在屏幕上。
     */
    private fun armWatchdog() {
        if (!active || !released) return
        watchdog.arm(waitMs)
    }

    /** 这一段不要了(拖到取消、触摸被系统收走)。可以重复调。 */
    fun abort() {
        stop()
        hold.dispose()
    }

    private fun stop() {
        active = false
        released = false
        drop = null
        ticker?.cancel()
        ticker = null
        watcher?.cancel()
        watcher = null
        collector?.cancel()
        collector = null
        watchdog.cancel()
    }

    companion object {
        /** 按住不动这么久才算长按(毫秒)。 */
        const val HOLD_MS = 400L
        /** 从手指按下算,不到这么久松开就当没听清。 */
        const val MIN_TOTAL_MS = 500L
        const val MAX_MS = 60_000L
        private const val TICK_MS = 100L
        /** 松开后等结果的上限,在引擎自己的收尾时限上各留一点余量(见 [armWatchdog])。 */
        private const val WAIT_SYSTEM_MS = 8_000L
        private const val WAIT_STREAM_MS = 25_000L
        private const val WAIT_PROVIDER_MS = 35_000L

        /** 最多带几个字。 */
        private const val SENT_CHARS = 12

        /**
         * 手指在屏幕上的位置 ([x],[y]) 落在哪:两个圆各自外扩 [slopPx] 算命中,其余是发送。
         * 圆还没排好版(空的)时不算命中,免得面板刚出来那一下误判。
         */
        fun drop(x: Float, y: Float, cancel: Rect, edit: Rect, slopPx: Int): Drop {
            fun Rect.hit() = !isEmpty && x >= left - slopPx && x <= right + slopPx && y >= top - slopPx && y <= bottom + slopPx
            return when {
                cancel.hit() -> Drop.Cancel
                edit.hit() -> Drop.Edit
                else -> Drop.Send
            }
        }

        /** 发出后闪的那句:插话、回答还是发出,后面带说的话的前几个字。 */
        fun sent(kind: CardInputKind, text: String): String {
            val head = text.trim().let { if (it.length > SENT_CHARS) it.take(SENT_CHARS) + "…" else it }
            return when (kind) {
                CardInputKind.Steer -> tr(R.string.voice_steered, head)
                CardInputKind.Answer -> tr(R.string.voice_answered, head)
                CardInputKind.Continue, CardInputKind.Start -> tr(R.string.voice_sent, head)
            }
        }
    }
}

/**
 * 松开后等结果:到 [ms] 还没有人取消就调 [onTimeout]。
 * [arm] 重新计时(上一次作废);会话交出结果、重新按住、面板收起时 [cancel]。
 */
internal class VoiceWait(private val scope: CoroutineScope, private val onTimeout: () -> Unit) {
    private var job: Job? = null

    fun arm(ms: Long) {
        cancel()
        job = scope.launch {
            delay(ms)
            onTimeout()
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
    }
}
