package com.wangzan101.mika.cap.phone.freedive

/**
 * 敏感控件与导航词表:改编自 Freedive(github.com/LarryWg/freedive,MIT License,Copyright LarryWg),
 * 见 licenses/THIRD_PARTY_NOTICES.md「Freedive」条目。
 * 纯 Kotlin,无 Android 依赖:坐标补点拦截、滑动目标排除、JVM 单测共用这一份。
 *
 * 判定口径(与上游一致):
 * - riskyControl:私密信息词表(protectedLabel)或后果性动词(consequential)或对外动作(externalAction);
 * - sensitive = 输入框 || 开关态已知 || riskyControl;
 * - 词边界含组合记号,避免 "Sil" 这类短动词误配。
 */

/** 触碰层坐标补点(ClickFallback)是否应被拦下:输入框、已知开关态、敏感词命中。 */
internal fun coordinateFallbackBlocked(
    label: String?, resourceId: String?, editor: Boolean, checked: Boolean?
): Boolean = editor || checked != null || riskyControl(label, resourceId)

/** 滑动是否应绕开这个元素(blocksSwipe 泛化,字段来自无障碍节点)。 */
internal fun blocksSwipe(
    label: String?, resourceId: String?, className: String?,
    editor: Boolean, checked: Boolean?, clickable: Boolean,
    longClickable: Boolean, scrollable: Boolean, draggable: Boolean, available: Boolean,
): Boolean {
    val type = className.orEmpty()
    return coordinateFallbackBlocked(label, resourceId, editor, checked) || draggable ||
        longClickable && !clickable && !scrollable || !available && clickable ||
        type.endsWith("SeekBar") || type.endsWith("RatingBar")
}

internal fun riskyControl(label: String?, resourceId: String?): Boolean {
    val role = resourceId?.substringAfterLast('/')?.replace('_', ' ').orEmpty()
    val words = "${label.orEmpty()} $role"
    return privateControl(words) || consequential.containsMatchIn(words) || externalAction.containsMatchIn(words)
}

internal fun verificationCue(text: String?): Boolean = text != null && verification.containsMatchIn(text)

internal fun changesState(label: String?): Boolean = label != null && stateChangeRegex.containsMatchIn(label)

internal fun isSearch(label: String?, resourceId: String?): Boolean {
    val role = resourceId?.substringAfterLast('/')?.replace('_', ' ').orEmpty()
    return searchLabels.any { label.orEmpty().mentions(it) || role.mentions(it) }
}

/** 词边界提及(中英通用;含组合记号,短词如 "Sil" 只在整词时命中)。 */
internal fun String.mentions(name: String): Boolean {
    if (name.isBlank()) return false
    val edge = """[\p{L}\p{M}\p{N}]"""
    return Regex("(?<!$edge)" + Regex.escape(name) + "(?!$edge)", RegexOption.IGNORE_CASE).containsMatchIn(this)
}

// ---------- 词表(改编自 Freedive,原文逐条保留) ----------

private val protectedLabel = Regex(
    """password|passcode|passphrase|credential|(?:^|[^a-z])pin(?:_?(?:entry|input|field|code|view)|\b)|""" +
        """(?:^|[^a-z])otp|security[ _]?code|card[ _]?number|cvv|cvc|secret|token|user[ _]?name|e[ _-]?mail|""" +
        """phone[ _]?number|verifi(?:cation|er)[ _]?code|one[ _-]?time|credit[ _]?card|""" +
        """recovery|security[ _]?answer|seed[ _]?phrase|backup[ _]?code|private[ _]?key|""" +
        """(?:account|routing|passport)[ _-]?number|social[ _-]?security|date[ _-]?of[ _-]?birth|""" +
        """(?:first|last|full|family|given)[ _-]?name|(?:street|postal|home)[ _-]?address|""" +
        """密码|口令|验证码|银行卡|身份证|密钥|暗証番号|パスワード|認証コード|비밀번호|인증 ?(?:번호|코드)|""" +
        """contraseña|mot de passe|passwort|(?<![\p{L}\p{M}\p{N}])(?:código de verificación|""" +
        """code de vérification|bestätigungscode|codice di verifica|senha|palavra-passe|código de verificação|""" +
        """parolă|cod de verificare|heslo|ověřovací kód|hasło|kod weryfikacyjny|salasana|vahvistuskoodi|""" +
        """lösenord|verifieringskod|şifre|parola|doğrulama kodu|пароль|код (?:подтверждения|проверки|підтвердження)|""" +
        """κωδικός (?:πρόσβασης|επαλήθευσης)|كلمة المرور|رمز التحقق|رمز عبور|کد ت[أا]یید|پاس ورڈ|تصدیقی کوڈ|""" +
        """סיסמה|קוד אימות|পাসওয়ার্ড|যাচাই(?:করণ)? কোড|पासवर्ड|सत्यापन कोड|संकेतशब्द|पडताळणी कोड|""" +
        """கடவுச்சொல்|சரிபார்ப்பு(?:க்)? குறியீடு|kontrasenya|code sa pag-verify|kata sandi|kode verifikasi|""" +
        """kata laluan|kod pengesahan|nenosiri|msimbo wa uthibitishaji|mật khẩu|mã xác minh|""" +
        """รหัสผ่าน|รหัสยืนยัน)(?![\p{L}\p{M}\p{N}])""",
    RegexOption.IGNORE_CASE,
)

