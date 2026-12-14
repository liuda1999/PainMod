package com.wangzan101.mika.frontdesk

/**
 * 任务收尾结果的语音交付管道(痛苦模组 2026-12-10,问题 11/D5):
 * 用户不看屏幕,任务完成的结果必须整条念出来——WakeConversation 对话活跃时把播报口
 * 注册进来,DeskNotifier 收尾(办好了/没办成)直接经它念结果;对话不在时为 null,
 * 落回通知兜底。上限 2000 字,超出念前半并提示说"继续"。
 */
object DeskSpeechPipe {
    @Volatile var speaker: ((String) -> Unit)? = null
    private const val MAX = 2000

    /** 同文本去重窗(压测 2026-12-10,用户实测"同一句话重复出现三次"):自动播报与模型复述
     *  双通道可能送来同一段结果——60s 内相同文本只播一次。 */
    private const val DEDUP_MS = 60_000L
    private val lastSaid = HashMap<String, Long>()

    /** 播一条;返回是否真的播了——对话不活跃(speaker 为 null)返回 false,调用方据此走完成通知链。 */
    fun say(text: String): Boolean {
        val t = text.trim().takeIf { it.isNotBlank() } ?: return false
        val speaker = speaker ?: return false
        val now = System.currentTimeMillis()
        synchronized(lastSaid) {
            lastSaid.entries.removeAll { now - it.value > DEDUP_MS }
            if (lastSaid.containsKey(t)) return true
            lastSaid[t] = now
        }
        if (t.length > MAX) speaker(t.take(MAX) + "……内容比较长,先念到这里,需要剩下的你说\"继续\"。")
        else speaker(t)
        return true
    }
}
