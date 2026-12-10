package com.wangzan101.mika.takeover

import org.junit.Rule
import com.wangzan101.mika.ChineseUi
import com.wangzan101.mika.DeviceTaskState
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.view.Display
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wangzan101.mika.cap.phone.a11y.DeviceSupport
import com.wangzan101.mika.cap.phone.a11y.DeviceSupport.SETTINGS
import com.wangzan101.mika.cap.phone.a11y.DeviceSupport.pollUntil
import com.wangzan101.mika.cap.phone.a11y.DeviceSupport.sh
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.shell.IMikaShell
import com.wangzan101.mika.task.ScriptedModel
import com.wangzan101.mika.task.TaskService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import com.wangzan101.mika.task.testTasks
import com.wangzan101.mika.task.TaskEnvironment

/**
 * 真机测试:痛苦模组(2026-12-09 用户绝对指令)——hand_to_user 不再等人接管。
 * 脚本模型在虚拟屏的设置页上调 hand_to_user:任务当场按诚实失败收尾(Failed),
 * 不出接管通知、不出 WaitingTakeover 状态、App 不挪到主屏、不静音。
 * 需要 PainMod 无障碍服务已开启。旧的「我来处理/处理好了」等人流程已整体切断。
 */
@RunWith(AndroidJUnit4::class)
class TakeoverTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var shell: IMikaShell
    private val model = ScriptedModel()

    @Before
    fun setUp() {
        shell = DeviceSupport.shell()
        DeviceSupport.service()
        sh("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS")
        DeviceSupport.resetScreens()
        testTasks.modelFactory = { _, _ -> model }
        testTasks.lightModelFactory = { _, _ -> null }
        testTasks.visionModelFactory = { _, _ -> null }
    }

    @After
    fun tearDown() {
        TaskService.cancel(context)
        pollUntil(10_000) { DeviceTaskState.state.value.takeIf { !it.running() } }
        testTasks.modelFactory = TaskEnvironment.defaultModelFactory
        testTasks.lightModelFactory = TaskEnvironment.defaultLightModelFactory
        testTasks.visionModelFactory = TaskEnvironment.defaultVisionModelFactory
    }

    private fun TaskState.running() = this !is TaskState.Succeeded && this !is TaskState.Failed && this !is TaskState.Cancelled

    /**
     * 本 App 通知多了时系统会自动加一条组摘要(没有标题和按钮),它可能沿用同一个频道,要跳过;
     * 之前「排在别的测试后面就拿到空标题」就是拿到了这条摘要。
     */
    private fun attentionRecord() = context.getSystemService(NotificationManager::class.java).activeNotifications
        .firstOrNull { it.notification.channelId == TaskService.CHANNEL_ATTENTION && it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 }

    private fun attentionActions(): List<String>? = attentionRecord()?.notification?.actions?.map { it.title.toString() }

    @Test
    fun handToUserEndsHonestlyWithoutWaiting() {
        TaskService.start(context, "测试接管")
        model.awaitCall()
        model.feed("phone_launch_app", """{"package":"$SETTINGS"}""")
        val launched = model.awaitCall()
        val displayId = testTasks.agentDisplayId.value
        assertTrue("no agent display; launch said: " + launched.messages.lastOrNull { it.role == com.wangzan101.mika.core.model.Role.Tool }?.parts, displayId > 0)
        val appTask = shell.topTaskId(displayId)
        assertTrue(appTask >= 0)
        val audioBefore = shell.getAudioMode(SETTINGS) ?: "allow"

        model.feed("hand_to_user", """{"reason":"captcha","message":"请完成页面上的验证"}""")
        // 任务当场按诚实失败收尾:绝无 WaitingTakeover、绝无接管通知、绝不等待
        val end = pollUntil(10_000) { DeviceTaskState.state.value.takeIf { !it.running() } }
        assertTrue("$end", end is TaskState.Failed && "请完成页面上的验证" in end.reason && "never touches the screen" in end.reason)
        assertNull("takeover notification must not appear: ${attentionActions()}", attentionActions())
        // App 没被挪走:设置一直在虚拟屏上,主屏没有被占用
        assertEquals(appTask, pollUntil(5_000) { shell.topTaskId(displayId).takeIf { it == appTask } })
        assertTrue(shell.topTaskId(Display.DEFAULT_DISPLAY) != appTask)
        // 没进接管静音:声音档位保持原样
        assertEquals(audioBefore, shell.getAudioMode(SETTINGS))
    }
}
