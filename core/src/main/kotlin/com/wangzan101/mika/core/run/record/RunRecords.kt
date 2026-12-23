package com.wangzan101.mika.core.run.record

/**
 * 读已经存下的运行记录(只读):概要(run.json)和事件(events.jsonl)。记录落盘时已脱敏、截短,读出来原样给。
 * [media] 取那次运行存下的一帧画面(screens/NNNN.jpg);记录被清掉或没存画面为 null。
 * 记录已被清掉、编号不认识或读不出时返回 null / 空表,不抛异常。由 app 一侧按落盘的记录实现。
 */
interface RunRecords {
    suspend fun summary(runId: String): RunSummary?
    suspend fun events(runId: String): List<RunEvent>

    /** 第 [mediaId] 张画面的字节(JPEG);默认没有(app 侧实现)。 */
    suspend fun media(runId: String, mediaId: Int): ByteArray? = null
}
