package com.wangzan101.mika.frontdesk

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.core.workspace.AtomicFiles
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.wechat.AndroidWechatOwnerPort
import com.wangzan101.mika.wake.WakeBridge
import com.wangzan101.mika.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 任务完成主动反馈链(2026-12-14):耗时任务收尾时用户往往已挂断通话/走开,结果不能只落一条通知。
 * 三级兜底,一级失败才落下一级:
 *  1. 对话活跃 → [DeskSpeechPipe] 直接念(现有路径,不经这里);
 *  2. 主动开口 → [WakeBridge.startSpeaking] 直接播报结果并收听,用户没接话(onUnheard)算「未听到」;
 *  3. 通讯软件 → 机主绑定的微信(已安装可用、有网络)推一条结果;
 *  4. 都不可用(无网络/没绑渠道/发送失败)→ 落盘记录,下次唤醒对话开场时念出并清除。
 * 边界:成功与失败结果都走这条链;无网络时开口仍可用(TTS 走云端,开口失败也落记录);渠道不确定
 * (Uncertain=已交给微信但未确认送达)按已通知算,不重复打扰。
 */
object TaskCompletionFollowUp {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private const val FILE = "task-completions.json"
    private val JSON = Json { ignoreUnknownKeys = true }

    /** 一条没送达的完成记录;下次对话开场念出后删除。 */
    @Serializable
    data class Pending(val id: String, val conversationId: String, val title: String, val text: String, val atMs: Long)

    /**
     * [DeskNotifier] 收尾且语音管道没接住时调用:走主动开口,未接话回落渠道,渠道不可用落盘。
     * 全部异步;失败静默(记录已保证下次对话开场告知)。
     */
    fun onTaskEnded(appContext: Context, conversationId: String, title: String, outcome: String) {
        scope.launch {
            val spoke = WakeBridge.startSpeaking(
                tr(R.string.task_finish_opening, title, outcome),
            ) {
                scope.launch {
                    if (!notifyViaOwner(appContext, "$title:$outcome")) {
                        store(appContext, Pending(newId(), conversationId, title, outcome, System.currentTimeMillis()))
                    }
                }
            }
            if (!spoke && !notifyViaOwner(appContext, "$title:$outcome")) {
                store(appContext, Pending(newId(), conversationId, title, outcome, System.currentTimeMillis()))
            }
        }
    }

    /** 经机主绑定的微信渠道推结果;没绑/无网络/发送失败返回 false(OpenResult 不落盘)。 */
    internal suspend fun notifyViaOwner(appContext: Context, text: String): Boolean {
        val app = appContext.applicationContext as? MikaApp ?: return false
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return false
        val online = cm.activeNetwork
            ?.let { cm.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) } == true
        if (!online) return false
        return runCatching {
            val result = AndroidWechatOwnerPort(app, "task-finish").send(text)
            result.status == com.wangzan101.mika.core.cap.wechat.WechatOwnerResult.Status.Delivered ||
                result.status == com.wangzan101.mika.core.cap.wechat.WechatOwnerResult.Status.Uncertain
        }.getOrDefault(false)
    }

    /** 下次对话开场取走全部落盘记录(读后即清,开场念一遍就不再重复)。 */
    fun takePending(context: Context): List<Pending> {
        val list = takeFrom(file(context))
        return list
    }

    internal fun takeFrom(file: File): List<Pending> {
        val list = runCatching {
            if (!file.isFile) emptyList()
            else JSON.decodeFromString(ListSerializer(Pending.serializer()), file.readText())
        }.getOrDefault(emptyList())
        if (list.isNotEmpty()) runCatching { file.delete() }
        return list
    }

    internal fun store(context: Context, pending: Pending) = storeTo(file(context), pending)

    internal fun storeTo(file: File, pending: Pending) {
        val merged = runCatching {
            val old = if (file.isFile) JSON.decodeFromString(ListSerializer(Pending.serializer()), file.readText()) else emptyList()
            old + pending
        }.getOrDefault(listOf(pending))
        runCatching {
            AtomicFiles.write(file, JSON.encodeToString(ListSerializer(Pending.serializer()), merged), durable = false)
        }
    }

    private fun file(context: Context): File = File(context.filesDir, FILE)

    private fun newId(): String = System.currentTimeMillis().toString(16) + "-" + (0..999).random()
}
