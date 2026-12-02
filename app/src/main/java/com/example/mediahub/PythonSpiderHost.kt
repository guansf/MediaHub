package com.example.mediahub

import android.content.Context
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.example.mediahub.core.dynamic.DynamicSpiderAbi
import com.example.mediahub.core.dynamic.PythonCallGuard
import com.example.mediahub.core.dynamic.PythonSpiderContract
import com.example.mediahub.core.dynamic.ScriptLimits
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Python 爬虫宿主（Chaquopy）。
 *
 * 与 [JsSpiderHost]、[JarSpiderHost] 走同一个 [DynamicSpiderAbi]：六个入口进出都是 JSON 字符串，
 * 下游 `DynamicSpider` / `SpiderJsonMapper` 完全不需要知道脚本是什么语言写的。
 *
 * 三个关键取舍：
 * 1. **单线程执行**：CPython 的 GIL 决定了多线程对纯 Python 计算没有并发收益，
 *    而单线程能保证脚本里 `import` 出来的模块状态不会被并发踩坏。同时它也把
 *    「一个脚本卡死」的影响面限制在这一条线程上，不会扩散到播放主线程。
 * 2. **超时只停等待、不强杀**：CPython 无法安全中断正在执行的线程（见 [PythonCallGuard]）。
 *    超时后标记爬虫不可用，避免把卡死任务越堆越多。
 * 3. **懒启动**：`Python.start` 要初始化解释器、解压 stdlib，冷启动多花几百毫秒。
 *    只有真的加载 Python 源时才付这个代价，演示/普通源不受影响。
 */
