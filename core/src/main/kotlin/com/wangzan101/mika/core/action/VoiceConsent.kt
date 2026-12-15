package com.wangzan101.mika.core.action

/** 用户对一次敏感操作的语音表态:明确同意,或明确不同意。 */
enum class VoiceConsent { Approve, Deny }

/**
 * 纯语音链路的敏感操作口头确认判定(交付审计 2026-12-15 P0):
 * 确认卡片/通知按钮之外,用户还可以在唤醒对话里直接说「同意」或「取消」。
 * 判定只看用户亲口说出的整句原话(已由 [com.wangzan101.mika.core.frontdesk.DeskToolExecutor] 核对过),
 * 前台模型转述的话不算数;否定词优先(「不同意」不会命中「同意」),含糊或既有同意又有拒绝的说法返回 null,
 * 由调用方当作没确认并再问一遍(失败关闭)。
 */
object VoiceConsentRules {
    private val SPACES = Regex("[^\\p{L}\\p{N}]+")

    /** 中文/日文/韩文没有词间空格,按压缩后的连写文本匹配。 */
    private val DENY_CJK = listOf(
        "不同意", "不确认", "不允许", "不批准", "不可以", "不执行", "不继续", "不要再", "不要了", "不要",
        "不行", "不用", "不干", "拒绝", "取消", "算了", "先别", "别打", "别发", "别删", "别买", "别付", "别动",
        "停止", "停下", "暂停",
        "いいえ", "いや", "だめ", "やめて", "キャンセル", "拒否",
        "아니요", "아니", "취소", "거부", "싫어",
    )

    private val APPROVE_CJK = listOf(
        "同意", "确认", "批准", "允许", "可以", "执行", "继续", "没问题", "确定", "好的", "好嘞", "行吧",
        "はい", "お願いします", "確認", "동의", "확인", "네", "응", "그래",
    )

    /** 词间有空格的文字按词匹配,避免「no」误伤「now」这类子串。 */
    private val DENY_WORDS = setOf(
        "no", "nope", "deny", "decline", "reject", "cancel", "stop", "dont", "not", "never", "refuse", "abort",
        "nao", "não", "нет", "не", "отмена", "отменить", "hayır", "iptal", "reddet",
        "không", "hủy", "tidak", "batal", "tolak", "tidak", "لا", "إلغاء", "رفض", "نه", "لغو", "رد",
    )

    private val APPROVE_WORDS = setOf(
        "yes", "yeah", "yep", "ok", "okay", "approve", "approved", "confirm", "confirmed", "proceed",
        "allow", "allowed", "sure", "agree", "agreed", "accept", "continue",
        "si", "sí", "sim", "да", "evet", "ya", "setuju", "boleh", "vâng", "はい", "네", "예",
        "نعم", "موافق", "موافقم", "بله", "تایید",
    )

    private val DENY_PHRASES = listOf(" do not ", " don t ", " not ok ", " not okay ", " go back ", " no way ", " not now ", " không đồng ý ")
    private val APPROVE_PHRASES = listOf(" do it ", " go ahead ", " i agree ", " i confirm ", " of course ", " đồng ý ")

    /** 明确同意返回 [VoiceConsent.Approve],明确拒绝返回 [VoiceConsent.Deny],其余(含糊、答非所问)返回 null。 */
    fun classify(text: String): VoiceConsent? {
        val spaced = text.lowercase().replace(SPACES, " ").trim()
        if (spaced.isEmpty()) return null
        val compact = spaced.replace(" ", "")
        val padded = " $spaced "
        val words = spaced.split(' ')
        if (DENY_PHRASES.any { padded.contains(it) } || DENY_CJK.any { compact.contains(it) } || words.any { it in DENY_WORDS }) {
            return VoiceConsent.Deny
        }
        if (APPROVE_PHRASES.any { padded.contains(it) } || APPROVE_CJK.any { compact.contains(it) } || words.any { it in APPROVE_WORDS }) {
            return VoiceConsent.Approve
        }
        return null
    }
}
