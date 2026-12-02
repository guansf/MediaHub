package com.example.mediahub

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.example.mediahub.core.parse.SniffBridge
import com.example.mediahub.core.parse.SniffHit
import com.example.mediahub.core.parse.SniffOutcome
import com.example.mediahub.core.parse.SniffRules
import com.example.mediahub.core.parse.SniffSource
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 平台层 WebView 嗅探桥：用真 WebView 加载待解析网页，采集它发起的视频请求。
 *
 * 对齐 TVBox PlayFragment 的两条通道：
 * 1. shouldInterceptRequest —— 页面里 <video>/<source> 触发的真实网络请求，最可靠；
 * 2. onPageFinished 注入 JS —— 扫 DOM 的 video.src / source.src / 常见 player 全局变量，
 *    对付「地址在 JS 里拼出来、没发独立请求」的站点（onJsPrompt 回传）。
 *
 * 生命周期难点：WebView 必须在主线程创建/销毁，而 [sniff] 被 ParseDispatcher 在 IO
 * 线程调用。用 CountDownLatch 把异步回调转成同步返回，超时后强制销毁，绝不把
 * WebView 泄漏在后台（否则退出点播页后还会继续跑页面脚本）。
 */
class AndroidSniffBridge(private val context: Context) : SniffBridge {

    private val main = Handler(Looper.getMainLooper())

