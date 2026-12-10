package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.StopReason
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.run.record.RunSink
import com.wangzan101.mika.core.tool.FakeScreen
import com.wangzan101.mika.core.tool.HandBack
import com.wangzan101.mika.core.tool.HandBackOutcome
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.wangzan101.mika.core.assembly.toolDispatcher

private var seq = 0
private fun call(name: String, args: String = "{}") = Part.ToolCall("t${++seq}", name, args)
private fun tools(vararg calls: Part.ToolCall) = ModelReply(calls.toList(), StopReason.ToolUse, null)
private fun finish() = com.wangzan101.mika.core.testing.answerReply("付好了")

/**
 * 痛苦模组(2026-12-09 用户绝对指令):用户绝不碰屏幕——hand_to_user 在任何模式下都不再等人接管,
 * 一律当场按诚实失败收尾(Outcome.Failure→TaskState.Failed(GaveUp)),绝不出现 WaitingTakeover。
 * 旧的等待/交回/跳过/超时流程已整体切断,这里的测试只验证新契约。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentLoopTakeoverTest {
    private class ListSink : RunSink {
        val events = mutableListOf<RunEvent>()
        override fun event(e: RunEvent) { events += e }
    }

    private fun takeover(args: String = """{"reason":"login","message":"请登录"}""") = call("hand_to_user", args)

    @Test fun handToUserEndsTheRunHonestWithoutWaiting() = runTest {
        val main = FakeModel(tools(takeover("""{"reason":"payment","message":"请付款","item":"咖啡豆 500g ×1","amount":"¥89.00","address":"上海市某路 1 号"}""")), finish())
        val l = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE")
        val end = l.run("t")
        // 诚实失败:结局就是失败,消息里带上接管原因,绝不等待
        assertTrue(end.toString(), end is TaskState.Failed && "请付款" in end.reason && "never touches the screen" in end.reason)
        assertEquals(end, l.state.value)
    }

    @Test fun noWaitingTakeoverStateOrEventEver() = runTest {
        val sink = ListSink()
        val main = FakeModel(tools(takeover()), finish())
        val l = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", sink = sink)
        val end = l.run("t")
        assertTrue(end.toString(), end is TaskState.Failed)
        assertTrue(l.state.value is TaskState.Failed)
        // 运行记录里没有任何等待接管的状态或事件:等人路径不可达
        assertTrue(sink.events.none { it is RunEvent.Takeover })
        assertTrue(sink.events.none { it is RunEvent.State && it.name == "waiting_takeover" })
    }

    @Test fun handBackPlumbingIsUnreachable() = runTest {
        val main = FakeModel(tools(takeover()), finish())
        val l = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE")
        val end = l.run("t")
        assertTrue(end is TaskState.Failed)
        // 任务已按失败收尾;迟到的交回是无害的空操作,状态不变
        l.resumeAfterTakeover(HandBack(HandBackOutcome.complete))
        assertEquals(end, l.state.value)
        assertEquals(1, main.requests.size)
    }

    @Test fun rejectionReasonCarriesTakeoverMessage() = runTest {
        val main = FakeModel(tools(takeover("""{"reason":"captcha","message":"请完成页面上的验证"}""")), finish())
        val l = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE")
        val end = l.run("t")
        assertTrue(end.toString(), end is TaskState.Failed && "请完成页面上的验证" in end.reason && "captcha" in end.reason)
    }
}
