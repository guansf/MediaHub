package com.example.mediahub

import android.content.Context
import com.example.mediahub.core.dynamic.BundleJarClasses
import com.example.mediahub.core.dynamic.DynamicSpiderAbi
import com.example.mediahub.core.dynamic.JarClassIndex
import com.example.mediahub.core.dynamic.JarIntegrity
import com.example.mediahub.core.shim.ShimRegistry
import com.github.catvod.crawler.Spider as CatVodSpider
import dalvik.system.DexClassLoader
import dalvik.system.DexFile
import dalvik.system.PathClassLoader
import java.io.File

/**
 * JAR 爬虫宿主：把 jar 落到私有目录，用 DexClassLoader 加载并实例化。
 *
 * 要点：
 * - jar 里的类**不在** APK 编译期类路径里，只能在运行时通过这个 loader 看到，
 *   所以「能跑通」就等价于「动态加载链路真的通了」。
 * - 父 classloader 传 `context.classLoader`：jar 里的类需要能解析到宿主提供的契约
 *   （DynamicSpiderAbi / SpiderNetBridge，以及 catvod 垫片的 Spider / SpiderReq / OkHttp），
 *   这些都由宿主提供，jar 自己不打包。
 * - 用文件内容哈希做缓存目录名，jar 换版本时不会命中旧的 oat 缓存。
 *
 * 第十三轮加了「按候选类名试加载」：真实 TVBox 爬虫 jar 里是 `classes.dex`，
 * 没法像源码 jar 那样枚举类名算出入口类，只能按约定候选逐个 `loadClass` 试。
 * 试的规则和推导规则写在 core 的 [com.example.mediahub.core.dynamic.CspResolver] 里，
 * 这里只负责「试 + 验证契约 + 报告每个候选为什么不行」。
 */
