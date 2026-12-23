package com.wangzan101.mika.voiceprint.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaSwitch
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaType
import com.wangzan101.mika.voice.PcmRecorder
import com.wangzan101.mika.voiceprint.toFloatArray
import com.wangzan101.mika.wake.WakeService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 机主声纹:注册 / 重录 / 删除、常驻监听开关与阈值微调。
 * 声纹是「说话的人是不是机主」的 1:1 确认;注册 3 段短语音(每段 5 秒),模板只存本机。
 * 监听复用唤醒词那条常驻持麦链路([com.wangzan101.mika.wake.WakeService]),命中后直接进入免提对话。
 */
@Composable
fun VoiceprintScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val manager = remember { runCatching { com.wangzan101.mika.voiceprint.VoiceprintManager.getInstance(context) }.getOrNull() }
    val enrollment = remember { EnrollmentState() }
    var listen by remember { mutableStateOf(com.wangzan101.mika.voiceprint.VoiceprintPrefs.listen(context)) }
    var enrolled by remember { mutableStateOf(manager?.isEnrolled() == true) }
    var threshold by remember { mutableStateOf(com.wangzan101.mika.voiceprint.VoiceprintPrefs.threshold(context) ?: com.wangzan101.mika.voiceprint.VoiceprintManager.DEFAULT_THRESHOLD) }
    // 录入流程:0=没在录;1..ENROLL_SEGMENTS=正在录第几段
    var recordingStep by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) recordingStep = 1 else message = tr(R.string.voiceprint_need_mic)
    }
    fun finishEnroll(ok: Boolean) {
        enrollment.segments.clear()
        recordingStep = 0
        enrolled = ok && (manager?.isEnrolled() == true)
        message = tr(if (ok) R.string.voiceprint_enroll_ok else R.string.voiceprint_enroll_failed)
    }

    PageScaffold(stringResource(R.string.voiceprint_title), onBack, scrollState = rememberScrollState(), largeTitle = true) {
        GroupCard {
            ListRow(
                MikaIcons.Mic, stringResource(R.string.voiceprint_listen), first = true,
                note = stringResource(R.string.voiceprint_listen_sub),
                onClick = {
                    val next = !listen
                    if (next && !enrolled) message = tr(R.string.voiceprint_enroll_first)
                    else {
                        listen = next
                        com.wangzan101.mika.voiceprint.VoiceprintPrefs.setListen(context, next)
                        // 两路监听共用一条常驻服务:唤醒词还开着就别停服务
                        if (next) WakeService.ensureStarted(context)
                        else if (!com.wangzan101.mika.wake.WakeStore.enabled(context)) WakeService.stop(context)
                    }
                },
            ) {
                MikaSwitch(listen, onCheckedChange = null)
            }
        }
        GroupLabel(stringResource(R.string.voiceprint_enroll_group))
        GroupCard {
            ListRow(
                MikaIcons.Heart,
                when {
                    recordingStep > 0 -> stringResource(R.string.voiceprint_recording_step, recordingStep)
                    enrolled -> stringResource(R.string.voiceprint_enrolled)
                    else -> stringResource(R.string.voiceprint_enroll_action)
                },
                first = true,
                note = stringResource(R.string.voiceprint_enroll_sub),
                onClick = {
                    if (recordingStep > 0) return@ListRow
                    if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        recordingStep = 1
                    } else micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                },
            ) { RowChevron() }
            if (enrolled) {
                ListRow(
                    MikaIcons.Close, stringResource(R.string.voiceprint_delete),
                    onClick = {
                        scope.launch {
                            manager?.clear()
                            enrolled = false
                            if (listen) {
                                listen = false
                                com.wangzan101.mika.voiceprint.VoiceprintPrefs.setListen(context, false)
                                if (!com.wangzan101.mika.wake.WakeStore.enabled(context)) WakeService.stop(context)
                            }
                            message = tr(R.string.voiceprint_deleted)
                        }
                    },
                ) { RowChevron() }
            }
        }
        GroupLabel(stringResource(R.string.voiceprint_threshold_group))
        GroupCard {
            ListRow(
                MikaIcons.Code, stringResource(R.string.voiceprint_threshold),
                note = stringResource(R.string.voiceprint_threshold_sub),
            ) {
                TextButton(onClick = {
                    val next = (threshold - 0.05f).coerceAtLeast(0.30f)
                    threshold = next
                    com.wangzan101.mika.voiceprint.VoiceprintPrefs.setThreshold(context, next)
                    manager?.threshold = next
                }) { Text("-") }
                Text(String.format("%.2f", threshold), style = MikaType.Body)
                TextButton(onClick = {
                    val next = (threshold + 0.05f).coerceAtMost(0.80f)
                    threshold = next
                    com.wangzan101.mika.voiceprint.VoiceprintPrefs.setThreshold(context, next)
                    manager?.threshold = next
                }) { Text("+") }
            }
        }
        message?.let { msg ->
            AlertDialog(
                onDismissRequest = { message = null },
                confirmButton = { TextButton(onClick = { message = null }) { Text(stringResource(R.string.personal_ok)) } },
                text = { Text(msg) },
            )
        }
    }

    // 录入流程:逐段录 5 秒,攒够 3 段交给声纹注册;录的时候暂停常驻监听侧的判定
    LaunchedEffect(recordingStep) {
        if (recordingStep <= 0 || manager == null) return@LaunchedEffect
        com.wangzan101.mika.voiceprint.VoiceprintPrefs.setRecordingPaused(true)
        try {
            val recorder = PcmRecorder(maxMs = ENROLL_SEGMENT_MS, streaming = false)
            if (!withContext(Dispatchers.IO) { recorder.start() }) {
                finishEnroll(false)
                return@LaunchedEffect
            }
            for (chunk in recorder.chunks) { /* 录满 maxMs 自停后循环退出 */ }
            val pcm = withContext(Dispatchers.IO) { recorder.stop() }
            if (pcm.isEmpty()) {
                finishEnroll(false)
                return@LaunchedEffect
            }
            enrollment.segments.add(pcm.toFloatArray())
            if (recordingStep < ENROLL_SEGMENTS) {
                delay(SEGMENT_GAP_MS)
                recordingStep += 1
            } else {
                val ok = manager.enroll(enrollment.segments.toList())
                finishEnroll(ok)
            }
        } finally {
            com.wangzan101.mika.voiceprint.VoiceprintPrefs.setRecordingPaused(false)
        }
    }
}

/** 一次录入会话收集到的注册段;跨录制轮次保留,录完三段统一交给 [com.wangzan101.mika.voiceprint.VoiceprintManager.enroll]。 */
private class EnrollmentState {
    val segments = mutableListOf<FloatArray>()
}

private const val ENROLL_SEGMENTS = 3
private const val ENROLL_SEGMENT_MS = 5_000
private const val SEGMENT_GAP_MS = 1_000L
