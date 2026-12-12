package com.wangzan101.mika.wake

/**
 * 唤醒引擎槽:把「引擎」和「配置版本」绑在一起,调用方每轮按版本取引擎,不能长期攥着某个实例。
 *
 * 背景(2026-12-13 回归):改唤醒词时监听循环会关掉旧引擎、重建新引擎,但循环仍用开头存下的
 * 局部变量喂数据——[com.wangzan101.mika.voice.ondevice.OnDeviceKws] 关闭后 feed 永远返回 null,
 * 于是新旧唤醒词同时失效,且每次改词必现。把取引擎的动作收进这里后,循环里不存在「旧引用」,
 * 版本一变拿到的必定是新引擎。
 *
 * 换引擎的顺序是「先开新的,成功后再关旧的」:开不出来(模型没就位)时旧引擎仍留着,
 * 调用方看到 null 只是这轮不喂,不会把还能用的东西拆掉。不是线程安全的,由监听循环单线程使用。
 */
internal class WakeEngineSlot<T : Any>(
    private val open: () -> T?,
    private val close: (T) -> Unit,
) {
    /** 当前引擎;为 null 表示还没开出来。 */
    var current: T? = null
        private set

    /** 当前引擎对应的配置版本;没开出来时是 [Int.MIN_VALUE]。 */
    var version: Int = Int.MIN_VALUE
        private set

    /**
     * 取 [v] 这一版配置对应的引擎:版本没变复用当前的;变了就开新的,成功后才关旧的。
     * 开不出来返回 null(调用方负责提示与重试),此时 [current] 保持原样不变。
     */
    fun forVersion(v: Int): T? {
        val cur = current
        if (cur != null && v == version) return cur
        val next = open() ?: return null
        current = next
        version = v
        if (cur != null) close(cur)
        return next
    }

    /** 服务收场时关掉当前引擎。 */
    fun closeCurrent() {
        current?.let(close)
        current = null
    }
}
