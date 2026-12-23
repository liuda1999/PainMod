package com.wangzan101.mika.core.navgraph

import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.run.RunId
import com.wangzan101.mika.core.run.RunSpec
import com.wangzan101.mika.core.run.record.RunRecords
import com.wangzan101.mika.core.run.record.RunSummary
import com.wangzan101.mika.core.tool.ActionPass
import com.wangzan101.mika.core.tool.FakeScreen
import com.wangzan101.mika.core.tool.ToolDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NavToolsTest {
    private class FakeRecords : RunRecords {
        override suspend fun summary(runId: String) = RunSummary(runId, "buy coffee", startedAtMs = 1)
        override suspend fun events(runId: String): List<com.wangzan101.mika.core.run.record.RunEvent> = NavFixtures.traceEvents()
        override suspend fun media(runId: String, mediaId: Int): ByteArray? = when (mediaId) {
            1 -> byteArrayOf(1); 2 -> byteArrayOf(2); 3 -> byteArrayOf(3)
            else -> null
        }
    }

    private fun store(): NavGraphStore = NavGraphStore(
        java.nio.file.Files.createTempDirectory("navtools").toFile(), TEST_DECODER)

    private fun tools(s: NavGraphStore?): ToolDispatcher = toolDispatcher(
        FakeScreen(), runSpec = RunSpec(RunId("r1"), "buy coffee", "thread"), runRecords = FakeRecords(), navGraph = s)

    private fun call(d: ToolDispatcher, name: String, args: String = "{}"): JsonObject = runBlocking {
        d.execute(Part.ToolCall("h", name, args), ActionPass())
    }.content

    private fun builtId(s: NavGraphStore): String {
        val r = call(tools(s), "nav_build", """{"navJson": ${NavFixtures.SUBMISSION_JSON}}""")
        assertTrue(r["ok"]!!.jsonPrimitive.boolean)
        return r["navId"]!!.jsonPrimitive.content
    }

    @Test fun offeredOnlyWithNavGraph() {
        val names = { d: ToolDispatcher -> d.definitions().map { it.name } }
        val s = store()
        assertTrue(names(tools(s)).containsAll(listOf("nav_trace", "nav_build", "nav_match", "nav_replay_plan", "nav_delete")))
        assertFalse(names(tools(null)).any { it.startsWith("nav_") })
    }

    @Test fun traceSummarizesThisRun() {
        val s = store()
        val r = call(tools(s), "nav_trace")
        assertTrue(r["ok"]!!.jsonPrimitive.boolean)
        assertEquals("buy coffee", r["goal"]!!.jsonPrimitive.content)
        assertEquals("com.example.shop", r["targetId"]!!.jsonPrimitive.content)
        val steps = r["steps"]!!.jsonArray
        assertEquals(2, steps.size)
        assertEquals("phone_launch_app", (steps[0] as JsonObject)["tool"]!!.jsonPrimitive.content)
        assertEquals("launch_app", (steps[0] as JsonObject)["action"]!!.jsonPrimitive.content)
        assertEquals(listOf(1, 2, 3), r["screenshots"]!!.jsonArray.map { it.jsonPrimitive.int })
    }

    @Test fun buildTwoPhaseStoresThenMatchesAndPlans() {
        val s = store()
        // 第一阶段:不带 navJson 拿轨迹
        val phase1 = call(tools(s), "nav_build")
        assertTrue(phase1["ok"]!!.jsonPrimitive.boolean)
        assertTrue("steps" in phase1)
        // 第二阶段:交三阶段产物
        val navId = builtId(s)
        // 先类后事:意图 → 目标 → 类内清单 → 匹配
        val resolve = call(tools(s), "nav_resolve", """{"intent":"在 shop 买杯咖啡 buy coffee"}""")
        assertEquals("com.example.shop", (resolve["targets"]!!.jsonArray[0] as JsonObject)["targetId"]!!.jsonPrimitive.content)
        val list = call(tools(s), "nav_list_navigations", """{"targetId":"com.example.shop"}""")
        assertEquals(navId, (list["navigations"]!!.jsonArray[0] as JsonObject)["navId"]!!.jsonPrimitive.content)
        val match = call(tools(s), "nav_match", """{"intent":"buy coffee","targetId":"com.example.shop"}""")
        assertEquals(navId, match["navId"]!!.jsonPrimitive.content)
        // 回放计划:打开 App 打头,然后宏里的点按
        val plan = call(tools(s), "nav_replay_plan", """{"navId":"$navId"}""")
        val steps = plan["steps"]!!.jsonArray
        assertEquals(2, steps.size)
        val launch = steps[0] as JsonObject
        assertEquals("launch_app", launch["action"]!!.jsonPrimitive.content)
        assertEquals("com.example.shop", (launch["args"]!!.jsonPrimitive.content.let { kotlinx.serialization.json.Json.parseToJsonElement(it).jsonObject })["package"]!!.jsonPrimitive.content)
        val tap = steps[1] as JsonObject
        assertEquals("tap", tap["action"]!!.jsonPrimitive.content)
        assertEquals("Coffee", tap["elementText"]!!.jsonPrimitive.content)
        assertEquals("Coffee list", tap["verifyText"]!!.jsonPrimitive.content)
        assertEquals(3, tap["sourceScreenshot"]!!.jsonPrimitive.int)
        assertEquals("fast", plan["lane"]!!.jsonPrimitive.content)
    }

    @Test fun reportsLearnAndStale() {
        val s = store()
        val navId = builtId(s)
        val ok = call(tools(s), "nav_report_step", """{"navId":"$navId","step":1,"ok":true,"final":true}""")
        assertEquals(1, ok["heat"]!!.jsonPrimitive.int)
        assertFalse(ok["stale"]!!.jsonPrimitive.boolean)
        val fail1 = call(tools(s), "nav_report_step", """{"navId":"$navId","step":1,"ok":false,"final":true}""")
        assertEquals(1, fail1["consecutiveFailRuns"]!!.jsonPrimitive.int)
        val fail2 = call(tools(s), "nav_report_step", """{"navId":"$navId","step":1,"ok":false,"final":true,"note":"按钮挪位了"}""")
        assertTrue(fail2["stale"]!!.jsonPrimitive.boolean)
        // stale 之后计划带重学提示,车道是 learn
        val plan = call(tools(s), "nav_replay_plan", """{"navId":"$navId"}""")
        assertEquals("learn", plan["lane"]!!.jsonPrimitive.content)
        assertTrue("staleNote" in plan)
    }

    @Test fun reportRejectsOutOfRangeStep() {
        val s = store()
        val navId = builtId(s)
        // 计划共 2 步(打开 App + 点按):不存在的步号直接拒,不静默接受
        val bad = call(tools(s), "nav_report_step", """{"navId":"$navId","step":99,"ok":true}""")
        assertFalse(bad["ok"]!!.jsonPrimitive.boolean)
        assertEquals("step_not_found", bad["error"]!!.jsonPrimitive.content)
        val zero = call(tools(s), "nav_report_step", """{"navId":"$navId","step":0,"ok":true}""")
        assertFalse(zero["ok"]!!.jsonPrimitive.boolean)
        val ok = call(tools(s), "nav_report_step", """{"navId":"$navId","step":2,"ok":true,"final":true}""")
        assertTrue(ok["ok"]!!.jsonPrimitive.boolean)
    }

    @Test fun navJsonAcceptsStringAndReportsPreciseErrors() {
        val s = store()
        // navJson 也可以传 JSON 字符串(常见于把三阶段产物整体序列化后再传)
        val asString = Json.encodeToString(kotlinx.serialization.json.JsonPrimitive.serializer(), kotlinx.serialization.json.JsonPrimitive(NavFixtures.SUBMISSION_JSON))
        val r = call(tools(s), "nav_build", """{"navJson": $asString}""")
        assertTrue(r["ok"]!!.jsonPrimitive.boolean)
        // 字符串里语法坏了:指明是 JSON 语法错误(带解析器给的偏移),而不是笼统的「must be a JSON object」
        val broken = call(tools(s), "nav_build", """{"navJson": "{\"drafts\": [}"}""")
        assertFalse(broken["ok"]!!.jsonPrimitive.boolean)
        assertEquals("nav_json_syntax", broken["error"]!!.jsonPrimitive.content)
        assertTrue(broken["message"]!!.jsonPrimitive.content.contains("navJson is a string but not valid JSON"))
        // 是合法 JSON 但不是对象:指明实际类型
        val arr = call(tools(s), "nav_build", """{"navJson": "[]"}""")
        assertEquals("nav_json_invalid", arr["error"]!!.jsonPrimitive.content)
        assertTrue(arr["message"]!!.jsonPrimitive.content.contains("an array"))
        val num = call(tools(s), "nav_build", """{"navJson": 7}""")
        assertEquals("nav_json_invalid", num["error"]!!.jsonPrimitive.content)
    }

    @Test fun targetsAndListCarryTimestamps() {
        val s = store()
        val navId = builtId(s)
        val list = call(tools(s), "nav_list_navigations", """{"targetId":"com.example.shop"}""")
        val brief = list["navigations"]!!.jsonArray[0] as JsonObject
        val created = brief["createdAtMs"]!!.jsonPrimitive.long
        val updated = brief["updatedAtMs"]!!.jsonPrimitive.long
        assertTrue(created > 0)
        assertEquals(created, updated)
        val t = call(tools(s), "nav_targets")["targets"]!!.jsonArray[0] as JsonObject
        assertEquals(created, t["createdAtMs"]!!.jsonPrimitive.long)
        // 从未用过:没有 lastUsedAtMs
        assertFalse("lastUsedAtMs" in t)
        call(tools(s), "nav_report_step", """{"navId":"$navId","step":2,"ok":true,"final":true}""")
        val t2 = call(tools(s), "nav_targets")["targets"]!!.jsonArray[0] as JsonObject
        assertTrue(t2["lastUsedAtMs"]!!.jsonPrimitive.long > 0)
    }

    @Test fun buildRejectsInvalidPayloadWithProblems() {
        val s = store()
        val broken = NavFixtures.SUBMISSION_JSON.replace("\"entryPageId\": \"p1\"", "\"entryPageId\": \"pX\"")
        val r = call(tools(s), "nav_build", """{"navJson": $broken}""")
        assertFalse(r["ok"]!!.jsonPrimitive.boolean)
        assertEquals("nav_invalid", r["error"]!!.jsonPrimitive.content)
        assertTrue(r["message"]!!.jsonPrimitive.content.contains("entryPageId"))
    }

    @Test fun viewScreensAttachesImages() {
        val result = runBlocking { tools(store()).execute(Part.ToolCall("h", "nav_view_screens", """{"ids":[1,9]}"""), ActionPass()) }
        val r = result.content
        assertFalse(r["ok"]!!.jsonPrimitive.boolean)
        assertEquals(1, result.images.size)
        assertEquals(listOf(1), r["screenshots"]!!.jsonArray.map { (it as JsonObject)["id"]!!.jsonPrimitive.int })
        assertEquals(listOf(9), r["missing"]!!.jsonArray.map { it.jsonPrimitive.int })
        val clean = call(tools(store()), "nav_view_screens", """{"ids":[2]}""")
        assertTrue(clean["ok"]!!.jsonPrimitive.boolean)
    }

    @Test fun deleteRemovesThenTargetsEmpty() {
        val s = store()
        val navId = builtId(s)
        val r = call(tools(s), "nav_delete", """{"navId":"$navId"}""")
        assertTrue(r["ok"]!!.jsonPrimitive.boolean)
        // 删的是该目标下最后一条导航:目标条目也一起从目录移除,不留空壳与旧标签
        val targets = call(tools(s), "nav_targets")
        assertTrue(targets["targets"]!!.jsonArray.isEmpty())
        // 两个都给、或都没给 → 拒
        val bad = call(tools(s), "nav_delete", """{"navId":"x","targetId":"y"}""")
        assertEquals("invalid_arguments", bad["error"]!!.jsonPrimitive.content)
    }

    @Test fun resolveSaysWhatToDoWhenNothingStored() {
        val r = call(tools(store()), "nav_resolve", """{"intent":"buy coffee"}""")
        assertTrue("message" in r)
    }

    @Test fun quickIndexReplayPlanCarriesGuardAndNeverPinsOldMediaId() {
        val s = store()
        val outcome = AutoNav.build("20261224-020500-3sfla8", "删除相册中最近的一张截图",
            NavFixtures.mediaDeleteEvents(), NavGraphState(), 100L) { if (it == "com.miui.gallery") "相册" else it }!!
        assertTrue(s.appendAll(outcome.events))
        val plan = call(tools(s), "nav_replay_plan", """{"navId":"${outcome.navId}"}""")
        assertTrue(plan["ok"]!!.jsonPrimitive.boolean)
        assertEquals("quick", plan["kind"]!!.jsonPrimitive.content)
        assertTrue(plan["destructive"]!!.jsonPrimitive.boolean)
        val steps = plan["steps"]!!.jsonArray
        assertEquals(3, steps.size)
        val delete = steps[2] as JsonObject
        assertEquals("phone_data_write", delete["tool"]!!.jsonPrimitive.content)
        assertEquals(true, delete["destructive"]!!.jsonPrimitive.boolean)
        assertTrue(delete["args"]!!.jsonPrimitive.content.contains("{{step2.newestScreenshot.id}}"))
        val guard = plan["guard"]!!.jsonObject
        assertEquals("delete_newest_screenshot", guard["kind"]!!.jsonPrimitive.content)
        assertEquals(true, guard["singleItem"]!!.jsonPrimitive.boolean)
        assertEquals(true, guard["onlyScreenshot"]!!.jsonPrimitive.boolean)
        assertEquals(1, guard["maxDeleted"]!!.jsonPrimitive.int)
        assertFalse(plan.toString().contains("1000016692"))
        // 快捷索引按 quick.steps 计步:第 3 步可回报,第 4 步越界
        val report = call(tools(s), "nav_report_step", """{"navId":"${outcome.navId}","step":3,"ok":true,"final":true}""")
        assertTrue(report["ok"]!!.jsonPrimitive.boolean)
        val bad = call(tools(s), "nav_report_step", """{"navId":"${outcome.navId}","step":4,"ok":true}""")
        assertEquals("step_not_found", bad["error"]!!.jsonPrimitive.content)
        // 匹配仍可用:同义任务能命中该快捷索引
        val match = call(tools(s), "nav_match", """{"intent":"删除相册中最近的一张截图","targetId":"com.miui.gallery"}""")
        assertEquals(outcome.navId, match["navId"]!!.jsonPrimitive.content)
        assertEquals(true, match["destructive"]!!.jsonPrimitive.boolean)
    }
}
