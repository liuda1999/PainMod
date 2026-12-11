package com.wangzan101.mika.card

import android.widget.Toast
import com.wangzan101.mika.R
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.chat.ui.ChatViewModel
import com.wangzan101.mika.chat.ui.Exchange
import com.wangzan101.mika.chat.ui.ExchangeStatus
import com.wangzan101.mika.chat.UserScreenSend
import com.wangzan101.mika.core.assembly.knownTools
import com.wangzan101.mika.core.screen.user.CapturedScreen
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.task.ConfirmationNotifier
import com.wangzan101.mika.task.TaskRun
import com.wangzan101.mika.task.TaskService
import com.wangzan101.mika.ui.ToolLabels
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * 别处(默认数字助理)交来的一句话 [words] 和此刻的屏幕 [shot](没有时只发字):有要你插话或回答的任务就交给它,
 * 否则接着用户此刻在的那个对话、没有就新开一个。暂停 PainMod、教学中不发,提示一句、返回 false;
 * 发出后用这句话交给了谁调 [sent]。在主线程调,跑在 App 的长寿命协程里(助手面板收起也不打断)。
 */
object HandOff {
    fun send(context: android.content.Context, shot: CapturedScreen?, words: String, sent: (CardInputKind) -> Unit): Boolean {
        val app = context.applicationContext as? MikaApp ?: return false
        // 暂停了 PainMod、或在教 PainMod 时不发:提示一句,返回 false(面板留着)
        if (com.wangzan101.mika.settings.MikaPause.get(context).paused()) {
            Toast.makeText(context, tr(R.string.pause_blocked_task), Toast.LENGTH_LONG).show()
            return false
        }
        if (app.teachReady && app.teach.blocksTasks()) {
            Toast.makeText(context, tr(R.string.teach_blocked_task), Toast.LENGTH_LONG).show()
            return false
        }
        app.appScope.launch {
            val runs = app.taskState.runs.value
            val toolLabels = ToolLabels(knownTools())
            val appLabels = HashMap<String, String>()
            fun appLabel(pkg: String): String = appLabels.getOrPut(pkg) { ConfirmationNotifier.appLabel(context, pkg) }
            // 各任务此刻的样子(和对话页同一套推法),要你处理/在跑的排前面
            val briefs = runs.map { r -> brief(r, toolLabels, ::appLabel) }.map(CardRuns::of)
                .sortedWith(compareBy({ it.kind.ordinal }, { runs.indexOfFirst { r -> r.key == it.run.key } }))
            val card = briefs.firstOrNull { Cards.input(CardView.Detail(it, Cards.content(it))) != null }
            if (card == null) {
                // 没有可插话的任务:发进此刻的对话(没有就新开一个),带屏幕时写成带屏幕的一句话
                val currentOrNew = {
                    (app.conversations.currentChat() as? com.wangzan101.mika.chat.CurrentChat.Open)?.id
                        ?: app.conversations.newConversation()
                }
                if (shot == null) {
                    TaskService.start(context, words, currentOrNew())
                    sent(CardInputKind.Start)
                } else UserScreenSend.send(context, app.appScope, shot, words, conversationId = currentOrNew, onExpired = {}) { text, conversationId ->
                    TaskService.start(context, text, conversationId)
                    sent(CardInputKind.Start)
                }
                return@launch
            }
            val kind = Cards.input(CardView.Detail(card, Cards.content(card)))!!.kind
            if (shot == null) {
                submit(context, card, kind, words)
                sent(kind)
                return@launch
            }
            // 带着屏幕:存进那件事所在的对话(没有就新开一个),写成带屏幕的一句话发出
            UserScreenSend.send(
                context, app.appScope, shot, words,
                conversationId = { card.run.conversationId },
                onExpired = {},
            ) { text, conversationId ->
                if (kind == CardInputKind.Answer) TaskService.answer(context, text, card.run.key)
                else TaskService.start(context, text, conversationId)
                sent(kind)
            }
        }
        return true
    }

    /** 按输入框此刻交给谁([kind])发出 [words]。 */
    private fun submit(context: android.content.Context, card: CardRun, kind: CardInputKind, words: String) {
        val run = card.run
        when (kind) {
            CardInputKind.Steer -> TaskService.start(context, words, run.conversationId, messageId = UUID.randomUUID().toString())
            CardInputKind.Answer -> TaskService.answer(context, words, run.key)
            CardInputKind.Continue, CardInputKind.Start -> TaskService.start(context, words, run.conversationId)
        }
    }

    /** 一个任务此刻的样子:和对话页同一套推法(步骤、要你做的事、结果)。 */
    private fun brief(r: TaskRun, toolLabels: ToolLabels, appLabel: (String) -> String): RunSnapshot {
        val before = Exchange(r.shownGoal, emptyList(), ExchangeStatus.Working, live = true)
        val exchange = ChatViewModel.reduce(before.copy(activities = r.activities.value), r.state.value, appLabel, toolLabels::label)
        return RunSnapshot(
            r.key, r.conversationId, r.state.value, r.takeoverStage.value, r.shownGoal, exchange,
            runId = r.runId.value, onScreen = r.displayId.value >= 0 || r.webOpen.value, steers = r.steers.value,
        )
    }
}
