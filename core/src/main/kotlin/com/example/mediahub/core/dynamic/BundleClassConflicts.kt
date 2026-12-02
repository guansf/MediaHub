package com.example.mediahub.core.dynamic

/**
 * 一个 zip bundle 里的 jar 及其类名集合。
 *
 * 类名来源因 jar 形态而异：源码 jar 走 [JarClassIndex.classNames]（扫 .class 条目），
 * dex jar 走平台层 DexFile 枚举。这里只关心「哪个 jar 定义了哪些类」，不关心怎么读出来的。
 */
data class BundleJarClasses(val name: String, val classes: List<String>)

/** 冲突类型。前两种致命，必须拒绝；第三种是 bundle 常态，可共享 loader 解决。 */
enum class BundleClassConflictKind {
    /** jar 里夹带了宿主垫片类（catvod / gson / jsoup / okhttp3 / core），会形成两套 class。 */
    SHIM_LEAK,
    /** 多个 jar 都定义了同一个入口爬虫类，无法判断该加载哪一份。 */
    DUPLICATE_ENTRY,
    /** 多个 jar 定义了同一个非入口类（常见是共享基类 / 工具类）。 */
    DUPLICATE_SHARED,
}

data class BundleClassConflict(
    val kind: BundleClassConflictKind,
    val className: String,
    val jars: List<String>,
) {
    val fatal: Boolean get() = kind != BundleClassConflictKind.DUPLICATE_SHARED
}

data class BundleClassAnalysis(
    val conflicts: List<BundleClassConflict>,
) {
    val hasFatal: Boolean get() = conflicts.any { it.fatal }

    /** 致命冲突的可读说明，逐条点名类名与涉及的 jar。 */
    fun fatalMessage(): String = buildString {
        append("bundle 存在致命的同名类冲突：\n")
        for (c in conflicts.filter { it.fatal }) {
            val label = when (c.kind) {
                BundleClassConflictKind.SHIM_LEAK -> "宿主垫片被夹带"
                BundleClassConflictKind.DUPLICATE_ENTRY -> "入口类重复"
                else -> continue
            }
            append("  · [$label] ${c.className} 出现在 ${c.jars.joinToString(" / ")}\n")
        }
        append("宿主垫片只能由宿主提供，入口类在 bundle 内必须唯一。")
    }

    /** 非致命冲突的日志说明：共享 loader 会让先加载的那份胜出，需显式告知。 */
    fun sharedSummary(): String = conflicts
        .filter { it.kind == BundleClassConflictKind.DUPLICATE_SHARED }
        .joinToString("; ") { "${it.className}@${it.jars.joinToString(",")}" }
}

/**
 * bundle 内同名类检测。
 *
 * 为什么必须做：bundle 里多个 jar 若各建一个 DexClassLoader，跨 jar 的继承
 * （`Demo extends BaseSpider`，基类在另一个 jar）会 NoClassDefFoundError —— 父 loader
 * 看不到兄弟 dex。解法是整包共用一个 loader；但共享 loader 时同名类只会有一份生效，
 * 于是「两个 jar 都定义了入口类」会静默选错站点的爬虫，比报错更难查。
 *
 * 所以在建 loader 之前先枚举类名：
 * - 夹带宿主垫片 → 拒绝（两套 class，instanceof 与静态状态全分裂）
 * - 入口类重复 → 拒绝（无法判断用哪份）
 * - 其它同名类 → 允许，但共享 loader，并在日志里点名哪份胜出
 */
object BundleClassConflicts {

    /** 这些前缀的类一旦出现在爬虫 jar 里，就与宿主垫片形成两套 class。 */
    private val SHIM_PREFIXES = listOf(
        "com.github.catvod.crawler.",
        "com.github.catvod.net.",
        "com.google.gson.",
        "org.jsoup.",
        "okhttp3.",
        "com.example.mediahub.core.",
        "com.example.mediahub.shim.",
    )

    /**
     * 分析一组 jar 的类名，返回所有冲突。
     *
     * @param cspKey 当前的 csp_ 站点名（如 `Demo`），用于判断重复类是不是入口候选。
     *               入口判定用「类名等于 key、以 key 结尾、或以 key 开头」三种常见写法。
     */
    @JvmStatic
    fun analyze(jars: List<BundleJarClasses>, cspKey: String = ""): BundleClassAnalysis {
        val byClass = LinkedHashMap<String, MutableList<String>>()
        for (jar in jars) {
            for (raw in jar.classes) {
                val name = raw.trim().replace('/', '.')
                if (name.isEmpty()) continue
                byClass.getOrPut(name) { ArrayList() }.let { if (jar.name !in it) it += jar.name }
            }
        }

        val conflicts = ArrayList<BundleClassConflict>()
        for ((className, owners) in byClass) {
            if (isShim(className)) {
                // 夹带垫片：哪怕只在一个 jar 里也算致命，因为宿主已有同一份
                conflicts += BundleClassConflict(BundleClassConflictKind.SHIM_LEAK, className, owners)
                continue
            }
            if (owners.size > 1) {
                val kind = if (isEntryCandidate(className, cspKey)) {
                    BundleClassConflictKind.DUPLICATE_ENTRY
                } else {
                    BundleClassConflictKind.DUPLICATE_SHARED
                }
                conflicts += BundleClassConflict(kind, className, owners)
            }
        }
        return BundleClassAnalysis(conflicts)
    }

    private fun isShim(className: String): Boolean =
        SHIM_PREFIXES.any { className.startsWith(it, ignoreCase = true) }

    /** 入口候选判定与 CspResolver.candidates 的命名约定保持一致。 */
    private fun isEntryCandidate(className: String, key: String): Boolean {
        if (key.isBlank()) return false
        val simple = className.substringAfterLast('.')
        return simple.equals(key, ignoreCase = true) ||
            simple.equals(key + "Spider", ignoreCase = true) ||
            simple.startsWith(key, ignoreCase = true) && simple.endsWith("Spider", ignoreCase = true)
    }

    /**
     * 是否存在跨 jar 继承所需的「共享类」。
     *
     * 只要 bundle 里有类出现在多个 jar，就应当整包共用一个 loader，
     * 否则兄弟 jar 里的基类对彼此不可见。
     */
    @JvmStatic
    fun needsSharedLoader(analysis: BundleClassAnalysis): Boolean =
        analysis.conflicts.any { it.kind == BundleClassConflictKind.DUPLICATE_SHARED }
}
