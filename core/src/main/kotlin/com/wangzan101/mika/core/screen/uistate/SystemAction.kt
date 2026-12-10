package com.wangzan101.mika.core.screen.uistate

/**
 * 经安卓标准接口(intent)做的系统动作:设闹钟、计时器,打开闹钟列表,打开预填好的新日程。
 * 由手机上装着的时钟、日历 App 接手;没有 App 接时端口报 [SystemActionResult.NOT_SUPPORTED],模型退回去操作界面。
 */
sealed interface SystemAction {
    /** [days] 每周重复的日子,按 java.util.Calendar 的写法(1 = 周日 … 7 = 周六),空 = 只响一次。 */
    data class SetAlarm(val hour: Int, val minute: Int, val label: String? = null, val days: List<Int> = emptyList(), val vibrate: Boolean? = null) : SystemAction
    data class SetTimer(val seconds: Int, val label: String? = null) : SystemAction
    data object ShowAlarms : SystemAction
    /** 起止为毫秒时间戳;[allDay] 时只看日期。 */
    data class AddCalendarEvent(
        val title: String, val beginMs: Long, val endMs: Long? = null, val allDay: Boolean = false,
        val location: String? = null, val description: String? = null,
    ) : SystemAction

    /**
     * 调系统音量(T10.1,2026-12-10):AudioManager 直调,无界面无声无息。[stream] 0=铃声 1=系统
     * 3=媒体(默认) 4=闹钟 5=通知;[volume] 直接设档(0..该流上限),[adjust] "up"/"down" 步进一档,
     * 两个都不给就是查询当前档位。
     */
    data class SetVolume(val stream: Int = 3, val volume: Int? = null, val adjust: String? = null) : SystemAction

    /** 手电筒(压测 2026-12-10,用户实测模型绕路试相机闪光灯 18 次失败):CameraManager.setTorchMode
     *  直调,不开任何界面;[on] true=开 false=关。相机被占用时系统抛错,如实报。 */
    data class ToggleTorch(val on: Boolean) : SystemAction

    /** 交给 App 后不留界面(闹钟、计时器、音量、手电筒);其余在 PainMod 的屏上打开那个 App 的页面。 */
    val silent: Boolean get() = this is SetAlarm || this is SetTimer || this is SetVolume || this is ToggleTorch
}

/**
 * 系统动作的结果。[result] 失败时原因为 [NOT_SUPPORTED](没有 App 接这个动作)、app_in_use_by_user、launch_failed 等;
 * [handledBy] 接手的 App 的包名;[nextAlarmBefore] / [nextAlarmAfter] 是动作前后系统报的下一个闹钟(毫秒时间戳,没有为 null),
 * [alarmReadable] 为 false 时读不到;[showing]:动作之后 PainMod 的屏上开着 [handledBy] 的页面(本该悄悄设好的,App 却开了界面)。
 */
data class SystemActionResult(
    val result: ActionResult,
    val handledBy: String? = null,
    val nextAlarmBefore: Long? = null,
    val nextAlarmAfter: Long? = null,
    val alarmReadable: Boolean = false,
    val showing: Boolean = false,
    /** 批量直写日程成功后，日历提供方逐条返回的事件地址。 */
    val eventUris: List<String> = emptyList(),
    /** 音量动作([SystemAction.SetVolume])的档位:动作前/后;null = 非音量动作。 */
    val volumeBefore: Int? = null,
    val volumeAfter: Int? = null,
) {
    companion object {
        const val NOT_SUPPORTED = "not_supported"
    }
}
