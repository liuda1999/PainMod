package com.wangzan101.mika.core.learn.memory

import kotlinx.serialization.Serializable

@Suppress("EnumEntryName")
enum class MemoryKind { fact, preference, procedure }

/** 只有做法会处于 pending(待用户批准)。 */
@Suppress("EnumEntryName")
enum class MemoryStatus { active, pending }

/**
 * [type]:`user_said`(带用户原话 [quote])、`manual`(用户在设置里手写),或 `inferred`——用户让 PainMod 记、内容却是 PainMod
 * 自己归纳出来的(里面有用户没说过的具体值);这时 [quote] 是用户提出要求的那句话,不是内容的出处。只有用户打开了
 * 「让 PainMod 自己归纳着记」才会有这一种(见 [MemoryStore.inferenceAllowed]);交给任务和界面时都标明不是用户说的。
 */
@Serializable
data class MemorySource(
    val type: String,
    val quote: String? = null,
    val conversationId: String? = null,
    val atMs: Long,
    val channel: String? = null,
)

/** [replaces]:被这次更新掉的旧内容,只留一版(界面「原来:…」)。 */
@Serializable
data class MemoryItem(
    val id: String,
    val kind: MemoryKind,
    val content: String,
    val keywords: List<String>,
    val source: MemorySource,
    val status: MemoryStatus,
    val pinned: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long,
    val lastUsedAt: Long? = null,
    val useCount: Int = 0,
    val replaces: String? = null,
    /** T11.1(2026-12-10):这条记忆涉及的人(「爸爸」「王医生」),检索时加权,空 = 没提。 */
    val people: List<String> = emptyList(),
    /** 涉及的物(「电动车」「降压药」),检索时加权,空 = 没提。 */
    val objects: List<String> = emptyList(),
    /** 事件时间(用户原话或 ISO 写法,原样存),展示与核对用。 */
    val eventAt: String? = null,
)
