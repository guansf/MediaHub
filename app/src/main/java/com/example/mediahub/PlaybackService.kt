package com.example.mediahub

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.example.mediahub.core.player.EpisodeRef
import com.example.mediahub.core.player.PlayCandidate
import com.example.mediahub.core.player.Quality
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 后台播放服务。
 *
 * 播放器从 [PlayerActivity] 搬到这里，是为了让「离开播放页」不再等于「停止播放」：
 * 手机用户切微信、锁屏、拔耳机都是常态，播放器必须活在 Activity 之外。
 *
 * 用 [MediaSessionService] 而不是自己 startForeground + NotificationCompat：
 * - 通知栏、锁屏、蓝牙耳机、车载需要的按钮与元数据，Media3 用 MediaSession 统一接管
 * - 前台服务的启动与退出、通知的显隐跟着播放状态自动走，不用手写状态机（手写最容易漏的是
 *   「暂停后忘了降级前台服务」和「暂停再播没有重新 startForeground」）
 *
 * 生命周期约定：
 * - 用户按返回键 = 不看这个台了 → 播放页 `finish()` 时调 [PlaybackBridge.stopPlayback]，服务 stopSelf
 * - 用户按 Home / 锁屏 = 只是切走 → Activity 销毁但服务与播放器继续，通知栏留控制条
 */
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private lateinit var engine: PlaybackEngine

    override fun onCreate() {
        super.onCreate()
        engine = PlaybackEngine(
            context = this,
            episodeResolver = { episode -> resolveEpisode(episode) },
            // 没有清单时（首页续播/补清单失败）的兜底：按标题把整部剧的清单找回来
            playlistResolver = { title ->
                withContext(Dispatchers.IO) {
                    PlaylistRecovery.resolve(AppState.source.spider, title)
                }
            },
        )
        // 先把播放器建出来：MediaSession.Builder 要求一个非空 Player
        engine.prepare()
        val exo: ExoPlayer = requireNotNull(engine.player) { "player not prepared" }

        session = MediaSession.Builder(this, exo).build()
        // 解码模式切换会重建播放器，会话必须换绑，否则通知栏按的是一个已经 release 的实例
        engine.onPlayerReplaced = { rebuilt ->
            session?.player = rebuilt
            Log.i(PlayerActivity.TAG, "[CHECK] session rebound to rebuilt player")
        }
        PlaybackBridge.attach(engine)
        Log.i(
            PlayerActivity.TAG,
            "[CHECK] playback service onCreate uid=${android.os.Process.myUid()} " +
                "sdk=${Build.VERSION.SDK_INT}",
        )
    }

    /**
     * 解析某一集的候选地址，供自动连播使用。
     *
     * 和详情页点集时走的是同一条链路（playerContent → 解析分发），
     * 区别只是「谁在什么时候发起」：这里由播放器在上一集播完时发起。
     * 每条线路独立 try/catch：一条解析失败不影响其它线路，全部失败返回空列表，
     * 由引擎提示「没有可播放地址」，而不是抛到服务里把播放打断。
     */
    private suspend fun resolveEpisode(episode: EpisodeRef): List<PlayCandidate> =
        withContext(Dispatchers.IO) {
            val spider = AppState.source.spider
            val dispatcher = AppState.source.dispatcher
            episode.lines.mapNotNull { line ->
                runCatching {
                    val content = spider.playerContent(line.flag, line.url)
                    val result = dispatcher.dispatch(content, line.flag)
                    Log.i(
                        PlayerActivity.TAG,
                        "[CHECK] auto next line=${line.flag} ep=${episode.name} " +
                            "mode=${result.mode} via=${result.via} url=${result.url}",
                    )
                    PlayCandidate(
                        title = episode.name,
                        url = result.url,
                        lineFlag = line.flag,
                        headers = result.headers,
                        parseMode = result.mode,
                        via = result.via,
                        quality = Quality.detect(line.flag),
                    )
                }.onFailure {
                    Log.e(
                        PlayerActivity.TAG,
                        "[CHECK] auto next line=${line.flag} ep=${episode.name} resolve failed: ${it.message}",
                    )
                }.getOrNull()
            }
        }

    /**
     * 播放请求入口。
     *
     * 同一个请求会被重复投递（Activity 重建、点通知回来），这里做去重：
     * 内容相同且不是「换台」语义时就保持现状，避免从通知回到播放页把进度打回起点。
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 必须交给父类：Media3 在这里处理媒体按钮、通知栏按钮用的那些「只有 action 没有内容」的 Intent
        val handled = super.onStartCommand(intent, flags, startId)

        // 没有 Intent = 系统粘性重启或绑定回调，此时播放状态由会话自己维护，绝不能 stopSelf
        if (intent == null) {
            // 没有播放请求又没有在放：多半是粘性重启把空服务拉起来了，直接收摊，别留个占位的常驻服务
            if (engine.currentKey().isEmpty()) {
                Log.i(PlayerActivity.TAG, "[CHECK] playback service restarted with nothing to play, stop self")
                stopSelfResult(startId)
            } else {
                Log.i(PlayerActivity.TAG, "[CHECK] playback service command (no intent), keep running")
            }
            return handled
        }

        val request = PlaybackRequest.fromIntent(intent)
        if (request == null) {
            // 通知栏/锁屏按钮也是 startService 进来的，但只带 action 不带播放参数。
            // 以前这里当成「无效请求」直接 stopSelf，等于用户一点通知栏暂停就把服务杀了。
            if (engine.currentKey().isEmpty()) {
                Log.i(PlayerActivity.TAG, "[CHECK] playback service command action=${intent.action} with nothing to play, stop self")
                stopSelfResult(startId)
            } else {
                Log.i(
                    PlayerActivity.TAG,
                    "[CHECK] playback service command action=${intent.action} (no media request), keep running",
                )
            }
            return handled
        }

        val sameContent = engine.currentKey() == request.key
        val restart = !sameContent || request.switchAt > 0L
        Log.i(
            PlayerActivity.TAG,
            "[CHECK] playback service start key=${request.key.take(60)} same=$sameContent " +
                "switchAt=${request.switchAt} restart=$restart",
        )

        if (restart) {
            engine.load(request)
        } else {
            Log.i(PlayerActivity.TAG, "[CHECK] same request, keep current playback (${engine.currentTitle()})")
        }
        bindSessionActivity(intent)
        return handled
    }

    /** MediaController 连接时会话必须已经存在，否则连接直接失败。 */
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /**
     * 点通知/锁屏回到播放页。
     *
     * `reopen=true` 是给播放页的信号：**不要重新发起播放请求**，只是把界面接回正在播放的会话。
     * 没有这个标记，点通知会把进度打回起点 —— 这是「后台播放」最容易翻车的一处。
     */
    private fun bindSessionActivity(source: Intent) {
        val reopen = Intent(this, PlayerActivity::class.java).apply {
            putExtras(source)
            putExtra("reopen", true)
            // Activity 已在栈里就复用，避免叠出第二层播放页
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val pending = PendingIntent.getActivity(
            this,
            0,
            reopen,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        session?.setSessionActivity(pending)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val playing = session?.player?.isPlaying == true
        Log.i(PlayerActivity.TAG, "[CHECK] task removed playing=$playing")
        // 默认实现会在「没在播」时 stopSelf；正在播就交给系统按前台服务规则处理
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        Log.i(PlayerActivity.TAG, "[CHECK] playback service onDestroy")
        // 服务要没了才真正「离开播放」，这里落盘进度与观看记录，交给首页「继续观看」
        runCatching { engine.saveProgressAndRecord() }
            .onFailure { Log.w(PlayerActivity.TAG, "[CHECK] save on destroy failed: ${it.message}") }
        session?.release()
        session = null
        engine.release()
        PlaybackBridge.detach(engine)
        super.onDestroy()
    }
}
