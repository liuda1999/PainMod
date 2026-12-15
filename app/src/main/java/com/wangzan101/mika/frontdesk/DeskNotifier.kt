package com.wangzan101.mika.frontdesk

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.util.Log
import com.wangzan101.mika.R
import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.chat.SharedFile
import com.wangzan101.mika.core.agent.DeskTurn
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.frontdesk.ActionKind
import com.wangzan101.mika.core.frontdesk.DeskEvent
import com.wangzan101.mika.core.frontdesk.DeskReport
import com.wangzan101.mika.core.frontdesk.DeskSink
import com.wangzan101.mika.core.frontdesk.ReportPolicy
import com.wangzan101.mika.core.miniapp.MiniAppMark
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.i18n.trPlural
import com.wangzan101.mika.task.TaskService
import com.wangzan101.mika.ui.MarkdownModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/** 后台任务最近一轮留给汇报那一行的东西,见 [DeskNotifier.taskOutput]。 */
data class TaskOutput(val files: List<SharedFile> = emptyList(), val miniapps: List<MiniAppMark> = emptyList())

/** 一条要发出去的前台通知:点开进 [conversationId];[needsYou] 为 true 时走「需要你处理」频道。 */
data class DeskNotice(val conversationId: String, val title: String, val text: String, val needsYou: Boolean)

/**
 * 没有入口在线时前台的兜底:收尾了的汇报作为一行前台回话(`status = desk_report`)写回会话;哪些再发一条通知由
 * [ReportPolicy.notifies] 定(收尾了的、前置条件不满足的发;开始、排队、进度不发;要回答、确认、接管的由任务自己那条
 * 带按钮的通知提醒,这里不再发)。
 * 写哪些行:只写收尾的——办好了写后台给的完整结果原文,没办成写「这件:没办成…」一句。开始、排队、进度、要你处理不写
 * (聊天页的进度条和问题卡看的是任务的实时状态,不靠会话里的行)。写下的行带上那件任务最近一轮导出的文件、存和写过的小应用([taskOutput]),
 * 打开会话时下面出文件卡片、小应用卡片,和页面开着时写的一样。前台正跟着的那次运行收尾时任务不再自己发「任务完成」
 * ([DeskRegistry.reportsEnding]),所以一件任务办完只有这一条。
 * 只有这条会话没有入口接着时才会走到这里(用户没在看它),所以不管 PainMod 在不在前台都发。
 */
