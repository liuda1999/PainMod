package com.wangzan101.mika.core.frontdesk

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * 前台用哪一套工具:和用户本人说话时派单、补充、转达回答、取消、回滚、读一件任务的完整结果,
 * 按每日主会话索引查任务/状态/当天汇总、检索共享材料存档;在电话里替用户说话时只能请示主人。
 * 任务状态和相关记忆仍由代码每轮放进上下文(见 [DeskBackground]);要查资料、上网的派给后台任务。
 */
enum class DeskToolSet { User, Phone }

/** 前台的工具定义(名字、说明、参数的 JSON Schema),形状和实时语音协议的工具一致,[LlmBrain.toolSpec] 能直接转换。 */
object DeskTools {
    const val DISPATCH = "dispatch_task"
    const val ADD = "add_to_task"
    const val ANSWER = "answer_task"
    const val CANCEL = "cancel_task"
    const val READ_RESULT = "read_task_result"
    const val LIST_TASKS = "list_tasks"
    const val TASK_STATUS = "task_status"
    const val DAY_SUMMARY = "day_summary"
    const val ROLLBACK_TASK = "rollback_task"
    const val SEARCH_MATERIALS = "search_materials"
    const val READ_MATERIAL = "read_material"
    const val ASK_OWNER = "ask_owner"

    /** 语音休眠(痛苦模组 2026-12-10 D7/D12):用户明确说退下/隐藏/没事了 → 结束对话态隐藏浮层,
     *  定时任务与监测任务不受影响(它们触发时照常弹出);只在本对话内生效,不是退出应用。 */
    const val SLEEP = "sleep_mode"

    /** 锁屏辅助解锁(痛苦模组 2026-12-10 D9/D12 升级):锁屏下用户表达解锁意愿(「请解锁屏幕」「我要扫脸」
     *  「按指纹」「输密码」)或派单遇到锁屏时调用——点亮屏幕并上滑到人脸/密码/指纹验证界面,等用户完成
     *  验证(最多 60s);非安全锁屏上滑即解锁。解锁后继续原派单;它是这个场景唯一该调的工具,不要反复调。 */
    const val UNLOCK_ASSIST = "unlock_assist"

    /** 用户定的原文,逐字使用。 */
    private const val WORDS_DESCRIPTION = "用户说过的原话，逐字照抄，不要改写"

    /** 把一件已办完的任务的完整结果一并交过去的参数(见 [DeskToolExecutor])。 */
    const val RESULT_OF = "result_of"
    private const val RESULT_OF_DESCRIPTION = "Optional. The task id of a finished task whose full result this work needs " +
        "(to continue from it or act on it). Its complete result is attached as is; never paste it into words or note."

    /**
     * 派出去的任务实际能做的事。前台手上只有这几个工具,不写明的话模型会以为整个环境没有执行能力(#1131)。
     * 后台任务的工具随设置变,这里写的是每件任务都有的那些;提示词 `roles/front_desk.md` 里有同样的一段。
     */
    private const val WORK_CAN = "The work you start runs with far more tools than you have here: it operates apps " +
        "and the user's accounts on the phone, browses the web (search, read pages, download files), runs commands in " +
        "a Linux environment (shell, curl, Python, Node), reads, converts and writes files, and writes, runs and tests code."

    fun specs(set: DeskToolSet): List<JsonObject> = when (set) {
        DeskToolSet.User -> listOf(
            dispatch(), add(), answer(), cancel(), readResult(),
            listTasks(), taskStatus(), daySummary(), rollbackTask(),
            searchMaterials(), readMaterial(),
            sleep(), unlockAssist(),
        )
        DeskToolSet.Phone -> listOf(askOwner())
    }

    private fun sleep() = tool(
        SLEEP,
        "The user clearly says they have nothing for you right now and wants you to step away or hide " +
            "(「你先退下」「先隐藏」「没事了」「任务结束了」 and similar). Call it to end this conversation and hide the floating overlay. " +
            "Scheduled and monitoring tasks keep running and will surface on their own; the wake word brings you back. " +
            "Never call it for an ordinary pause mid-task, and never ask the user to tap anything to confirm.",
        required = emptyList(),
    ) {}

    private fun unlockAssist() = tool(
        UNLOCK_ASSIST,
        "The screen is locked and the user wants to unlock it (「请解锁屏幕」「我要扫脸」「按指纹」「输密码」) or the user's " +
            "request truly requires an unlocked phone (operating apps, app or device data, sending, changing anything). " +
            "Call this instead of explaining conditions: it wakes the screen, swipes up to the face/password/fingerprint " +
            "prompt and waits for the user to verify (at most 60s); a non-secure lock screen unlocks right away. It already " +
            "waits and reports the outcome (ok, status=unlocked/already_unlocked/timeout), so call it once, then speak to " +
            "guide the user through verification while waiting is handled for you. " +
            "Pure conversation NEVER needs it: self-introduction (你叫什么名字), greetings, general questions, time, " +
            "knowledge and memory recall are answered directly without unlocking.",
        required = emptyList(),
    ) {}

