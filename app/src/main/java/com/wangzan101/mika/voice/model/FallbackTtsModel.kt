package com.wangzan101.mika.voice.model

import com.wangzan101.mika.core.model.StreamingTtsModel
import com.wangzan101.mika.core.model.TtsAudioPart
import com.wangzan101.mika.core.model.TtsCapabilities
import com.wangzan101.mika.core.model.TtsModel
import com.wangzan101.mika.core.model.TtsRequest
import com.wangzan101.mika.core.model.TtsResponse
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * 朗读的备援链和密钥池轮换:每次合成先用链头,失败了由 [VoiceFailover] 决定换不换下一个;每个模型都走自己账号的
 * 密钥池([VoiceAccountResolver.withPooledKey])。备援用自己的默认音色(请求里的音色是给链头选的,别家多半不认),
 * 语速照用。流式朗读只在还没交出声音前换,已经开始播了就照常报错,不会一句话换个声音接着念。
 */
internal class FallbackTtsModel(
    private val chain: List<VoiceModelRef>,
    private val first: ResolvedVoiceModel,
    private val resolve: (VoiceModelRef) -> ResolvedVoiceModel,
    private val accounts: VoiceAccountResolver,
    private val create: (ResolvedVoiceModel) -> TtsModel,
    private val head: TtsModel,
) : TtsModel {
    override val name: String get() = head.name
    override val capabilities: TtsCapabilities get() = head.capabilities

    /** 建好的模型按「哪个模型 + 哪把密钥」留着:系统引擎、HTTP 客户端不必每句话重建。 */
    private val built = mutableMapOf<Pair<VoiceModelRef, String>, TtsModel>()

    /** 粘性备援(压测 2026-12-10,用户实测"长对话反复切换语音模型"):记住上次成功的链位,
     *  之后每次合成直接从它开始——链头一直失败时不再每句都"链头失败→切尾→下一句又从链头试",
     *  音色来回跳。链头恢复不自动回落:音色一致性优先,用户可在语音设置里重新选。 */
    @Volatile private var lastGoodRef: VoiceModelRef? = null

    @Synchronized
    private fun modelFor(ref: VoiceModelRef, keyed: ResolvedVoiceModel): TtsModel {
        val key = ref to keyed.account.credentials.apiKey
        if (ref == chain.first() && keyed.account.credentials.apiKey == first.account.credentials.apiKey) return head
        return built.getOrPut(key) { create(keyed) }
    }

    private fun resolveAt(ref: VoiceModelRef): ResolvedVoiceModel = if (ref == chain.first()) first else resolve(ref)

    private fun TtsRequest.forRef(ref: VoiceModelRef): TtsRequest = if (ref == chain.first()) this else copy(voice = null)

    override suspend fun synthesize(request: TtsRequest): TtsResponse {
        // 粘性顺序:上次成功的模型排最前,其余按链序跟上;无记录时原链
        val order = lastGoodRef?.takeIf { it in chain }
            ?.let { good -> listOf(good) + chain.filter { it != good } }
            ?: chain
        var used: VoiceModelRef? = null
        val response = VoiceFailover.run(order, ::resolveAt) { resolved, index ->
            val ref = order[index]
            used = ref
            accounts.withPooledKey(resolved) { keyed -> modelFor(ref, keyed).synthesize(request.forRef(ref)) }
        }
        used?.let { lastGoodRef = it }
        return response
    }

    /** 链头能边合成边播时才是 [StreamingTtsModel];备援不能流式的,整段合成好当一份完整音频交出。 */
    fun streamAudio(request: TtsRequest): Flow<TtsAudioPart> = flow {
        var started = false
        var used: VoiceModelRef? = null
        val order = lastGoodRef?.takeIf { it in chain }
            ?.let { good -> listOf(good) + chain.filter { it != good } }
            ?: chain
        VoiceFailover.run(order, ::resolveAt, mayContinue = { !started }) { resolved, index ->
            val ref = order[index]
            used = ref
            accounts.withPooledKey(resolved, mayRetry = { !started }) { keyed ->
                val model = modelFor(ref, keyed)
                val piece = request.forRef(ref)
                if (model is StreamingTtsModel) {
                    model.streamAudio(piece).collect { part ->
                        // 先记下再交:下游出的错也算已经开始,不再换模型重来
                        started = true
                        emit(part)
                    }
                } else {
                    val response = model.synthesize(piece)
                    started = true
                    emit(TtsAudioPart.Complete(response))
                }
            }
        }
        used?.let { lastGoodRef = it }
    }

    companion object {
        /** 链头能流式就给流式的外壳,否则普通的。 */
        fun of(
            chain: List<VoiceModelRef>,
            first: ResolvedVoiceModel,
            resolve: (VoiceModelRef) -> ResolvedVoiceModel,
            accounts: VoiceAccountResolver,
            create: (ResolvedVoiceModel) -> TtsModel,
        ): TtsModel {
            val head = create(first)
            val model = FallbackTtsModel(chain, first, resolve, accounts, create, head)
            if (head !is StreamingTtsModel) return model
            return object : StreamingTtsModel {
                override val name: String get() = model.name
                override val capabilities: TtsCapabilities get() = model.capabilities
                override suspend fun synthesize(request: TtsRequest): TtsResponse = model.synthesize(request)
                override fun streamAudio(request: TtsRequest): Flow<TtsAudioPart> = model.streamAudio(request)
            }
        }
    }
}
