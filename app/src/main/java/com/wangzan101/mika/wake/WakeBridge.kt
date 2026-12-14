package com.wangzan101.mika.wake

/**
 * 唤醒对话的静态桥:任务完成主动开口(TaskCompletionFollowUp)经它找到 WakeService 持有的
 * [WakeConversation],不开 App、不点亮主界面就能直接开口播报。服务活着才连得上;会话已在
 * 运行时 [startSpeaking] 返回 false,结果走正常管道(DeskSpeechPipe/通知)。
 */
object WakeBridge {
    @Volatile private var conversation: WakeConversation? = null

    fun attach(conversation: WakeConversation) {
        this.conversation = conversation
    }

    fun detach(conversation: WakeConversation) {
        if (this.conversation === conversation) this.conversation = null
    }

    /** 主动开口:直接播报 [opening] 并收听;用户没接话触发 [onUnheard] 回落。 */
    fun startSpeaking(opening: String, onUnheard: (() -> Unit)? = null): Boolean =
        conversation?.startSpeaking(opening, onUnheard) ?: false
}
