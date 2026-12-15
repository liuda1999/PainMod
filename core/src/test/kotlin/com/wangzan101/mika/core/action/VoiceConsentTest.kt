package com.wangzan101.mika.core.action

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 纯语音敏感操作口头确认判定(交付审计 2026-12-15 P0)。 */
class VoiceConsentTest {
    @Test
    fun explicitChineseConsent() {
        assertEquals(VoiceConsent.Approve, VoiceConsentRules.classify("同意"))
        assertEquals(VoiceConsent.Approve, VoiceConsentRules.classify("好的，确认发送"))
        assertEquals(VoiceConsent.Approve, VoiceConsentRules.classify("可以，执行吧"))
        assertEquals(VoiceConsent.Approve, VoiceConsentRules.classify("没问题"))
    }

    @Test
    fun explicitChineseDenial() {
        assertEquals(VoiceConsent.Deny, VoiceConsentRules.classify("不同意"))
        assertEquals(VoiceConsent.Deny, VoiceConsentRules.classify("不确认"))
        assertEquals(VoiceConsent.Deny, VoiceConsentRules.classify("取消"))
        assertEquals(VoiceConsent.Deny, VoiceConsentRules.classify("算了，先别发"))
        assertEquals(VoiceConsent.Deny, VoiceConsentRules.classify("拒绝执行"))
    }

    @Test
    fun negationWinsOverApprovalWords() {
        assertEquals(VoiceConsent.Deny, VoiceConsentRules.classify("不同意，不要取消订单"))
        assertEquals(VoiceConsent.Deny, VoiceConsentRules.classify("不可以"))
        assertEquals(VoiceConsent.Deny, VoiceConsentRules.classify("先别确认"))
    }

    @Test
    fun ambiguousOrUnrelatedIsNotConsent() {
        assertNull(VoiceConsentRules.classify(""))
        assertNull(VoiceConsentRules.classify("嗯……我再想想"))
        assertNull(VoiceConsentRules.classify("这个短信是发给谁"))
    }

    @Test
    fun englishAndOtherLanguages() {
        assertEquals(VoiceConsent.Approve, VoiceConsentRules.classify("yes, go ahead"))
        assertEquals(VoiceConsent.Approve, VoiceConsentRules.classify("I confirm"))
        assertEquals(VoiceConsent.Deny, VoiceConsentRules.classify("no"))
        assertEquals(VoiceConsent.Deny, VoiceConsentRules.classify("do not send it"))
        assertEquals(VoiceConsent.Deny, VoiceConsentRules.classify("dont"))
        assertEquals(VoiceConsent.Approve, VoiceConsentRules.classify("はい、同意"))
        assertEquals(VoiceConsent.Deny, VoiceConsentRules.classify("キャンセル"))
        assertEquals(VoiceConsent.Approve, VoiceConsentRules.classify("동의"))
        assertEquals(VoiceConsent.Deny, VoiceConsentRules.classify("취소"))
    }
}
