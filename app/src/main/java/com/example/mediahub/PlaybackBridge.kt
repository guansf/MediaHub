package com.example.mediahub

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * 播放页与服务之间的桥。
 *
 * 播放器搬进 [PlaybackService] 之后，UI 需要两样东西：引擎状态（换线/清晰度/解码模式）
 * 和一堆「非标准播放器」的操作（选线路、选清晰度、重建解码器、重置重试）。
 *
 * 为什么不用 MediaController 的自定义命令：这些操作要么带 `PlayCandidate`/`Quality`
 * 这类富对象（要塞进 Bundle），要么会让播放器整体重建（会话本身要换绑），
 * 走 Session 命令只会把同一进程内的调用包一层序列化。本应用是单进程单 Activity，
 * 直接持有引擎引用更简单、也更容易就地打日志。**标准播放控制（播放/暂停/跳转）仍走 MediaController**，
 * 因为那才是通知栏、锁屏、蓝牙耳机会用到的那一套。
 */
object PlaybackBridge {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(EngineState())
    /** 当前引擎状态。引擎还没起来时是一帧空状态，播放页据此显示「正在准备播放器」。 */
    val state: StateFlow<EngineState> = _state

    private var engine: PlaybackEngine? = null
    private var pump: Job? = null

    fun current(): PlaybackEngine? = engine

    fun attach(target: PlaybackEngine) {
        engine = target
        pump?.cancel()
        pump = scope.launch { target.state.collect { _state.value = it } }
    }

    fun detach(target: PlaybackEngine) {
        if (engine === target) {
            pump?.cancel()
            pump = null
            engine = null
            _state.value = EngineState()
        }
    }

    /**
     * 把播放请求转交给服务。
     *
     * 用 `startForegroundService`（minSdk 26 起直接可用）：Android 8 的后台限制下这是
     * 唯一保证服务能起来的入口；前台服务类型已在 Manifest 声明为 mediaPlayback，
     * API 34 起缺了那条权限会直接抛 `SecurityException`。
     */
    fun startPlayback(context: Context, source: Intent) {
        val intent = Intent(context, PlaybackService::class.java).apply {
            putExtras(source)
            // 这个 extra 只对播放页有意义（压测驻留时长），服务端不关心
            removeExtra("autoFinishMs")
        }
        context.startForegroundService(intent)
    }

    /** 用户按返回键离开播放页：不是「切后台」，而是真的不看了，服务该收摊。 */
    fun stopPlayback(context: Context) {
        context.stopService(Intent(context, PlaybackService::class.java))
    }
}
