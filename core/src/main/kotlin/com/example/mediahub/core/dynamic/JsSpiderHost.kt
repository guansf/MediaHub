package com.example.mediahub.core.dynamic

import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.ClassShutter
import org.mozilla.javascript.Context
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.Function
import org.mozilla.javascript.NativeJSON
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** 脚本超时：死循环、超大正则都会走到这里。 */
class ScriptTimeoutException(message: String) : RuntimeException(message)

/**
 * JS 脚本执行资源上限，按站点配置。
 *
 * 此前超时固定 15s、指令检查点固定 1 万条，不可按站调整：可信源想放宽、
 * 不可信源想收紧都做不到。这个配置载体让宿主能按站点风险分别设定：
 * - [timeoutMs]：单次动作的总时限，Future 与指令观察者共用。
 * - [instructionSlice]：每隔多少条指令检查一次超时，越小越灵敏但越慢。
 */
data class ScriptLimits(
    val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    val instructionSlice: Int = DEFAULT_INSTRUCTION_SLICE,
) {
    init {
        require(timeoutMs > 0) { "timeoutMs 必须为正数，实际 $timeoutMs" }
        require(instructionSlice > 0) { "instructionSlice 必须为正数，实际 $instructionSlice" }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 15_000L
        const val DEFAULT_INSTRUCTION_SLICE = 10_000
        val DEFAULT = ScriptLimits()
    }
}

/**
 * JS 爬虫宿主（Rhino）。
 *
 * 三个设计取舍：
 * 1. **单线程执行**：所有调用投递到同一条守护线程。Rhino 的 Context 与线程绑定，
 *    跨线程共享 scope 会出难查的问题，单线程反而最简单也最快（脚本本来就是 IO 密集）。
 * 2. **沙箱**：ClassShutter 一律拒绝 `java.*` 包访问，脚本碰不到反射和文件系统；
 *    网络只能走 [req] → [SpiderNetBridge] → 宿主注入的 HttpGet。
 * 3. **死循环可中断**：解释模式 + 指令计数观察者，超时就抛错，不会把手机 CPU 吃死。
 *
 * 脚本约定（与 TVBox JS 爬虫同形）：
 * ```js
 * function home()            -> '{"class":[...],"list":[...]}'
 * function category(tid, pg) -> '{"list":[...]}'
 * function detail(id)        -> '{"list":[{vod_play_from, vod_play_url, ...}]}'
 * function search(kw)        -> '{"list":[...]}'
 * function player(flag,url)  -> '{"url":"...","parse":0}'
 * function init(ext)         // 可选
 * ```
 */
