package com.wangzan101.mika.frontdesk

import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.core.frontdesk.DeskPersona
import com.wangzan101.mika.core.prompt.PersonaPrompt
import com.wangzan101.mika.settings.FeatureFlags

/**
 * 前台此刻用的人格,和后台任务取法一样(见 RunPrepStages):设置里选的在用的那一套,对所有对话一样;
 * 人格功能关着、或没选时是默认的称呼、没有人格层。聊天每一轮、通话每次接通时取一次。
 *
 * 默认称呼跟着唤醒词走(改唤醒词后自称立即换):人格里填了称呼就用填的,
 * 没填就是当前的唤醒词——不再回落到旧项目的固定昵称。
 */
fun deskPersona(app: MikaApp): DeskPersona {
    val persona = if (FeatureFlags.get(app).persona()) app.personas.active() else null
    val assistant = PersonaPrompt.nickname(persona?.nickname, com.wangzan101.mika.wake.WakeStore.keyword(app))
    return DeskPersona(assistant, persona?.let { PersonaPrompt.layer(it.name, it.prompt, it.style, assistant) })
}

/**
 * 当前人格的明确称呼保存后，同步到唤醒词。用户口中的「把名字改成飞轮」通常改的就是这个称呼；
 * 只改提示词而不改 KWS，会出现「新名字能自称、却喊不醒」。空称呼表示继续跟随唤醒词，不动已有词。
 */
fun syncWakeWordFromPersona(app: MikaApp, persona: com.wangzan101.mika.settings.Persona? = app.personas.active()) {
    if (!FeatureFlags.get(app).persona() || persona == null || persona.nickname.isBlank()) return
    com.wangzan101.mika.wake.WakeStore.syncFromPersona(app, persona.nickname)
}

/**
 * 在唤醒词卡片改词后，把当前人格已有的明确称呼一并改掉，避免提示词仍自称旧名。
 * 没有在用的人格、或称呼留空（本来就跟随唤醒词）时不强制新建人格。
 */
fun syncPersonaNicknameFromWakeWord(app: MikaApp, keyword: String) {
    if (!FeatureFlags.get(app).persona()) return
    val store = app.personas
    val active = store.active() ?: return
    if (active.nickname.isBlank() || active.nickname.trim() == keyword) return
    val result = store.update(active.copy(nickname = keyword))
    result.onFailure { android.util.Log.w("DeskPersonas", "could not sync persona nickname to wake word", it) }
}

/**
 * 在用人格的标题被重命名时，让标题、明确称呼和唤醒词保持一致。
 * 用户常把人格配置名当成人名字段（「琪亚娜」改成「飞轮」）；若只改 name，提示词中的 assistant
 * 和 KWS 都不会变。仅排除系统为未命名人格使用的通用标题，避免把「我的风格」误当成人名。
 */
fun syncWakeWordAfterActiveRename(app: MikaApp, before: com.wangzan101.mika.settings.Persona, afterName: String) {
    if (!FeatureFlags.get(app).persona() || before.id != app.personas.activeId.value) return
    val wake = com.wangzan101.mika.wake.WakeStore.keyword(app)
    // 重命名一个风格配置不一定是给助理改名；只有旧标题/旧称呼本来就是唤醒词时才跟随。
    // 必须看原始 nickname（空就是空），不能用 Persona.assistant——它空着会回落成 PainMod。
    if (before.name.trim() != wake && before.nickname.trim() != wake) return
    val newName = afterName.trim()
    if (newName.isEmpty()) return
    val current = app.personas.active() ?: return
    if (current.nickname.trim() != newName) {
        app.personas.update(current.copy(nickname = newName))
    }
    com.wangzan101.mika.wake.WakeStore.syncFromPersona(app, newName)
}
