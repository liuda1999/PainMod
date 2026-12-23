package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.learn.replay.Events
import com.wangzan101.mika.core.learn.replay.MemRoutes
import com.wangzan101.mika.core.learn.replay.Notes
import com.wangzan101.mika.core.learn.replay.RouteMatcher
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.StopReason
import com.wangzan101.mika.core.navgraph.EdgeNode
import com.wangzan101.mika.core.navgraph.MacroStep
import com.wangzan101.mika.core.navgraph.NavGraphStore
import com.wangzan101.mika.core.navgraph.NavStats
import com.wangzan101.mika.core.navgraph.NavigationAdded
import com.wangzan101.mika.core.navgraph.NavigationRecord
import com.wangzan101.mika.core.navgraph.PageNode
import com.wangzan101.mika.core.navgraph.TargetUpserted
import com.wangzan101.mika.core.navgraph.TraceAction
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.tool.FakeScreen
import com.wangzan101.mika.core.testing.answerReply
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class AgentLoopNavOpeningTest {
    private fun store(stale: Boolean = false): NavGraphStore {
        val s = NavGraphStore(Files.createTempDirectory("navopen").toFile(), null)
        val rec = NavigationRecord(
            navId = "nav-abc123", targetId = "com.example.shop", goal = "buy coffee", title = "Buy coffee",
            createdAtMs = 1, updatedAtMs = 1, entryPageId = "p1",
            pages = listOf(PageNode("p1", title = "Home"), PageNode("p2", title = "Coffee list")),
            edges = listOf(EdgeNode("p1", TraceAction.tap, "Coffee", "p2", "confirmed")),
            macro = listOf(MacroStep(1, TraceAction.tap, "Coffee", argsJson = """{"text":"美式"}""", fromPage = "p1", toPage = "p2", verifyText = "Coffee list")),
            stats = NavStats(conf = 1.0, stale = stale),
        )
        s.appendAll(listOf(TargetUpserted(1, "com.example.shop", "Example Shop"), NavigationAdded(2, rec)))
        return s
    }

    private fun promptText(model: FakeModel): String =
        model.requests.first().flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }

    @Test fun matchingTaskGetsPlanInjectedBeforeFirstModelCall() {
        val sink = Events()
        val model = FakeModel(answerReply("好了"))
        runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", sink = sink, navGraph = store()).run("帮我 buy coffee")
        }
        // 不靠模型自觉:第一次模型调用前代码就已把回放计划作为说明放进上下文
        val prompt = promptText(model)
        assertTrue(prompt, prompt.contains("A stored shortcut navigation matches this task"))
        assertTrue(prompt, prompt.contains("nav-abc123"))
        assertTrue(prompt, prompt.contains("1. launch_app"))
        assertTrue(prompt, prompt.contains("""2. tap 「Coffee」 args={"text":"美式"}"""))
        // 运行记录里也留一条 nav_opening 状态
        assertTrue(sink.all.any { it is RunEvent.State && it.name == "nav_opening" && it.detail.contains("nav-abc123") })
    }

    @Test fun unrelatedTaskGetsNoOpeningNotice() {
        val sink = Events()
        val model = FakeModel(answerReply("好了"))
        runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", sink = sink, navGraph = store()).run("帮我订一张去上海的机票")
        }
        assertFalse(promptText(model).contains("shortcut navigation"))
        assertTrue(sink.all.none { it is RunEvent.State && it.name == "nav_opening" })
    }

    @Test fun staleNavigationWarnsInInjectedPlan() {
        val model = FakeModel(answerReply("好了"))
        runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", navGraph = store(stale = true)).run("buy coffee")
        }
        assertTrue(promptText(model).contains("This navigation is stale"))
    }

    @Test fun routeReplaySuppressesNavigationOpening() {
        val task = "在备忘录里写今天天气不错"
        val pick = """{"route": 1, "slots": ["今天天气不错"]}"""
        val matcher = FakeModel(ModelReply(listOf(Part.Text(pick)), StopReason.EndTurn, null))
        val model = FakeModel(ModelReply(listOf(Part.Text("写好了,屏上有新笔记")), StopReason.EndTurn, null))
        val s = NavGraphStore(Files.createTempDirectory("navopen").toFile(), null)
        s.appendAll(listOf(
            TargetUpserted(1, "com.notes", "备忘录"),
            NavigationAdded(2, NavigationRecord("nav-notes", "com.notes", task, createdAtMs = 1, updatedAtMs = 1, entryPageId = "p1",
                pages = listOf(PageNode("p1")), edges = emptyList(), macro = emptyList())),
        ))
        val sink = Events()
        runBlocking {
            AgentLoop(model, toolDispatcher(Notes.screen()), "BASE", sink = sink, flags = SpeedFlags(replay = true),
                routes = RouteMatcher(matcher, MemRoutes(Notes.route()), null), navGraph = s).run(task)
        }
        assertTrue(matcher.requests.isNotEmpty())
        assertTrue(sink.all.any { it is RunEvent.Replay })
        // 经验路线已经回放过了:快捷导航钩子避让,两者不叠加
        assertFalse(promptText(model).contains("shortcut navigation"))
        assertEquals(0, sink.all.count { it is RunEvent.State && it.name == "nav_opening" })
    }
}