class PythonSpiderHost private constructor(
    private val context: Context,
    private val moduleName: String,
    private val ext: String,
    private val log: (String) -> Unit,
    private val limits: ScriptLimits,
    /** 需要从 assets 解出 .py 时给出相对路径（如 `spiders/x.py`），打包内置模块时为空。 */
    private val assetScript: String,
) : DynamicSpiderAbi, AutoCloseable {

    private val guard = PythonCallGuard(limits.timeoutMs)

    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "py-spider-$moduleName").apply { isDaemon = true }
    }

    @Volatile
    private var closed = false

    private var module: PyObject? = null

    /**
     * 上一次成功 init 用过的 ext。
     *
     * 装配流程会 init 两次：`open()` 里的 [start] 已经 init 过一遍（为了尽早暴露脚本错误），
     * 随后 `AppState.finishDynamic` 又按统一协议调一次 `abi.init(effectiveExt)`。
     * 两次 ext 相同就跳过第二次——真实脚本的 init 常做「设 api / 拉分类 / 建 session」
     * 这类有副作用的活，白跑一遍不只浪费一次网络，还可能覆盖掉脚本内部的可变状态。
     * JS / JAR 只被 init 一次，这里做幂等是为了让三种脚本的生命周期对齐。
     */
    @Volatile
    private var initializedExt: String? = null

    /** 宿主传入站点 ext；传空串时沿用构造时那份（AppState 走的是构造注入这条路）。 */
    override fun init(ext: String) {
        val effective = ext.ifBlank { this.ext }
        if (initializedExt == effective) return
        call("init") { script().callAttr("init", effective) }
        // 只有跑成功才记账：init 抛异常时不留下已初始化的假象，下次仍会重试
        initializedExt = effective
    }

    /** 装配：完成 init 并记录启动耗时。失败直接抛，由 AppState 统一回退演示源。 */
    fun start(): PythonSpiderHost {
        val startedAt = System.currentTimeMillis()
        // 不在这里单独 ensurePythonStarted()：解释器初始化也放到执行器线程上，
        // 保持「所有 Python 相关调用都在同一条线程」这条约束不被破坏
        init(ext)
        log("py spider ready module=$moduleName in ${System.currentTimeMillis() - startedAt}ms")
        return this
    }

    override fun home(): String = callJson("home") { script().callAttr("home") }

    override fun category(tid: String, page: Int): String =
        callJson("category") { script().callAttr("category", tid, page) }

    override fun detail(id: String): String = callJson("detail") { script().callAttr("detail", id) }

    override fun search(keyword: String): String =
        callJson("search") { script().callAttr("search", keyword) }

    override fun player(flag: String, url: String): String =
        callJson("player") { script().callAttr("player", flag, url) }

    override fun close() {
        closed = true
        module = null
        // shutdownNow 只是尽力：卡在纯 Python 循环里的任务不会响应 interrupt。
        // 这也是 guard 存在的理由——不能靠「关掉执行器」来保证资源回收。
        executor.shutdownNow()
    }

    private fun callJson(endpoint: String, block: () -> PyObject?): String {
        val obj = call(endpoint, block)
        return PythonSpiderContract.validate(endpoint, obj?.toString() ?: "")
    }

    private fun call(endpoint: String, block: () -> PyObject?): PyObject? {
        check(!closed) { "Python 爬虫已关闭，不能再调用 $endpoint" }
        guard.ensureUsable()
        val future = executor.submit(Callable { block() })
        return try {
            val result = future.get(limits.timeoutMs, TimeUnit.MILLISECONDS)
            guard.onSuccess()
            result
        } catch (e: TimeoutException) {
            future.cancel(true)
            throw guard.onTimeout(endpoint)
        } catch (e: ExecutionException) {
            throw translate(endpoint, e.cause ?: e)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IllegalStateException("Python 爬虫 $endpoint 被中断", e)
        }
    }

    /**
     * 把 Chaquopy 的包装异常翻成能照着改的话。
     *
     * `PyException` 的 message 已经带 Python traceback，原样透传最有价值——
     * 换成「Python 执行失败」这种概括只会让人再去翻 logcat。
     */
    private fun translate(endpoint: String, cause: Throwable): RuntimeException {
        val detail = cause.message?.takeIf { it.isNotBlank() } ?: cause.javaClass.simpleName
        return IllegalStateException(
            "Python 爬虫 $endpoint 执行失败：${detail.take(800)}",
            cause,
        )
    }

    /** 取模块，必要时启动解释器、解压 assets 脚本并挂到 sys.path。 */
    private fun script(): PyObject {
        module?.let { return it }
        ensurePythonStarted()
        val py = Python.getInstance()

        if (assetScript.isNotBlank()) {
            val dir = installAssetScript()
            // sys.path 只加目录，模块名由文件名决定——这样脚本内部还能 import 同目录的其它 .py
            // PyObject.get 是可空返回（取不到属性时为 null），这里取不到就是运行时坏了，
            // 直接报出来比空指针栈更好定位
            val sysPath = py.getModule("sys").get("path")
                ?: throw IllegalStateException("Python 运行时异常：sys.path 取不到")
            sysPath.callAttr("insert", 0, dir.absolutePath)
            // 新增目录后必须让 import 缓存失效，否则同名模块会命中旧路径
            py.getModule("importlib").callAttr("invalidate_caches")
            log("py sys.path += ${dir.absolutePath}")
        }

        val loaded = py.getModule(moduleName)
        module = loaded
        return loaded
    }

    /**
     * 把 assets 里的 .py 解到私有目录再 import。
     *
     * CPython 的 import 需要一个真实文件系统路径，`assets` 在 APK 里是压缩条目，
     * 不能直接加进 sys.path。写进 filesDir 而不是 cacheDir：脚本可能在多次加载间复用。
     */
    private fun installAssetScript(): File {
        val dir = File(context.filesDir, "python").apply { mkdirs() }
        val fileName = assetScript.substringAfterLast('/')
        val target = File(dir, fileName)
        val bytes = context.assets.open(assetScript).use { it.readBytes() }
        // 内容没变就不重写，省掉每次切源的 IO
        if (!target.exists() || target.length() != bytes.size.toLong()) {
            target.writeBytes(bytes)
            log("py asset extracted: $assetScript -> ${target.absolutePath} (${bytes.size} bytes)")
        }
        return dir
    }

    private fun ensurePythonStarted() {
        if (Python.isStarted()) return
        synchronized(Python::class.java) {
            if (Python.isStarted()) return
            Python.start(AndroidPlatform(context.applicationContext))
            val version = Python.getInstance().getModule("sys").get("version")
            log("python runtime started: ${version?.toString()?.take(40) ?: "unknown"}")
        }
    }

    companion object {
        /**
         * @param scriptRef entry.ref，形如 `demo_py_spider.py` 或 `spiders/demo.py`
         * @param fromAssets 为 true 时按 assets 相对路径解压后再 import
         */
        fun open(
            context: Context,
            scriptRef: String,
            ext: String,
            log: (String) -> Unit,
            limits: ScriptLimits = ScriptLimits.DEFAULT,
            fromAssets: Boolean = false,
        ): PythonSpiderHost {
            val moduleName = com.example.mediahub.core.dynamic.PythonEntryResolver.moduleOf(scriptRef)
            com.example.mediahub.core.dynamic.PythonEntryResolver.validateModule(moduleName)?.let {
                throw IllegalArgumentException(it)
            }
            return PythonSpiderHost(
                context = context.applicationContext,
                moduleName = moduleName,
                ext = ext,
                log = log,
                limits = limits,
                assetScript = if (fromAssets) scriptRef else "",
            ).start()
        }
    }
}
