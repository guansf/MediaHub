package com.example.mediahub.core.dynamic

/**
 * Python 调用的超时与降级判定。
 *
 * 和 JS 的关键差异：Rhino 可以用指令观察者从内部打断，**CPython 没有安全的外部中断手段**。
 * 宿主能做的只有「不再等待」——超时的那个线程仍在后台跑，直到它自己返回。
 * 所以这里除了报超时，还必须把爬虫标记为不可用：否则每次换台都往单线程执行器里塞一个
 * 卡死任务，几分钟后堆出一串永远不返回的调用，界面表现成「一直加载中」，比直接报错更难查。
 *
 * 纯状态机，不碰平台 API，便于单测。
 */
class PythonCallGuard(
    val timeoutMs: Long,
    private val maxConsecutiveTimeouts: Int = 1,
) {

    init {
        require(timeoutMs > 0) { "timeoutMs 必须为正数，当前 $timeoutMs" }
        require(maxConsecutiveTimeouts >= 1) { "maxConsecutiveTimeouts 至少为 1" }
    }

    private var consecutiveTimeouts = 0
    private var degraded = false

    /** 调用前先问一句：这个爬虫还能不能用。已降级就快速失败，不再排队。 */
    @Synchronized
    fun ensureUsable() {
        if (degraded) throw degradedException()
    }

    @Synchronized
    fun onSuccess() {
        consecutiveTimeouts = 0
    }

    /** 记录一次超时，返回给调用方抛出的异常。 */
    @Synchronized
    fun onTimeout(endpoint: String): ScriptTimeoutException {
        consecutiveTimeouts++
        if (consecutiveTimeouts >= maxConsecutiveTimeouts) degraded = true
        val tail = if (degraded) {
            "，并已标记该爬虫不可用（重新加载源可恢复）；脚本里的死循环需要自己修。"
        } else {
            "；脚本里的死循环需要自己修。"
        }
        return ScriptTimeoutException(
            "Python 爬虫 $endpoint 执行超过 ${timeoutMs}ms 未返回。" +
                "CPython 无法从外部强制中断线程，宿主已停止等待$tail",
        )
    }

    @Synchronized
    fun isDegraded(): Boolean = degraded

    /** 重新加载源时复位，给修好的脚本一次机会。 */
    @Synchronized
    fun reset() {
        consecutiveTimeouts = 0
        degraded = false
    }

    private fun degradedException(): ScriptTimeoutException = ScriptTimeoutException(
        "Python 爬虫已因之前的超时被标记为不可用，本次调用直接拒绝。" +
            "请修复脚本中的死循环后重新加载源（避免每次请求都往执行器里塞一个卡死任务）。",
    )
}