class JarSpiderHost private constructor(
    private val abi: DynamicSpiderAbi,
    val jarFile: File,
    val className: String,
    /** true 表示这个 jar 走的是 catvod 契约（由垫片 + 适配器接进来）。 */
    val catVod: Boolean = false,
    /** 候选列表里排第几（0 表示第一个候选就命中）。1 以上说明是靠推导兜底命中的。 */
    val candidateIndex: Int = 0,
) : DynamicSpiderAbi, AutoCloseable {

    override fun init(ext: String) = abi.init(ext)

    override fun home(): String = abi.home()

    override fun category(tid: String, page: Int): String = abi.category(tid, page)

    override fun detail(id: String): String = abi.detail(id)

    override fun search(keyword: String): String = abi.search(keyword)

    override fun player(flag: String, url: String): String = abi.player(flag, url)

    override fun supportsVideo(): Boolean = abi.supportsVideo()

    override fun close() {
        runCatching { (abi as? AutoCloseable)?.close() }
    }

    companion object {
        private const val TAG = "MediaHub"

        /** 进程级只装一次。装两次会把上一个处理器链断掉，异常就丢了。 */
        @Volatile
        private var jarThreadGuardInstalled = false

        /** 宿主垫片提供的基类全限定名，用来在父类链上定位真正的 shim。 */
        private const val CATVOD_SPIDER_FQCN = "com.github.catvod.crawler.Spider"

        /**
         * 从 assets / 本地文件加载，类名必须已知。
         *
         * @param jarRef `assets://spiders/demo_spider.jar` / `file:///data/.../x.jar` / 绝对路径
         */
        fun open(
            context: Context,
            jarRef: String,
            className: String,
            log: (String) -> Unit = {},
            vipFlags: List<String> = emptyList(),
        ): JarSpiderHost {
            require(className.isNotBlank()) { "jar 爬虫缺少类名" }
            val (bytes, name) = readBytes(context, jarRef)
            return openBytes(context, bytes, name, className, log, vipFlags)
        }

        /** 已经在内存里的 jar 字节（远程下发场景），类名必须已知。 */
        fun openBytes(
            context: Context,
            bytes: ByteArray,
            jarName: String,
            className: String,
            log: (String) -> Unit = {},
            vipFlags: List<String> = emptyList(),
        ): JarSpiderHost {
            require(className.isNotBlank()) { "jar 爬虫缺少类名" }
            installJarThreadGuard(log)
            val (jarFile, loader) = install(context, bytes, jarName, log)
            return instantiate(context, loader, jarFile, className, log, vipFlags, candidateIndex = 0)
        }

        /**
         * 挡住「外部 jar 的后台线程把宿主进程带走」。
         *
         * 真实案例：`csp_T4Guard`（光影┃不卡）播放时会在自己的 `Thread` 里调
         * `DexNative.danmuStart()` —— 而它自己那份 DexNative 并没有这个方法（壳与 payload 的类
         * 重名冲突），于是抛 `NoSuchMethodError`。异常发生在 jar 建的线程里，没有任何调用方接得住，
         * Android 默认行为是杀掉整个进程：用户看到的是「点播放就闪退」，实际只是弹幕功能没实现。
         *
         * 所以这里只吞一类东西，别的照旧交给系统：
         * - 必须是后台线程（main 上的异常一定保留，那是我们自己的 bug）
         * - 必须是链接期错误（NoSuchMethodError / NoClassDefFoundError 等），业务异常不吞
         * - 栈里必须有 jar 的类（com.github.catvod.*），屏蔽范围只限外部代码
         *
         * 满足条件的记一条日志后丢弃：弹幕没了，但片能播。不满足的走原处理器，保持崩溃可见。
         */
        private fun installJarThreadGuard(log: (String) -> Unit) {
            if (jarThreadGuardInstalled) return
            jarThreadGuardInstalled = true
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                val isMain = thread.name == "main" || android.os.Looper.getMainLooper().thread === thread
                val linkage = error is LinkageError
                val fromJar = error.stackTrace.any { it.className.startsWith("com.github.catvod.") }
                if (!isMain && linkage && fromJar) {
                    log(
                        "jar thread crashed (ignored): ${error.javaClass.simpleName} ${error.message} " +
                            "thread=${thread.name}",
                    )
                } else {
                    previous?.uncaughtException(thread, error)
                }
            }
        }

        /**
         * csp_ 路径：类名不确定，按候选顺序逐个试。
         *
         * 为什么必须试：真实 jar 里是 dex，扫不出类名（见 core 的 JarClassIndex 说明）。
         * 为什么不能只试第一个：`csp_AppYs` 在某些 jar 里叫 `AppYsSpider`，甚至在作者自己的包里。
         * 试的顺序就是推导优先级，第一个「类能加载且契约对得上」的胜出。
         *
         * 全部失败时把每个候选的失败原因原样带出来 —— 这种场景用户只看到「片单为空」，
         * 日志是唯一能定位「jar 里没有这个类」还是「jar 把基类也打包了」的证据。
         */
        fun openCandidates(
            context: Context,
            bytes: ByteArray,
            jarName: String,
            candidates: List<String>,
            log: (String) -> Unit = {},
            vipFlags: List<String> = emptyList(),
        ): JarSpiderHost {
            require(candidates.isNotEmpty()) { "csp 爬虫缺少候选类名" }
            val (jarFile, loader) = install(context, bytes, jarName, log)
            log("csp candidates (${candidates.size}): ${candidates.joinToString(", ")}")

            val failures = ArrayList<String>()
            candidates.forEachIndexed { index, className ->
                val cls = try {
                    loader.loadClass(className)
                } catch (e: Throwable) {
                    failures += "$className 未找到（${e::class.simpleName}）"
                    log("csp probe ${index + 1}/${candidates.size} miss: $className")
                    return@forEachIndexed
                }
                val native = DynamicSpiderAbi::class.java.isAssignableFrom(cls)
                val catVod = CatVodSpider::class.java.isAssignableFrom(cls)
                if (!native && !catVod) {
                    failures += "$className 存在但契约不符（父类=${cls.superclass?.name}）"
                    log("csp probe ${index + 1}/${candidates.size} contract mismatch: $className")
                    return@forEachIndexed
                }
                log("csp probe ${index + 1}/${candidates.size} hit: $className")
                return instantiate(context, loader, jarFile, className, log, vipFlags, index)
            }

            throw IllegalStateException(
                "在 ${jarFile.name} 里找不到可用的 csp 爬虫类，已试候选：\n" +
                    failures.joinToString("\n") { "  · $it" },
            )
        }

        /**
         * 列出一个 jar 里定义的类名。
         *
         * 源码 jar（.class 条目）用 core 的索引；dex jar 必须用 [DexFile] 实读 ——
         * JarClassIndex 对 dex jar 返回空表（这是客观限制，见其文档）。
         * 类名是 bundle 同名冲突检测的输入，读不出来就无从判断"两个 jar 是否撞类"。
         */
        @JvmStatic
        fun classNamesOf(context: Context, bytes: ByteArray, name: String): List<String> {
            val indexed = runCatching { JarClassIndex.classNames(bytes) }.getOrDefault(emptyList())
            if (indexed.isNotEmpty()) return indexed
            // dex jar：落临时文件后用 DexFile 枚举
            val temp = File(context.codeCacheDir, "scan-${JarIntegrity.md5Hex(bytes).take(12)}-${name.replace('/', '_')}")
            return try {
                temp.writeBytes(bytes)
                val dex = DexFile(temp.absolutePath)
                try {
                    val out = ArrayList<String>()
                    val entries = dex.entries()
                    while (entries.hasMoreElements()) out += entries.nextElement()
                    out.sorted()
                } finally {
                    runCatching { dex.close() }
                }
            } catch (e: Exception) {
                emptyList()
            } finally {
                runCatching { temp.delete() }
            }
        }

        /**
         * bundle 多 jar 共享一个 DexClassLoader。
         *
         * 为什么要共享：多个 jar 若各建 loader，兄弟 jar 里的类彼此不可见，
         * `Demo extends BaseSpider`（基类在另一个 jar）会 NoClassDefFoundError。
         * DexClassLoader 的第一个参数支持用路径分隔符传多个 jar，dex 会被合并进同一个 loader。
         *
         * 冲突检测由调用方（AppState）在建 loader 之前用 core 的 BundleClassConflicts 完成；
         * 这里只负责"已确认安全后如何加载"。
         */
        fun openBundleCandidates(
            context: Context,
            jars: List<Pair<String, ByteArray>>,
            candidates: List<String>,
            log: (String) -> Unit = {},
            vipFlags: List<String> = emptyList(),
        ): JarSpiderHost {
            require(jars.isNotEmpty()) { "bundle 里没有可加载的 jar" }
            require(candidates.isNotEmpty()) { "bundle 缺少候选类名" }
            val dexDir = File(context.codeCacheDir, "spider-dex/bundle-${System.currentTimeMillis()}").apply { mkdirs() }
            val paths = ArrayList<String>()
            for ((name, bytes) in jars) {
                val hash = JarIntegrity.md5Hex(bytes).take(8)
                val base = name.substringAfterLast('/').removeSuffix(".jar").ifBlank { "spider" }
                val jarFile = File(dexDir, "$base-$hash.jar")
                jarFile.writeBytes(bytes)
                paths += jarFile.absolutePath
                log("bundle jar extracted: ${jarFile.name} ${bytes.size}B")
            }
            for ((_, jarBytes) in jars) extractNativeLibs(jarBytes, dexDir, log)
            val loader = DexClassLoader(
                paths.joinToString(java.io.File.pathSeparator),
                dexDir.absolutePath,
                dexDir.absolutePath,
                context.classLoader,
            )
            log("bundle shared loader: ${paths.size} jar(s), candidates=${candidates.size}")

            val failures = ArrayList<String>()
            candidates.forEachIndexed { index, className ->
                val cls = try {
                    loader.loadClass(className)
                } catch (e: Throwable) {
                    failures += "$className 未找到（${e::class.simpleName}）"
                    log("bundle probe ${index + 1}/${candidates.size} miss: $className")
                    return@forEachIndexed
                }
                val native = DynamicSpiderAbi::class.java.isAssignableFrom(cls)
                val catVod = CatVodSpider::class.java.isAssignableFrom(cls)
                if (!native && !catVod) {
                    failures += "$className 存在但契约不符（父类=${cls.superclass?.name}）"
                    log("bundle probe ${index + 1}/${candidates.size} contract mismatch: $className")
                    return@forEachIndexed
                }
                log("bundle probe ${index + 1}/${candidates.size} hit: $className")
                // 共享 loader 下 jarFile 只是最后一个 jar，标注清楚避免误导
                val marker = File(paths.first())
                return instantiate(context, loader, marker, className, log, vipFlags, index)
            }
            throw IllegalStateException(
                "bundle 里找不到可用的爬虫类，已试候选：\n" + failures.joinToString("\n") { "  · $it" },
            )
        }

        private fun readBytes(context: Context, jarRef: String): Pair<ByteArray, String> {
            val ref = jarRef.trim()
            if (ref.startsWith("assets://")) {
                val assetPath = ref.removePrefix("assets://").trimStart('/')
                val bytes = context.assets.open(assetPath).use { it.readBytes() }
                return bytes to assetPath.substringAfterLast('/')
            }
            val path = ref.removePrefix("file://")
            val f = File(path)
            require(f.isFile) { "jar 文件不存在：$path" }
            return f.readBytes() to f.name
        }

        /** 落盘 + 建 loader。缓存目录用内容哈希命名，jar 换版本不会命中旧 oat。 */
        private fun install(
            context: Context,
            bytes: ByteArray,
            jarName: String,
            log: (String) -> Unit,
        ): Pair<File, DexClassLoader> {
            val hash = JarIntegrity.md5Hex(bytes).take(8)
            val baseName = jarName.substringAfterLast('/').removeSuffix(".jar").ifBlank { "spider" }
            val jarDir = File(context.codeCacheDir, "spider-jars").apply { mkdirs() }
            val jarFile = File(jarDir, "$baseName-$hash.jar")
            if (!jarFile.exists() || jarFile.length() != bytes.size.toLong()) {
                jarFile.writeBytes(bytes)
            }
            val dexDir = File(context.codeCacheDir, "spider-dex/$baseName-$hash").apply { mkdirs() }
            log("jar extracted: ${jarFile.name} ${jarFile.length()}B md5=${hash}…")
            // 加固 jar（如饭太硬那类）把 native 壳放在 assets/*.so 里，类的 <clinit> 会
            // System.loadLibrary 找它。不把 so 解出来并放进 librarySearchPath，壳加载失败，
            // 表现就是「dex 里明明有这个类，DexClassLoader 却说找不到」。
            extractNativeLibs(bytes, dexDir, log)
            val loader = DexClassLoader(
                jarFile.absolutePath,
                dexDir.absolutePath,
                dexDir.absolutePath,
                context.classLoader,
            )
            return jarFile to loader
        }

        /**
         * 把 jar 内的 `.so` 解到 [outDir]。
         *
         * 同时写原名与 `lib` 前缀两份：`System.loadLibrary("ftyguard_v8")` 找的是
         * `libftyguard_v8.so`，而 `System.load(path)` 用的是 jar 里的原名，
         * 两种写法在不同壳里都见过，多写一份的成本远低于猜错后重新打包。
         */
        private fun extractNativeLibs(jarBytes: ByteArray, outDir: File, log: (String) -> Unit) {
            runCatching {
                java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(jarBytes)).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        if (entry.isDirectory || !entry.name.endsWith(".so", ignoreCase = true)) continue
                        val bytes = zip.readBytes()
                        val raw = entry.name.substringAfterLast('/')
                        val targets = if (raw.startsWith("lib")) listOf(raw) else listOf(raw, "lib$raw")
                        for (name in targets) {
                            val f = File(outDir, name)
                            if (f.exists() && f.length() > 0L) continue
                            f.writeBytes(bytes)
                            log("native extracted: ${f.name} ${bytes.size}B")
                        }
                    }
                }
            }.onFailure { log("native extract failed: ${it.message}") }
        }

        /** 加壳 jar 的初始化入口类。有它才说明这个 jar 走的是「壳 + 加密 dex」那套。 */
        private const val GUARD_INIT_FQCN = "com.github.catvod.spider.Init"

        /**
         * 给加壳 jar 补上它要求的初始化步骤，并直接取出真实的爬虫实例。
         *
         * 为什么必须补：这类 jar 的 classes.dex 只是壳 —— 几十个 `csp_*` 站点的真实代码
         * 加密在 jar 的 assets 里那个 guard 文件中。壳里的 `XxxGuard` 构造器只做一件事：
         * `this.delegate = Init.getSpider(getClass().getName())`，而 `Init.getSpider` 取的是
         * `Init.loader()` —— 那个 DexClassLoader 由 native 方法 `DexNative.getLoader(context)`
         * 解密出来后才有值。不先调 `Init.init(context)`，`loader()` 就是 null。
         *
         * 顺序也不能反：`DexNative.<clinit>` 里要用 `Init.context()` 取 cacheDir，
         * 而那个字段正是 `Init.init` 第一件事赋的值。
         *
         * 为什么直接拿实例、不走 `newInstance()`：真实类在壳解出来的**另一个** DexClassLoader 里，
         * 壳 loader 的 `loadClass("…DouDouGuard")` 只能看到那个没接委托的壳类（实测直接
         * ClassNotFoundException）。catvod 生态的入口就是 `Init.getSpider(全限类名)`。
         *
         * 所有解压/解密/load 都由 jar 自己做（从自己的 assets 读 .so、自己 System.load），
         * 宿主只负责给一个 Application。失败一律返回 null，退回普通加载路径，不影响宿主。
         */
        private fun guardSpider(
            context: Context,
            loader: DexClassLoader,
            jarFile: File,
            className: String,
            log: (String) -> Unit,
        ): CatVodSpider? {
            val initCls = try {
                loader.loadClass(GUARD_INIT_FQCN)
            } catch (e: Throwable) {
                // 绝大多数 jar 没这个类，属于正常情况，不打日志免得正常流程也变吵
                return null
            }
            if (!guardInitOnce(context, initCls, jarFile, log)) return null

            // 壳解出真 dex 后建的那个 loader，parent 链上看不到宿主垫片
            // （实测 getSpider 抛 "Failed resolution of ...crawler/Spider"）。
            // 先把它挂到我们的 loader 下面：我们这条链终点是 PathClassLoader，垫片一定可见。
            val realLoader = runCatching {
                initCls.getMethod("loader").invoke(null)
            }.getOrNull()
            if (realLoader is ClassLoader) reparent(realLoader, loader, log)

            // 配置里可能给全限名、也可能给简单名，两种都试（壳内部用的是 getClass().getName()）
            val names = listOf(
                className,
                "com.github.catvod.spider." + className.substringAfterLast('.'),
            ).distinct()
            for (name in names) {
                val spider = try {
                    initCls.getMethod("getSpider", String::class.java).invoke(null, name)
                } catch (e: java.lang.reflect.InvocationTargetException) {
                    val cause = e.cause ?: e
                    log("guard getSpider($name) failed: ${cause.javaClass.simpleName} ${cause.message}")
                    null
                } catch (e: Throwable) {
                    log("guard getSpider($name) failed: ${e.javaClass.simpleName} ${e.message}")
                    null
                } as? CatVodSpider
                if (spider != null) {
                    log(
                        "guard spider: $name -> ${spider.javaClass.name} " +
                            "loader=${spider.javaClass.classLoader?.javaClass?.simpleName}",
                    )
                    return spider
                }
            }

            // 壳自己的 loader 解析不到宿主垫片（实测：Failed resolution of ...crawler/Spider），
            // 那就把它解出来的 dex 路径摸出来，挂到我们自己的 loader 下面 —— 我们的 parent 是
            // jar loader，链路终点是 PathClassLoader，垫片一定可见。
            return bridgedGuardSpider(context, initCls, loader, jarFile, names, log)
        }

        /**
         * 把壳 loader 的 parent 换成我们的 loader。
         *
         * 壳的 native 侧用了一个 parent 隔离得很干净的 DexClassLoader —— 干净到连
         * `com.github.catvod.crawler.Spider`（宿主垫片）都解析不到，于是真实类一加载
         * 就 NoClassDefFoundError。Android 的 `ClassLoader.parent` 只是个普通字段，
         * 反射改掉即可；改完这条链是 壳loader -> jarLoader -> PathClassLoader，垫片可见。
         */
        private fun reparent(loader: ClassLoader, newParent: ClassLoader, log: (String) -> Unit) {
            val old = runCatching { loader.parent }.getOrNull()
            if (old === newParent) return
            runCatching {
                val f = ClassLoader::class.java.getDeclaredField("parent")
                f.isAccessible = true
                f.set(loader, newParent)
            }.onFailure {
                log("guard reparent failed: ${it.javaClass.simpleName} ${it.message}")
                return
            }
            val now = runCatching { loader.parent }.getOrNull()
            log(
                "guard reparent: ${old?.javaClass?.simpleName ?: "null"} -> " +
                    "${now?.javaClass?.simpleName ?: "null"} (${if (now === newParent) "ok" else "未生效"})",
            )
        }

        /**
         * 用宿主自建的 loader 桥接壳解出的 dex。
         *
         * 为什么需要：`DexNative.getLoader` 建的那个 DexClassLoader 只认自己的 dex，
         * 解析真实类的父类 `com.github.catvod.crawler.Spider`（宿主垫片）时直接
         * NoClassDefFoundError。我们无法改 native 的 parent，但可以从它身上把
         * dex 路径反射出来，用「自己的 parent + 它的 dex」重建一个。
         */
        private fun bridgedGuardSpider(
            context: Context,
            initCls: Class<*>,
            jarLoader: DexClassLoader,
            jarFile: File,
            names: List<String>,
            log: (String) -> Unit,
        ): CatVodSpider? {
            val realLoader = runCatching {
                initCls.getMethod("loader").invoke(null)
            }.getOrNull() ?: return null
            val dexPaths = dexPathsOf(realLoader)
            log("guard bridge: parent=${realLoader.javaClass.simpleName} dex=${dexPaths.size} -> ${dexPaths.joinToString { File(it).name }}")
            if (dexPaths.isEmpty()) return null

            val optDir = File(context.codeCacheDir, "guard-opt/${jarFile.name}").apply { mkdirs() }
            val bridge = try {
                DexClassLoader(
                    dexPaths.joinToString(File.pathSeparator),
                    optDir.absolutePath,
                    null,
                    // 关键：parent 用 jar loader，而不是壳那个 parent 链断掉的 loader
                    jarLoader,
                )
            } catch (e: Throwable) {
                log("guard bridge failed: ${e.javaClass.simpleName} ${e.message}")
                return null
            }

            for (name in names) {
                val cls = try {
                    bridge.loadClass(name)
                } catch (e: Throwable) {
                    log("guard bridge loadClass($name): ${e.javaClass.simpleName} ${e.message}")
                    continue
                }
                val inst = try {
                    cls.getDeclaredConstructor().newInstance()
                } catch (e: java.lang.reflect.InvocationTargetException) {
                    val cause = e.cause ?: e
                    log("guard bridge newInstance($name): ${cause.javaClass.simpleName} ${cause.message}")
                    continue
                } catch (e: Throwable) {
                    log("guard bridge newInstance($name): ${e.javaClass.simpleName} ${e.message}")
                    continue
                } as? CatVodSpider
                if (inst != null) {
                    log("guard bridge ok: $name -> ${inst.javaClass.name}")
                    return inst
                }
            }
            return null
        }

        /** 从一个 BaseDexClassLoader 身上反射出它实际加载的 dex 文件路径。 */
        private fun dexPathsOf(loader: Any): List<String> {
            val out = ArrayList<String>()
            val pathList = runCatching {
                val f = Class.forName("dalvik.system.BaseDexClassLoader")
                    .getDeclaredField("pathList")
                f.isAccessible = true
                f.get(loader)
            }.getOrNull() ?: return out
            val elements = runCatching {
                val f = pathList.javaClass.getDeclaredField("dexElements")
                f.isAccessible = true
                f.get(pathList) as Array<*>
            }.getOrNull() ?: return out
            for (element in elements) {
                if (element == null) continue
                // API 26+ 的 Element 有 path(File)；更老的只有 dexFile
                val path = runCatching {
                    val f = element.javaClass.getDeclaredField("path")
                    f.isAccessible = true
                    f.get(element)
                }.getOrNull()
                if (path is File) {
                    out += path.absolutePath
                    continue
                }
                val dexFile = runCatching {
                    val f = element.javaClass.getDeclaredField("dexFile")
                    f.isAccessible = true
                    f.get(element)
                }.getOrNull()
                if (dexFile is dalvik.system.DexFile) out += dexFile.name
            }
            return out
        }

        /**
         * 初始化壳。
         *
         * 不做「已初始化就跳过」的去重：实测同一进程内第二次装配时，
         * `DexNative.getSpider` 会抛 UnsatisfiedLinkError（native 方法找不到实现），
         * 而重新走一遍 init 就恢复正常。壳的 init 只有几十毫秒，重复调用远比
         * 「第二次装配莫名失败、只能杀进程」可接受。
         */
        private fun guardInitOnce(
            context: Context,
            initCls: Class<*>,
            jarFile: File,
            log: (String) -> Unit,
        ): Boolean {
            // 壳里强转 (Application)，传 Activity 会 ClassCastException
            val app = context.applicationContext
            try {
                initCls.getMethod("init", Context::class.java).invoke(null, app)
                val realLoader = runCatching {
                    initCls.getMethod("loader").invoke(null)
                }.getOrNull()
                if (realLoader == null) {
                    log("guard init returned no loader (${jarFile.name})：壳没有解出真 dex")
                    return false
                }
                log("guard init ok: ${jarFile.name} loader=${realLoader.javaClass.simpleName}")
                return true
            } catch (e: java.lang.reflect.InvocationTargetException) {
                val cause = e.cause ?: e
                log("guard init failed: ${cause.javaClass.simpleName} ${cause.message}（${jarFile.name}）")
                return false
            } catch (e: Throwable) {
                log("guard init failed: ${e.javaClass.simpleName} ${e.message}（${jarFile.name}）")
                return false
            }
        }

        private fun instantiate(
            context: Context,
            loader: DexClassLoader,
            jarFile: File,
            className: String,
            log: (String) -> Unit,
            vipFlags: List<String>,
            candidateIndex: Int,
        ): JarSpiderHost {
            // 加壳 jar：真实类在壳解出来的另一个 loader 里，只能走 Init.getSpider 取。
            // 拿不到就退回普通加载（非加壳 jar 会走到这里，行为不变）。
            val guarded = guardSpider(context, loader, jarFile, className, log)
            if (guarded != null) {
                requireHostShim(guarded.javaClass, log)
                val adapter = CatVodSpiderAdapter(
                    spider = guarded,
                    context = context,
                    vipFlags = vipFlags,
                    log = log,
                )
                log("jar spider instantiated (guarded catvod): ${guarded.javaClass.name}")
                return JarSpiderHost(adapter, jarFile, className, catVod = true, candidateIndex = candidateIndex)
            }

            val cls = try {
                loader.loadClass(className)
            } catch (e: Throwable) {
                // 缺的是第三方类时，光给一串 JVM 名字等于没说。把它翻译成「谁的垫片没装」。
                val hint = if (e is NoClassDefFoundError) {
                    ShimRegistry.describeMissing(e.message ?: "")
                } else null
                throw IllegalStateException(
                    "jar 里找不到类 $className（已加载 ${jarFile.name}）：${e::class.simpleName} ${e.message}" +
                        (hint?.let { "\n$it" } ?: ""),
                    e,
                )
            }

            val interfaces = cls.interfaces.joinToString(",") { it.name }.ifEmpty { "（无）" }
            val superClass = cls.superclass?.name ?: "（无）"
            log("jar class loaded: ${cls.name} super=$superClass interfaces=[$interfaces] loader=${cls.classLoader?.javaClass?.simpleName}")

            // 两条契约都认：
            // - DynamicSpiderAbi：本工程原生 ABI（jar 由我们编译）
            // - com.github.catvod.crawler.Spider：TVBox 生态契约，由宿主垫片提供基类，适配器转成 ABI
            val native = DynamicSpiderAbi::class.java.isAssignableFrom(cls)
            val catVod = CatVodSpider::class.java.isAssignableFrom(cls)
            if (!native && !catVod) {
                // 最需要说清楚的一种失败：jar 加载成功了，类也实例化了，但契约对不上。
                // 报错必须点名父类和接口，否则用户完全看不出到底缺什么。
                throw IllegalStateException(
                    "类 ${cls.name} 既不实现 DynamicSpiderAbi，也不继承 com.github.catvod.crawler.Spider" +
                        "（父类=$superClass，接口=[$interfaces]）。" +
                        "这不是 TVBox 生态爬虫，或是打包时把爬虫类写错了。",
                )
            }

            val instance = try {
                cls.getDeclaredConstructor().newInstance()
            } catch (e: Throwable) {
                throw IllegalStateException("类 ${cls.name} 实例化失败：${e::class.simpleName} ${e.message}", e)
            }

            logShimOrigins(loader, log)

            if (native) {
                log("jar spider instantiated (native ABI): ${cls.name} jar=${jarFile.name}")
                return JarSpiderHost(instance as DynamicSpiderAbi, jarFile, className, candidateIndex = candidateIndex)
            }

            requireHostShim(cls, log)
            val adapter = CatVodSpiderAdapter(
                spider = instance as CatVodSpider,
                context = context,
                vipFlags = vipFlags,
                log = log,
            )
            return JarSpiderHost(adapter, jarFile, className, catVod = true, candidateIndex = candidateIndex)
        }

        /**
         * 记录三套第三方类究竟由谁加载。
         *
         * DexClassLoader 是 parent-first 的，所以正常结果一定是 PathClassLoader
         * （宿主 APK 里的垫片）。这一行日志就是「jar 引用 gson/jsoup/okhttp3 时
         * 用的是宿主垫片」的直接证据 —— 光看爬虫出片单还证明不了这点。
         */
        private fun logShimOrigins(loader: DexClassLoader, log: (String) -> Unit) {
            for (fqcn in listOf("com.google.gson.Gson", "org.jsoup.Jsoup", "okhttp3.OkHttpClient")) {
                val cls = runCatching { loader.loadClass(fqcn) }.getOrNull() ?: continue
                val from = cls.classLoader?.javaClass?.simpleName ?: "bootstrap"
                log("third-party shim: $fqcn loaded by $from")
                if (from != "PathClassLoader") {
                    log("!! shim conflict: $fqcn 来自 $from，和宿主垫片形成两套 class")
                }
            }
        }

        /**
         * catvod 基类必须来自宿主 dex，不能是 jar 自带的一份副本（否则是两套 class，
         * instanceof 判定和静态状态都会分裂）。
         *
         * 判定依据是**父类链上**那个 `com.github.catvod.crawler.Spider` 的 classloader：
         * 宿主提供的是 PathClassLoader，jar 自己的是 DexClassLoader。
         * 必须沿链走到底，不能只看直接父类 —— 真实 jar 普遍有中间基类
         * （`AppYs -> BaseSpider -> Spider`），只看一层会把合法 jar 误判成夹带垫片。
         */
        private fun requireHostShim(cls: Class<*>, log: (String) -> Unit) {
            val chain = ArrayList<String>()
            var cursor: Class<*>? = cls
            var shim: Class<*>? = null
            while (cursor != null) {
                chain += cursor.name
                if (cursor.name == CATVOD_SPIDER_FQCN) {
                    shim = cursor
                    break
                }
                cursor = cursor.superclass
            }
            val shimLoader = shim?.classLoader
            log(
                "catvod shim chain: ${chain.joinToString(" -> ")} " +
                    "shimLoader=${shimLoader?.javaClass?.simpleName ?: "（无）"}",
            )
            if (shim == null) {
                throw IllegalStateException("类 ${cls.name} 的父类链上没有 $CATVOD_SPIDER_FQCN，契约识别异常")
            }
            if (shimLoader !is PathClassLoader) {
                throw IllegalStateException(
                    "类 ${cls.name} 的父类链上 $CATVOD_SPIDER_FQCN 由 ${shimLoader?.javaClass?.simpleName} 加载，" +
                        "不是宿主提供的那一份。这个 jar 把 catvod 基类一起打包了，" +
                        "会和宿主垫片形成两套类，必须从 jar 里剔除。",
                )
            }
            log("catvod shim engaged: ${cls.name} shim=${shim.name} shimLoader=PathClassLoader")
        }
    }
}