class JsSpiderHost(
    private val script: String,
    private val scriptName: String = "spider.js",
    private val log: (String) -> Unit = {},
    private val timeoutMs: Long = ScriptLimits.DEFAULT_TIMEOUT_MS,
    private val instructionSlice: Int = ScriptLimits.DEFAULT_INSTRUCTION_SLICE,
) : DynamicSpiderAbi, AutoCloseable {

    /** 按站点配置资源上限，timeoutMs 与指令检查点一起传。 */
    constructor(script: String, scriptName: String, log: (String) -> Unit, limits: ScriptLimits) :
            this(script, scriptName, log, limits.timeoutMs, limits.instructionSlice)

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "mediahub-js").apply { isDaemon = true }
    }

    @Volatile
    private var closed = false

    @Volatile
    private var bootError: String? = null

    private var context: Context? = null
    private var scope: Scriptable? = null

    init {
        ensureSandboxInstalled()
    }

    /** 脚本里有没有定义某个全局函数，避免把「没实现」当成「执行失败」。 */
    @Volatile
    private var definedFunctions: Set<String> = emptySet()

    override fun init(ext: String) {
        onEngine("init") { cx, s ->
            if ("init" in definedFunctions) invoke(cx, s, "init", arrayOf(ext))
            else Unit
        }
        log("js spider ready: $scriptName funcs=$definedFunctions")
    }

    override fun home(): String = callScript("home")

    override fun category(tid: String, page: Int): String =
        callScript("category", tid, page.toDouble())

    override fun detail(id: String): String = callScript("detail", id)

    override fun search(keyword: String): String = callScript("search", keyword)

    override fun player(flag: String, url: String): String = callScript("player", flag, url)

    override fun close() {
        if (closed) return
        closed = true
        executor.shutdownNow()
    }

    private fun callScript(fn: String, vararg args: Any?): String {
        val argv: Array<Any?> = args.map { it }.toTypedArray()
        // 注意：不能在这里提前判「有没有定义」，脚本首次调用才启动引擎，
        // 提前判会导致引擎永远不启动、所有动作静默返回空。
        val result = onEngine<Any?>(fn) { cx, s ->
            if (fn !in definedFunctions) {
                // 脚本没实现这个动作是合法情况（例如只做搜索的脚本），返回空让上层降级
                log("js spider has no $fn(), return empty")
                null
            } else {
                invoke(cx, s, fn, argv)
            }
        }
        return stringify(result)
    }

    private fun <T> onEngine(action: String, block: (Context, Scriptable) -> T?): T? {
        if (closed) throw IllegalStateException("JS 引擎已关闭")
        bootError?.let { throw IllegalStateException("JS 引擎启动失败: $it") }
        val future = executor.submit(
            Callable {
                val (cx, s) = ensureEngine()
                SandboxContextFactory.arm(timeoutMs)
                try {
                    block(cx, s)
                } finally {
                    SandboxContextFactory.disarm()
                }
            }
        )
        return try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            future.cancel(true)
            throw ScriptTimeoutException("JS $action 执行超时（${timeoutMs}ms），已中断")
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }

    /** 只在引擎线程执行。首次调用时建 Context 并跑完脚本。 */
    private fun ensureEngine(): Pair<Context, Scriptable> {
        context?.let { return it to scope!! }
        val cx = Context.enter()
        try {
            cx.optimizationLevel = -1
            cx.languageVersion = Context.VERSION_ES6
            cx.instructionObserverThreshold = instructionSlice
            // 一律拒绝 java.* 包访问：脚本拿不到反射，也就绕不出沙箱
            cx.setClassShutter(ClassShutter { false })

            val s = cx.initStandardObjects()
            ScriptableObject.putProperty(s, "req", ReqFunction())
            ScriptableObject.putProperty(s, "log", LogFunction())

            cx.evaluateString(s, PRELUDE + script, scriptName, 1, null)

            val funcs = FUNCTION_NAMES.filter { name ->
                val v = ScriptableObject.getProperty(s, name)
                v is Function
            }.toSet()
            definedFunctions = funcs
            context = cx
            scope = s
            return cx to s
        } catch (e: Throwable) {
            bootError = "${e::class.simpleName}: ${e.message}"
            Context.exit()
            throw e
        }
    }

    private fun invoke(cx: Context, s: Scriptable, name: String, args: Array<Any?>): Any? {
        val fn = ScriptableObject.getProperty(s, name)
        if (fn !is Function) return null
        return fn.call(cx, s, s, args)
    }

    private fun stringify(value: Any?): String = when (value) {
        null -> ""
        is CharSequence -> value.toString()
        is Number, is Boolean -> Context.toString(value)
        is Scriptable -> value.toString()
        else -> value.toString()
    }

    /** 脚本调 `req(url[, options])`：options.headers 转成扁平 JSON 交给宿主。 */
    private inner class ReqFunction : BaseFunction() {
        override fun call(cx: Context, s: Scriptable, thisObj: Scriptable, args: Array<Any?>): Any {
            if (args.isEmpty() || args[0] == null) throw IllegalArgumentException("req(url) 缺少参数")
            val url = Context.toString(args[0])
            val headersJson = headersToJson(cx, s, args.getOrNull(1))
            return SpiderNetBridge.req(url, headersJson)
        }
    }

    private inner class LogFunction : BaseFunction() {
        override fun call(cx: Context, s: Scriptable, thisObj: Scriptable, args: Array<Any?>): Any {
            log("js: " + args.joinToString(" ") { Context.toString(it) })
            return Context.getUndefinedValue()
        }
    }

    /**
     * 兼容两种写法：
     * - `req(url, {headers:{Referer:"..."}})` —— TVBox 风格
     * - `req(url, {Referer:"..."})`           —— 直接把请求头当第二参数
     */
    private fun headersToJson(cx: Context, s: Scriptable, arg: Any?): String {
        if (arg !is Scriptable) return ""
        val headers = ScriptableObject.getProperty(arg, "headers")
        val target = if (headers is Scriptable) headers else arg
        val json = NativeJSON.stringify(cx, s, target, null, null)
        return json?.toString().orEmpty().let { if (it == "undefined" || it == "null") "" else it }
    }

    companion object {
        private val FUNCTION_NAMES =
            listOf("init", "home", "category", "detail", "search", "player")

        /** 补几个 TVBox 脚本常用的小工具，脚本里不必自带。 */
        private val PRELUDE = """
            function joinUrl(base, path) {
              if (!path) return base || '';
              if (String(path).indexOf('http') === 0) return String(path);
              if (!base) return String(path);
              return String(base).replace(/\/+$/, '') + '/' + String(path).replace(/^\/+/, '');
            }
            function _fmt(fmt, date) {
              var d = date || new Date();
              return String(fmt)
                .replace('{y}', d.getFullYear())
                .replace('{m}', ('0' + (d.getMonth() + 1)).slice(-2))
                .replace('{d}', ('0' + d.getDate()).slice(-2));
            }
        """.trimIndent()
    }
}

/**
 * 指令计数观察者：脚本执行超过期限就抛错。
 *
 * Rhino 只有解释模式会统计指令数，所以 `optimizationLevel` 必须是 -1。
 * 全局工厂只能安装一次，装失败（例如被别的库抢先）就降级为只靠 Future 超时兜底。
 */
private class SandboxContextFactory : ContextFactory() {

    override fun makeContext(): Context {
        val cx = super.makeContext()
        cx.optimizationLevel = -1
        cx.instructionObserverThreshold = 10_000
        return cx
    }

    override fun observeInstructionCount(cx: Context, instructionCount: Int) {
        val deadline = deadline.get() ?: return
        if (System.currentTimeMillis() > deadline) {
            throw ScriptTimeoutException("JS 脚本执行超时（指令计数触发），已强制中断")
        }
    }

    companion object {
        private val deadline = ThreadLocal<Long>()

        @Volatile
        private var installed = false

        fun installOnce() {
            if (installed) return
            synchronized(this) {
                if (installed) return
                installed = runCatching { ContextFactory.initGlobal(SandboxContextFactory()) }.isSuccess
            }
        }

        fun arm(timeoutMs: Long) {
            deadline.set(System.currentTimeMillis() + timeoutMs)
        }

        fun disarm() {
            deadline.remove()
        }
    }
}

private val sandboxReady: Boolean by lazy {
    SandboxContextFactory.installOnce()
    true
}

/** JsSpiderHost 构造前调用一次，确保沙箱工厂已装好。 */
internal fun ensureSandboxInstalled(): Boolean = sandboxReady