class DeskNotifier(
    private val conversations: ConversationStore,
    /** 语音管道没接住的结果(对话不活跃)交给完成通知链:主动开口→通讯软件→落盘(2026-12-14)。 */
    private val onUnspoken: (conversationId: String, title: String, outcome: String) -> Unit = { _, _, _ -> },
    private val notify: (DeskNotice) -> Unit,
) : DeskSink {
    /** T6.1(2026-12-10):每任务的进度语音节流时间戳(record 可能并发,用并发安全表)。 */
    private val lastProgressSay = java.util.concurrent.ConcurrentHashMap<String, Long>()

    override suspend fun record(conversationId: String, report: DeskReport) {
        val event = report.event
        if (event is DeskEvent.Queued) return
        // 漏洞 4 修复(压测 2026-12-10):任务收尾清进度节流时间戳,防 taskId 长生命周期残留
        if (event is DeskEvent.Succeeded || event is DeskEvent.Failed || event is DeskEvent.Cancelled) {
            lastProgressSay.remove(event.taskId)
        }
        // 语音进度(T6.1,2026-12-10,问题 10):用户全程只听不看,长任务跑着要让他知道还活着——
        // 进度事件按 [PROGRESS_SAY_INTERVAL_MS] 节流念出「任务名:进度」;对话不活跃时 DeskSpeechPipe 静默跳过。
        // 空转上限不用另设:core 的 StepLimit/GaveUp/noAnswer 守卫已兜底,这里只管"活着"的听感。
        if (event is DeskEvent.Progress && event.line.isNotBlank()) {
            val now = System.currentTimeMillis()
            val last = lastProgressSay[event.taskId] ?: 0L
            if (now - last >= PROGRESS_SAY_INTERVAL_MS) {
                lastProgressSay[event.taskId] = now
                DeskSpeechPipe.say("${report.title}:${event.line}")
            }
        }
        val line = line(event)
        val outcome = rowText(report)
        if (outcome != null) withContext(Dispatchers.IO) {
            val output = taskOutput(conversations, event.taskId)
            // 收尾轮 userText 写任务名而非空串:对话列表标题取首条 userText,空串会造成「空对话」卡片(改名治理 2026-12-11)
            conversations.append(conversationId, Turn(userText = report.title, outcome = outcome, status = STATUS,
                runId = DeskTurn.RUN_PREFIX + UUID.randomUUID(), deskTasks = listOf(event.taskId), miniapps = output.miniapps), output.files)
        }
        // 纯语音口头确认(交付审计 2026-12-15 P0):任务卡在等用户同意时,对话活跃就口头问一句
        // (同意说「同意」、不同意说「取消」),用户的口头回答经前台 answer_task 回到等待中的任务。
        if (event is DeskEvent.NeedsAction && event.kind == ActionKind.Confirm) {
            DeskSpeechPipe.say(tr(R.string.voice_confirm_ask, report.title))
        }
        // 语音交付(痛苦模组 2026-12-10,问题 11/D5):对话活跃时收尾结果直接整条念出来,
        // 不落"发给你/去查看"——对话不在时 say() 返回 false,交给完成通知链(2026-12-14):
        // 主动开口→机主微信→落盘记录(下次对话开场念出)。
        if (outcome != null) {
            if (!DeskSpeechPipe.say(outcome)) onUnspoken(conversationId, report.title, outcome)
        }
        // 哪些发通知由 ReportPolicy 定
        if (!ReportPolicy.notifies(event)) return
        val needsYou = event is DeskEvent.NeedsAnswer || event is DeskEvent.NeedsAction
        // 通知不渲染 Markdown:正文去掉记号;写回会话的那一行保留原文,聊天页照常渲染
        val text = MarkdownModel.toPlainText(line).ifBlank { line }
        notify(DeskNotice(conversationId, report.title, text, needsYou))
    }

    companion object {
        /** 前台兜底写回会话的那一行的状态。 */
        const val STATUS = DeskTurn.REPORT_STATUS

        /** 进度语音的最小间隔:太密打扰对话,太疏失去"活着"的信号(90 秒取中)。 */
        const val PROGRESS_SAY_INTERVAL_MS = 90_000L
        private const val TAG = "MikaDesk"

        /**
         * 收尾的汇报写回会话的那一行:办好了是完整结果原文(结果为空时退回「这件:办好了」),没办成、取消是「这件:…」一句;
         * 开始、排队、进度、要你处理不写行,为 null。
         */
        fun rowText(report: DeskReport): String? = when (val event = report.event) {
            is DeskEvent.Succeeded -> event.answer.trim().ifBlank { tr(R.string.desk_report_line, report.title, line(event)) }
            is DeskEvent.Failed, is DeskEvent.Cancelled -> tr(R.string.desk_report_line, report.title, line(event))
            else -> null
        }

        /**
         * 后台任务 [taskId](它的子会话)最近一轮留下的、汇报那一行跟着画出来的东西:导出的文件(文件卡片),
         * 存的小应用和写进小应用的几批(小应用卡片、「已记进…」那一行)。没有、读不到时为空。要读盘,别在主线程调。
         */
        fun taskOutput(conversations: ConversationStore, taskId: String): TaskOutput =
            runCatching { conversations.records(taskId).lastOrNull() }.getOrNull()
                ?.let { (turn, files) -> TaskOutput(files, turn.miniapps) } ?: TaskOutput()

        /** 一件任务这次变化的一句话(不带任务名),按界面语言。 */
        fun line(event: DeskEvent): String = when (event) {
            is DeskEvent.Started -> tr(R.string.desk_report_started)
            is DeskEvent.Queued -> trPlural(R.plurals.queue_ahead, event.position)
            is DeskEvent.Progress -> event.line
            is DeskEvent.NeedsAnswer -> tr(R.string.desk_report_needs_answer, event.prompt)
            is DeskEvent.NeedsAction -> tr(when (event.kind) {
                ActionKind.Confirm -> R.string.desk_report_needs_confirm
                ActionKind.Takeover -> R.string.desk_report_needs_takeover
                ActionKind.Prerequisite -> R.string.desk_report_needs_prerequisite
            })
            is DeskEvent.Succeeded -> tr(R.string.desk_report_succeeded, event.answer)
            is DeskEvent.Failed -> tr(R.string.desk_report_failed, event.reason)
            is DeskEvent.Cancelled -> tr(R.string.desk_report_cancelled)
        }

        /** 用任务通知的频道发出去:要你处理的走「需要你处理」,其余走结果频道;点开进那条会话。 */
        fun post(context: Context, notice: DeskNotice) {
            try {
                TaskService.ensureChannels(context)
                val channel = if (notice.needsYou) TaskService.CHANNEL_ATTENTION else TaskService.CHANNEL_RESULT
                context.getSystemService(NotificationManager::class.java).notify(TaskService.nextResultId(),
                    Notification.Builder(context, channel)
                        .setSmallIcon(R.drawable.ic_notification)
                        .setContentTitle(notice.title)
                        .setContentText(notice.text)
                        .setStyle(Notification.BigTextStyle().bigText(notice.text))
                        .setContentIntent(TaskService.openApp(context, notice.conversationId))
                        .setAutoCancel(true)
                        .build())
            } catch (e: Exception) {
                // 发不出通知(没有通知权限等)时汇报已经写回会话,打开会话照样看得到。
                Log.w(TAG, "could not post desk notice", e)
            }
        }
    }
}
