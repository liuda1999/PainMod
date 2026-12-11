package com.wangzan101.mika.card

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.i18n.trPlural
import com.wangzan101.mika.task.ConfirmationCopy
import com.wangzan101.mika.settings.ui.StatusCopy
import com.wangzan101.mika.core.agent.RunProgress
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.takeover.Takeover
import com.wangzan101.mika.task.SteerNote
import com.wangzan101.mika.chat.ui.Exchange

/**
 * 一个任务此刻的样子:编号([TaskRun.key])、所在对话、状态、接管走到哪一步;
 * 卡片还要它的目标 [goal] 和这一问一答此刻的样子 [exchange](步骤、要你做的事、结果,和对话页同一套推法)。
 * [queueAhead]/[queueBehind] 是它在接管队里前后各有几件(主屏一次只交一个 App);不在队里或不知道时 [queueAhead] 为 -1,
 * 这时按它开始等接管的先后算。[runId] 是它的运行记录(对话里记下的那一轮带着同一个编号;还没开起记录时为 null)。
 * [onScreen] 是它此刻在操作一块画面:有自己的虚拟屏([com.wangzan101.mika.task.TaskRun.displayId] 不是 -1),
 * 或正在用内置浏览器([com.wangzan101.mika.task.TaskRun.webOpen]);卡片据此选任务卡片还是对话卡片。
 * [steers] 是它进行中插的话和去向([com.wangzan101.mika.task.TaskRun.steers]),对话卡片的来回里接在原话后面。
 */
data class RunSnapshot(
    val key: String,
    val conversationId: String,
    val state: TaskState,
    val stage: Takeover.Stage = Takeover.Stage.None,
    val goal: String = "",
    val exchange: Exchange? = null,
    val queueAhead: Int = -1,
    val queueBehind: Int = 0,
    val runId: String? = null,
    val onScreen: Boolean = false,
    val steers: List<SteerNote> = emptyList(),
)

/** 一件事在卡片上的状态,按要紧程度从高到低排([ordinal] 小的先显示)。 */
enum class RunKind {
    HandedOver, NeedTakeover, NeedConfirm, NeedAnswer,
    /** 要你在手机上动一下手(如在系统的选择框里选一个),动完自动接着做。 */
    NeedStep,
    Held, Running, Done, Failed, Cancelled,
    /** 没有任务在跑,任务结束后留下的那一页在后台运行(「后台网页运行中」,绿点)。 */
    KeptPage,
    /** 没有别的事时,有判为值得提醒、还没看过的通知。不展开、不写字。 */
    Notice,
    Idle;

    /** 要你处理。App 已经交到你手上([HandedOver])是顶部那一条,不算在内。 */
    val needsYou: Boolean get() = this == NeedTakeover || this == NeedConfirm || this == NeedAnswer || this == NeedStep

    /** 还没结束(在跑、等你、等条件);[KeptPage]、[Notice]、[Idle] 不算。 */
    val active: Boolean get() = this != Done && this != Failed && this != Cancelled && this != KeptPage && this != Notice && this != Idle
}

/**
 * 卡片里的一件事:[kind]/[line] 和那件事此刻的说法一致;[startedAt] 在跑、等条件时有(显示用时);
 * [ahead]/[behind] 是接管队里排在它前面、后面还有几件(主屏一次只交一个 App)。
 */
data class CardRun(
    val run: RunSnapshot,
    val kind: RunKind,
    val line: String,
    val startedAt: Long? = null,
    val ahead: Int = 0,
    val behind: Int = 0,
)

/**
 * 一件事在卡片里的样子(单独一件、不排先后):别处只跟着一件事时用(浏览器页上那一页的对话面板)。
 * 已结束的按结束的说法;等接管的排位用它自带的队列位置。
 */
object CardRuns {
    /**
     * 单独一件事在卡片里的样子:还没结束的按此刻状态给一行([describe]),已结束的按结束的说法。
     */
    fun of(r: RunSnapshot): CardRun {
        if (r.state.ended()) {
            val (kind, text) = endedLine(r.state)
            return CardRun(r, kind, text)
        }
        val line = describe(r)
        return CardRun(r, line.kind, line.text, ahead = r.queueAhead.coerceAtLeast(0), behind = r.queueBehind)
    }

    internal fun endedLine(s: TaskState): Pair<RunKind, String> = when (s) {
        is TaskState.Succeeded -> RunKind.Done to tr(R.string.card_done_tap)
        is TaskState.Failed -> RunKind.Failed to tr(R.string.card_failed_tap)
        else -> RunKind.Cancelled to tr(R.string.card_stopped)
    }

    private class Line(val kind: RunKind, val text: String)

    private fun describe(r: RunSnapshot): Line = when (val s = r.state) {
        is TaskState.WaitingTakeover -> when (r.stage) {
            Takeover.Stage.HandedOver -> Line(RunKind.HandedOver, HANDED_OVER)
            Takeover.Stage.Waiting -> Line(
                RunKind.NeedTakeover,
                tr(R.string.card_needs_you, oneLine(s.message).ifEmpty { tr(R.string.card_handle_it) }),
            )
            // 已交还、循环还没往下走的那一小段
            Takeover.Stage.None -> Line(RunKind.Running, CONTINUING)
        }
        is TaskState.WaitingConfirmation -> Line(RunKind.NeedConfirm, tr(R.string.card_needs_ok, ConfirmationCopy.actionLabel(s.request.action)))
        is TaskState.WaitingInput -> Line(RunKind.NeedAnswer, tr(R.string.card_asks, oneLine(s.prompt)))
        is TaskState.Held -> if (s.reason.needsYou) Line(RunKind.NeedStep, tr(R.string.card_needs_you, oneLine(s.reason.why).ifEmpty { tr(R.string.card_handle_it) }))
        else Line(RunKind.Held, oneLine(s.reason.why).let { if (it.isEmpty()) tr(R.string.card_held) else tr(R.string.card_hold_why, it) })
        is TaskState.Running -> Line(RunKind.Running, runningText(s))
        else -> Line(RunKind.Running, THINKING)
    }

    val HANDED_OVER: String get() = tr(R.string.card_you_handle)
    val THINKING: String get() = tr(R.string.card_thinking)
    val PREPARING: String get() = tr(R.string.runtime_preparing)
    val CONTINUING: String get() = tr(R.string.card_run_continuing)

    /** 此刻在做什么:正在调 MCP 先说哪个连接器;回放、批量执行写进度;否则先用模型随调用写的话,再用调用里的用意,都没有用固定说法。 */
    fun runningText(s: TaskState.Running): String {
        s.mcpConnector?.let { return StatusCopy.callingMcp(it) }
        s.progress?.let { return progressText(it) }
        val said = listOfNotNull(s.narration, s.reason).map(::oneLine).firstOrNull { it.isNotEmpty() }
        return said ?: if (s.step == 0) PREPARING else THINKING
    }

    fun progressText(p: RunProgress): String = when (p) {
        is RunProgress.Replay -> tr(R.string.card_replay, p.step, p.total)
        is RunProgress.Batch -> trPlural(R.plurals.card_batch, p.steps)
        is RunProgress.Task -> StatusCopy.progress(p)
        is RunProgress.WaitingForApp -> tr(R.string.progress_waiting_app, p.app)
    }

    /** 模型写的字压成一行。 */
    private fun oneLine(s: String) = s.replace(Regex("\\s+"), " ").trim()

    private fun TaskState.ended() = this is TaskState.Succeeded || this is TaskState.Failed || this == TaskState.Cancelled
}
