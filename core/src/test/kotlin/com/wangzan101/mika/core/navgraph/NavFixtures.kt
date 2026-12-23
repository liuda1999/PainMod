package com.wangzan101.mika.core.navgraph

import com.wangzan101.mika.core.learn.replay.Anchors
import com.wangzan101.mika.core.learn.replay.Selector
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.screen.observation.Place

/** 各测试共用的三阶段产物与轨迹事件。 */
object NavFixtures {
    val SUBMISSION_JSON = """
    {
      "targetId": "com.example.shop",
      "label": "Example Shop",
      "goal": "buy coffee",
      "title": "Buy coffee",
      "drafts": [
        {"draftId": "d1", "sourceImage": "1",
         "pageIdentity": {"title": "Home", "stableFeatures": ["nav bar"]},
         "regions": [
           {"regionId": "r1", "role": "target", "elements": [
             {"elementId": "e1", "role": "button", "text": "Menu"},
             {"elementId": "e2", "role": "button", "text": "Coffee"}]},
           {"regionId": "r2", "role": "other", "bbox": [0, 0, 100, 100]}],
         "uiTree": [
           {"id": "e1", "role": "button", "text": "Menu"},
           {"id": "e2", "role": "button", "text": "Coffee"}]},
        {"draftId": "d2", "sourceImage": "2",
         "pageIdentity": {"title": "Coffee list", "stableFeatures": ["list"]},
         "regions": [{"regionId": "r1", "role": "target",
           "elements": [{"elementId": "e1", "role": "item", "text": "Latte"}]}],
         "uiTree": [{"id": "e1", "role": "item", "text": "Latte"}]}
      ],
      "mergeIndex": {"groups": [
        {"pageId": "p1", "draftIds": ["d1"], "relation": "standalone"},
        {"pageId": "p2", "draftIds": ["d2"], "relation": "standalone"}]},
      "mergedPages": [
        {"pageId": "p1", "title": "Home", "draftIds": ["d1"],
         "uiTree": [{"id": "e1", "role": "button", "text": "Menu"}, {"id": "e2", "role": "button", "text": "Coffee"}]},
        {"pageId": "p2", "title": "Coffee list", "draftIds": ["d2"],
         "uiTree": [{"id": "e1", "role": "item", "text": "Latte"}]}
      ],
      "design": {
        "entryPageId": "p1",
        "pageHierarchy": [{"pageId": "p1", "depth": 0}, {"pageId": "p2", "depth": 1, "parentId": "p1"}],
        "transitions": [{"fromPage": "p1", "action": "tap", "elementId": "e2", "toPage": "p2", "status": "confirmed"}]
      }
    }
    """.trimIndent()

    fun submission(): NavSubmission = NavJson.decodeFromString(NavSubmission.serializer(), SUBMISSION_JSON)

    /** 通过数据接口(media 查询 + media_delete)删除相册最近一张截图的运行事件。 */
    fun mediaDeleteEvents(goal: String = "删除相册中最近的一张截图"): List<RunEvent> = listOf(
        RunEvent.TaskStarted(1, goal, "m"),
        RunEvent.State(2, "app_candidates", "com.miui.gallery"),
        RunEvent.ModelReply(3, 1, "", "phone_data_read", """{"kind":"media","type":"image","query":"截图","limit":20,"reason":"查找相册中最近的截图"}""", null, null, null),
        RunEvent.ToolResult(4, 1, "phone_data_read", """{"ok":true,"count":0,"files":[]}""", null, null, durationMs = 10),
        RunEvent.ModelReply(5, 2, "", "phone_data_read", """{"kind":"media","type":"image","query":"screenshot_20261212_175552","reason":"取该截图的媒体 id"}""", null, null, null),
        RunEvent.ToolResult(6, 2, "phone_data_read", """{"ok":true,"count":1,"files":[{"id":"1000016692","name":"screenshot_20261212_175552.png","folder":"Pictures/Screenshots/"}]}""", null, null, durationMs = 10),
        RunEvent.ModelReply(7, 3, "", "phone_data_write", """{"kind":"media_delete","id":"1000016692","reason":"删除最近的一张截图"}""", null, null, null),
        RunEvent.ToolResult(8, 3, "phone_data_write", """{"ok":true,"id":"1000016692","recordDeleted":true,"fileDeleted":false}""", null, null, durationMs = 10),
        RunEvent.TaskEnded(9, "succeeded", "已删除"),
    )

    /** 打开 App、读一屏、点一下(带前后帧与目标)的轨迹事件。 */
    fun traceEvents(): List<RunEvent> = listOf(
        RunEvent.TaskStarted(1, "buy coffee", "m"),
        RunEvent.ModelReply(2, 1, "打开", "phone_launch_app", """{"package":"com.example.shop"}""", null, null, null),
        RunEvent.ToolResult(3, 1, "phone_launch_app", "{}", true, 1, durationMs = 10),
        RunEvent.Media(4, 1, 1, "com.example.shop"),
        RunEvent.Observed(5, 1, "Home screen", id = 1, place = Place.app("com.example.shop")),
        RunEvent.ModelReply(6, 2, "点咖啡", "phone_tap", """{"ref":"@e2","snapshotId":"1"}""", null, null, null),
        RunEvent.ToolResult(7, 2, "phone_tap", "{}", true, null, durationMs = 10),
        RunEvent.ActionTarget(8, 2, "phone_tap", """{"ref":"@e2","snapshotId":"1"}""",
            Selector("button", "Coffee", null, emptyList(), 1), Anchors(null, listOf("Home")), Anchors("com.example.shop", listOf("Coffee list")), true),
        RunEvent.TaskPlayback(9, 2, "phone_tap", "h", 2, 3, com.wangzan101.mika.core.run.record.PlaybackMark("tap", 100, 200), true),
        RunEvent.Media(10, 2, 2, "com.example.shop"),
        RunEvent.Media(11, 3, 2, "com.example.shop"),
        RunEvent.TaskEnded(12, "succeeded", "办好了"),
    )
}

/** 9×8 的固定灰度(可从字节区分),给感知哈希测试与工具测试用。 */
val TEST_DECODER = GrayDecoder { bytes ->
    if (bytes.isEmpty()) null
    else GrayImage(9, 8, IntArray(72) { i -> (bytes[0].toInt() + i * 7) and 0xFF })
}
