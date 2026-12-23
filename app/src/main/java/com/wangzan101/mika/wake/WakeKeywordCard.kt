package com.wangzan101.mika.wake

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.wangzan101.mika.R
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.MikaSwitch
import com.wangzan101.mika.ui.components.MikaTextField
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme

/**
 * 语音唤醒卡:开关([withSwitch],设置页给,引导页不给)+当前唤醒词+修改入口。
 * 设置页和首次引导共用这一张卡,读的都是 [WakeStore.keyword] 同一来源;
 * 保存后 [WakeStore.configVersion] 前进,监听中的服务自己重建引擎,立即生效。
 */
@Composable
fun WakeKeywordCard(withSwitch: Boolean, modifier: Modifier = Modifier, tag: String = "wake-card") {
    val context = LocalContext.current
    var keyword by rememberSaveable { mutableStateOf(WakeStore.keyword(context)) }
    var switchOn by rememberSaveable { mutableStateOf(WakeStore.enabled(context)) }
    var editing by rememberSaveable { mutableStateOf(false) }
    // 说明文字一律走 ListRow 的 subtitle(行内 Caption 13sp),不用 note:简约列表里 note 会被收进
    // 卡底脚注,换成更小的 12sp、多条还会拼成「标题:说明」,和本页其它卡的说明字号对不上。
    GroupCard(modifier = modifier.testTag(tag)) {
        if (withSwitch) {
            ListRow(
                MikaIcons.Spark, stringResource(R.string.wake_card_title),
                subtitle = stringResource(R.string.wake_switch_note),
                first = true,
            ) {
                MikaSwitch(switchOn, { on ->
                    switchOn = on
                    WakeStore.setEnabled(context, on)
                    // 两路监听共用一条常驻服务:只在另一路也关着时才停服务
                    if (on) WakeService.ensureStarted(context)
                    else if (!com.wangzan101.mika.voiceprint.VoiceprintPrefs.listen(context)) WakeService.stop(context)
                }, Modifier.testTag("$tag-switch"))
            }
            ListRow(
                MikaIcons.Mic, stringResource(R.string.wake_keyword_label),
                subtitle = stringResource(R.string.wake_card_note, keyword),
                onClick = { editing = true },
            ) {
                RowValue(keyword, modifier = Modifier.testTag("$tag-keyword"))
                RowChevron()
            }
        } else {
            ListRow(
                MikaIcons.Mic, stringResource(R.string.wake_keyword_label),
                subtitle = stringResource(R.string.wake_keyword_hint),
                first = true,
                onClick = { editing = true },
            ) {
                RowValue(keyword, modifier = Modifier.testTag("$tag-keyword"))
                RowChevron()
            }
        }
    }
    if (editing) WakeKeywordDialog(onDismiss = { editing = false }, onSaved = { keyword = it })
}

/** 修改唤醒词的对话框:输入 → 校验([WakeStore.setKeyword])→ 保存;不通过时错误留在框里。 */
@Composable
private fun WakeKeywordDialog(onDismiss: () -> Unit, onSaved: (String) -> Unit) {
    val context = LocalContext.current
    var text by rememberSaveable { mutableStateOf(WakeStore.keyword(context)) }
    var problem by remember { mutableStateOf<KeywordProblem?>(null) }
    MikaDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.wake_keyword_dialog_title)) },
        text = {
            Column {
                MikaTextField(
                    text, { text = it; problem = null },
                    Modifier.fillMaxWidth().testTag("wake-keyword-input"),
                    label = { Text(stringResource(R.string.wake_keyword_label)) },
                    supportingText = {
                        Text(
                            problem?.let { problemText(it) } ?: stringResource(R.string.wake_keyword_hint),
                            color = if (problem == null) MikaTheme.colors.ink3 else MikaTheme.colors.bad,
                        )
                    },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val p = WakeStore.setKeyword(context, text)
                    if (p == null) {
                        val savedWord = WakeStore.keyword(context)
                        // 唤醒词与当前人格的明确称呼保持一致;留空称呼会自动跟随，无需新建人格。
                        (context.applicationContext as? com.wangzan101.mika.MikaApp)?.let { app ->
                            com.wangzan101.mika.frontdesk.syncPersonaNicknameFromWakeWord(app, savedWord)
                        }
                        // 引导页保存时 MainActivity 可能还没走 onResume;开关开着就立刻补起服务，
                        // 已在运行则由 configVersion 触发引擎热重建。
                        if (WakeStore.enabled(context)) WakeService.ensureStarted(context)
                        onSaved(savedWord)
                        onDismiss()
                    } else problem = p
                },
                modifier = Modifier.testTag("wake-keyword-save"),
            ) { Text(stringResource(R.string.wake_keyword_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/** 校验问题的文字。 */
@Composable
private fun problemText(p: KeywordProblem): String = when (p) {
    is KeywordProblem.UnknownChars -> stringResource(R.string.wake_keyword_unknown, p.chars.joinToString("、"))
    KeywordProblem.NotChinese -> stringResource(R.string.wake_keyword_not_chinese)
    KeywordProblem.TooShort -> stringResource(R.string.wake_keyword_too_short)
    KeywordProblem.TooLong -> stringResource(R.string.wake_keyword_too_long)
    KeywordProblem.UnsupportedReading -> stringResource(R.string.wake_keyword_unsupported)
}
