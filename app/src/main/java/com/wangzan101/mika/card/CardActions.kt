package com.wangzan101.mika.card

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.chat.ui.FollowUpMode

internal val BubbleShape = RoundedCornerShape(16.dp, 16.dp, 5.dp, 16.dp)
internal val Sub = TextStyle(fontSize = 12.sp, lineHeight = 16.sp)
internal val Body = TextStyle(fontSize = 13.5.sp, lineHeight = 20.sp)
internal val Step = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)

/** 卡片上的固定说法(按钮、链接、读屏描述)。 */
object CardCopy {
    val STOP: String get() = tr(R.string.chat_stop)
    val TAKE_OVER: String get() = tr(R.string.action_take_over)
    val RESUME: String get() = tr(R.string.chat_continue)
    val APPROVE_ONCE_ONLY: String get() = tr(R.string.card_approve_once)
    val DECLINE: String get() = tr(R.string.action_decline)
    val SEND: String get() = tr(R.string.chat_send)
}

/** 卡片上的按钮;都转成任务服务现有的动作。[runKey] 是按下时那件事的编号。 */
interface CardActions {
    fun collapse()
    fun stop(runKey: String)
    fun takeOver(runKey: String)
    fun resume(runKey: String)
    fun answer(runKey: String, text: String)
    fun approve(runKey: String, requestKey: Int)
    fun decline(runKey: String, requestKey: Int)
    fun openMika(conversationId: String)
    fun zoom(on: Boolean)
    /** 点了底部的输入框。 */
    fun openInput()
    fun draft(text: String)
    /** 发出输入框里的话(交给谁见 [Cards.input])。 */
    fun send()
    /** 空闲卡片:[fresh] 为 true 开新对话,false 接着最近的对话。 */
    fun freshChat(fresh: Boolean)
    /** 对话卡片滚到了顶:往前多加载几轮。 */
    fun loadEarlier()
    /** 输入框左边的截屏按钮。 */
    fun captureScreen()
    /** 附件条上的 ×:不要这张截图。 */
    fun dropScreen()
    /** 卡片里切换「引导 / 排队」。 */
    fun setFollowUpMode(mode: FollowUpMode) {}
}