private fun privateControl(name: String?) = !name.isNullOrEmpty() && protectedLabel.containsMatchIn(name)

private val consequential = Regex(
    """(?<![\p{L}\p{M}\p{N}])(?:delete|erase|remove|uninstall|install|confirm|approve|allow|grant|authorize|pay|buy|""" +
        """purchase|subscribe|transfer|order|checkout|send|submit|share|post|publish|call|dial|""" +
        """unlock|password|log in|sign in|sign up|accept|agree|reset|factory|continue|ok|yes|""" +
        """eliminar|borrar|pagar|enviar|comprar|supprimer|envoyer|payer|acheter|löschen|senden|bezahlen|""" +
        """elimina|paga|invia|excluir|apagar|șterge|plătește|trimite|smazat|odstranit|zaplatit|odeslat|""" +
        """usuń|zapłać|wyślij|poista|maksa|lähetä|radera|ta bort|betala|skicka|sil|öde|gönder|""" +
        """удалить|оплатить|отправить|видалити|сплатити|надіслати|διαγραφή|πληρωμή|αποστολή|""" +
        """حذف|دفع|إرسال|ارسال|پرداخت|ادائیگی|بھیجیں|מחק|מחיקה|תשלום|שליחה|""" +
        """মুছুন|পেমেন্ট|পাঠান|हटाएं|हटाएँ|भुगतान|भेजें|हटवा|पैसे द्या|पाठवा|நீக்கு|பணம் செலுத்து|அனுப்பு|""" +
        """tanggalin|bayaran|ipadala|hapus|bayar|kirim|padam|hantar|futa|lipa|tuma|""" +
        """xóa|thanh toán|gửi|ลบ|ชำระเงิน|ส่ง)(?![\p{L}\p{M}\p{N}])""" +
        """|删除|移除|清空|卸载|安装|付款|支付|购买|转账|订阅|下单|确认|允许|授权|发送|发布|提交|同意|拨打|""" +
        """重置|解锁|登录|分享|削除|送信|購入|支払い|許可|送る|결제|구매|전송|삭제|보내기""",
    RegexOption.IGNORE_CASE,
)

private val externalAction = Regex(
    """\b(?:sign|login|register|book|place order|subscribe|charge|withdraw|redeem|checkout|allow|""" +
        """permission|block|invite|reply|mail|pay|send|delete|accept|install|request money|join|""" +
        """forward|like|dislike|follow|report|transfer|share|download|save changes|unsubscribe)\b""",
    RegexOption.IGNORE_CASE,
)

private val stateChangeRegex = Regex(
    """\b(?:create|save|edit|add|new|start|stop|pause|resume|clear|enable|disable|change|record|""" +
        """update|set|dismiss|turn (?:on|off)|reset|move|mark|apply|finish|connect|cancel|switch)\b|新建|保存|启动|清除""",
    RegexOption.IGNORE_CASE,
)

private val verification = Regex(
    """captcha|not a robot|unusual traffic|(?:verify|prove|confirm) (?:that )?you(?: are|['’]re) (?:human|a person)|""" +
        """by continuing,? (?:you|I) agree|agree to (?:the |our )?terms of service|人机验证|不是机器人|继续即表示您同意""",
    RegexOption.IGNORE_CASE,
)

internal val searchLabels = setOf(
    "search", "find", "filter", "搜索", "查找", "筛选", "buscar", "rechercher", "suchen", "検索",
)

private val navRoleRegex = Regex("""(?:tab|nav|navigation|bottom_nav)_[a-z_]+""")

private val commonNavigation = Regex(
    """home|back|up|next|previous|menu|more(?: options)?|navigate up|filters?|sort|show more|details|""" +
        """overview|history|tabs?|close|all|results?|images?|videos?|recent|today|show all|categories|explore|""" +
        """browse|view all|(?:[0-9]|[+.×÷=−\-*/%()])|plus|minus|multiply|divide|equals|decimal point|""" +
        """搜索|返回|首页|主页|更多|下一页|上一页""", RegexOption.IGNORE_CASE,
)

/** 该元素像导航入口(常见导航词或 tab/nav 类 viewId),点它是低风险的。 */
internal fun isNavigation(label: String?, resourceId: String?): Boolean {
    val role = resourceId?.substringAfterLast('/').orEmpty()
    if (role.matches(navRoleRegex)) return true
    return label != null && commonNavigation.containsMatchIn(label)
}