    private fun dispatch() = tool(
        DISPATCH,
        "Start doing something for the user. Use it for every request that needs anything done, never only talked about. " +
            "$WORK_CAN Not having a tool for it here never means it cannot be done: start it. " +
            "Never claim it is done until it reports finished.",
        required = listOf("words", "title"),
    ) {
        string("words", WORDS_DESCRIPTION)
        string("note", "Your own context for the task (what you understood, details agreed earlier). Kept apart from the user's words.")
        string("title", "A short label for the task, a few words, in the user's language.")
        string(RESULT_OF, RESULT_OF_DESCRIPTION)
    }

    private fun add() = tool(
        ADD,
        "Pass something more the user said to a task that is still running (an extra requirement or a correction).",
        required = listOf("task_id", "words"),
    ) {
        string("task_id", "The task id returned when the task was started.")
        string("words", WORDS_DESCRIPTION)
        string(RESULT_OF, RESULT_OF_DESCRIPTION)
    }

    private fun answer() = tool(
        ANSWER,
        "Answer the question a task is waiting on, with the user's reply.",
        required = listOf("task_id", "words"),
    ) {
        string("task_id", "The task id of the task that asked.")
        string("words", WORDS_DESCRIPTION)
    }

    private fun cancel() = tool(
        CANCEL,
        "Stop a task, only when the user asks to stop it in what they just said.",
        required = listOf("task_id", "words"),
    ) {
        string("task_id", "The task id of the task to stop.")
        string("words", WORDS_DESCRIPTION)
    }

    private fun readResult() = tool(
        READ_RESULT,
        "Read a finished task's full result, a part at a time. A result shown to you cut short ends with a [truncated: …] " +
            "line that gives the offset to read on from.",
        required = listOf("task_id"),
    ) {
        string("task_id", "The task id of the finished task.")
        string("offset", "Where to start reading, as a number of characters from the start; 0 or empty reads from the beginning.")
    }

    private fun listTasks() = tool(
        LIST_TASKS,
        "Look up tasks in the daily main-session task index (task name, sub-session id, created time, status and a one-line summary — no details): " +
            "search by task name or keyword, filter by date or status. Use it to find an earlier sub-session, check what was done on a day, or locate a task before asking for its status.",
        required = emptyList(),
    ) {
        string("query", "Optional words to match in the task name, one-line summary or sub-session id.")
        string("date", "Optional day in yyyy-MM-dd; leave out to search all days.")
        string("status", "Optional status filter: pending, running, done, failed, cancelled, rolled_back.")
        string("limit", "At most how many entries to return (default 20).")
    }

    private fun taskStatus() = tool(
        TASK_STATUS,
        "Check one task/sub-session: its current status, one-line conclusion and when it was created. Use the task id from the task board or from list_tasks; " +
            "for the full result text use read_task_result instead of copying long details into the main conversation.",
        required = listOf("task_id"),
    ) {
        string("task_id", "The task id (sub-session id) to check.")
    }

    private fun daySummary() = tool(
        DAY_SUMMARY,
        "Give the aggregated report for one day: status counts and one line per task from the daily main-session index (what was done today). " +
            "Use it when the user asks what was accomplished, what is still running or for a daily wrap-up.",
        required = emptyList(),
    ) {
        string("date", "Optional day in yyyy-MM-dd; leave out for today.")
    }

    private fun rollbackTask() = tool(
        ROLLBACK_TASK,
        "Stop a sub-session's task and roll back its unconfirmed writes (cancel it, refuse any pending confirmation, and mark it rolled back in the index). " +
            "Use it only when the user asks to stop/cancel/undo/roll back that task in what they just said; pass their exact words in words.",
        required = listOf("task_id", "words"),
    ) {
        string("task_id", "The task id (sub-session id) to stop and roll back.")
        string("words", WORDS_DESCRIPTION)
    }

    private fun searchMaterials() = tool(
        SEARCH_MATERIALS,
        "Search the shared material archive: reports and long texts the user sent in any conversation, plus saved materials. " +
            "Returns titles, summaries and ids only; use read_material with an id to read the text.",
        required = emptyList(),
    ) {
        string("query", "Optional words from the title, topic or content.")
        string("limit", "At most how many materials to return (default 10).")
    }

    private fun readMaterial() = tool(
        READ_MATERIAL,
        "Read an archived material from the shared archive (by id from search_materials or an archive receipt), a part at a time; next_offset says where to continue.",
        required = listOf("id"),
    ) {
        string("id", "The material id, e.g. mat-abc123.")
        string("offset", "Character to start from (default 0).")
    }

    private fun askOwner() = tool(
        ASK_OWNER,
        "Ask the phone's owner a question when you are not sure what to say on their behalf; wait for the answer before committing to anything.",
        required = listOf("question"),
    ) {
        string("question", "The question for the owner, short and self-contained.")
    }

    private fun tool(name: String, description: String, required: List<String>, properties: JsonObjectBuilder.() -> Unit) =
        buildJsonObject {
            put("type", "function")
            put("name", name)
            put("description", description)
            putJsonObject("parameters") {
                put("type", "object")
                putJsonObject("properties", properties)
                put("required", JsonArray(required.map { JsonPrimitive(it) }))
                put("additionalProperties", false)
            }
        }

    private fun JsonObjectBuilder.string(name: String, description: String) {
        putJsonObject(name) {
            put("type", "string")
            put("description", description)
        }
    }
}