    @SuppressLint("SetJavaScriptEnabled")
    override fun sniff(url: String, headers: Map<String, String>, timeoutMs: Long): SniffOutcome {
        val hits = Collections.synchronizedList(mutableListOf<SniffHit>())
        val latch = CountDownLatch(1)
        val finished = AtomicBoolean(false)
        val holder = arrayOfNulls<WebView>(1)
        val finalUrl = arrayOf(url)
        val start = System.currentTimeMillis()

        main.post {
            try {
                val wv = WebView(context.applicationContext)
                holder[0] = wv
                wv.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    loadWithOverviewMode = true
                    useWideViewPort = true
                    @Suppress("DEPRECATION")
                    mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    mediaPlaybackRequiresUserGesture = false
                    val ua = headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
                    if (!ua.isNullOrBlank()) userAgentString = ua
                }
                // 不真正显示：1px 隐藏，但仍能完整执行页面脚本与发请求
                @Suppress("DEPRECATION")
                wv.layoutParams = android.widget.FrameLayout.LayoutParams(1, 1)
                wv.addJavascriptInterface(object : Any() {
                    @JavascriptInterface
                    fun push(raw: String) {
                        onCandidate(raw, SniffSource.JS_PLAYER, headers, hits, "js")
                    }
                }, "mediahubSniff")

                wv.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = false

                    @Suppress("DEPRECATION")
                    override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean = false

                    override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                        if (!loadedUrl.isNullOrBlank()) finalUrl[0] = loadedUrl
                        Log.i(TAG, "[CHECK] sniff onPageFinished url=${loadedUrl?.take(120)}")
                        // JS 兜底：抓 DOM 里的 video/source 与几个常见播放器全局变量。
                        // evaluateJavascript 是异步的，留 400ms 让它把 prompt 回传完再放行，
                        // 否则 JS 通道的候选还没进来就被超时/latch 切断了。
                        view?.evaluateJavascript(JS_SNIFF, null)
                        main.postDelayed({ finishOnce(finished, latch) }, 400L)
                    }

                    @Suppress("DEPRECATION")
                    override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                        val target = request?.url?.toString() ?: return null
                        val reqHeaders = request.requestHeaders.mapValues { it.value }
                        onCandidate(target, SniffSource.INTERCEPT, reqHeaders + headers, hits, "intercept")
                        return null // 不改写响应，让页面正常加载（拦截只做观察）
                    }
                }
                wv.webChromeClient = object : WebChromeClient() {
                    override fun onJsPrompt(
                        view: WebView?,
                        url: String?,
                        message: String?,
                        defaultValue: String?,
                        result: android.webkit.JsPromptResult?,
                    ): Boolean {
                        if (message != null && message.startsWith("mediahub://sniff?")) {
                            val raw = message.removePrefix("mediahub://sniff?")
                            onCandidate(raw, SniffSource.VIDEO_TAG, headers, hits, "prompt")
                            result?.confirm()
                            return true
                        }
                        return super.onJsPrompt(view, url, message, defaultValue, result)
                    }
                }

                val extra = headers.filterKeys { it.equals("User-Agent", true) }
                wv.loadUrl(url, extra)
                Log.i(TAG, "[CHECK] sniff loadUrl url=${url.take(120)} timeout=${timeoutMs}ms")
            } catch (e: Exception) {
                Log.e(TAG, "[CHECK] sniff setup failed: ${e.javaClass.simpleName}: ${e.message}")
                finishOnce(finished, latch)
            }
        }

        try {
            // 命中视频后不立即 countDown，而是等 onPageFinished 或超时 —— 这样 JS 兜底
            // 通道也有机会补候选；代价是最多等一个完整页面加载，演练页很小可忽略。
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }

        val elapsed = System.currentTimeMillis() - start
        val snapshot = synchronized(hits) { hits.toList() }
        // 补 Cookie：CookieManager 里的整段 cookie 挂到每条命中上，供播放器带过去
        val cookie = runCatching { CookieManager.getInstance().getCookie(finalUrl[0]) }.getOrDefault("").orEmpty()
        val withCookie = snapshot.map { hit ->
            if (cookie.isNotBlank()) hit.copy(headers = hit.headers + mapOf("Cookie" to cookie)) else hit
        }
        Log.i(
            TAG,
            "[CHECK] sniff done elapsed=${elapsed}ms hits=${withCookie.size} " +
                "urls=${withCookie.map { it.url.take(80) }} cookie='${cookie.take(40)}'",
        )

        // 主线程销毁：stopLoading + load about:blank + remove + destroy
        main.post {
            holder[0]?.let { wv ->
                runCatching {
                    wv.stopLoading()
                    wv.loadUrl("about:blank")
                    wv.parent?.let { (it as? android.view.ViewGroup)?.removeView(wv) }
                    wv.destroy()
                }
                Log.i(TAG, "[CHECK] sniff webview destroyed")
            }
        }
        return SniffOutcome(hits = withCookie, finalUrl = finalUrl[0], elapsedMs = elapsed)
    }

    /** 记录一条候选：只有符合 SniffRules 视频判据的才收，避免把 js/css 全塞进去。 */
    private fun onCandidate(
        raw: String,
        from: SniffSource,
        baseHeaders: Map<String, String>,
        hits: MutableList<SniffHit>,
        tag: String,
    ) {
        if (!SniffRules.isVideoUrl(raw)) return
        val hit = SniffHit(url = raw, headers = baseHeaders, from = from)
        synchronized(hits) { hits += hit }
        Log.i(TAG, "[CHECK] sniff candidate[$tag] from=${from.name} url=${raw.take(120)}")
    }

    private fun finishOnce(flag: AtomicBoolean, latch: CountDownLatch) {
        if (flag.compareAndSet(false, true)) latch.countDown()
    }

    companion object {
        private const val TAG = "MediaHub"

        /**
         * onPageFinished 后注入。按优先级找 <video src> → <source src> → 常见播放器变量，
         * 用 prompt 把结果回传给宿主（evaluateJavascript 拿返回值在部分 ROM 上不稳，
         * prompt 是 TVBox 同款打法）。加 duplicate 去重靠 core 的 pickBest。
         */
        private val JS_SNIFF = """
            (function(){
              try {
                var found = [];
                var v = document.querySelector('video');
                if (v && v.src) found.push(v.src);
                var s = document.querySelector('source');
                if (s && s.src) found.push(s.src);
                ['playerSrc','player','__PLAYER_URL__','videoUrl'].forEach(function(k){
                  try { var x = window[k]; if (typeof x === 'string' && x.indexOf('http')===0) found.push(x);
                        else if (x && typeof x.src === 'string') found.push(x.src); } catch(e){}
                });
                for (var i=0;i<found.length;i++){ prompt('mediahub://sniff?'+found[i]); }
                if (window.mediahubSniff && found.length) window.mediahubSniff.push(found[0]);
              } catch(e){ prompt('mediahub://sniff-error?'+e.message); }
            })();
        """.trimIndent()
    }
}
