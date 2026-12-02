package com.example.mediahub.core.dynamic

/**
 * `csp_Xxx` 的类名推导。
 *
 * TVBox 配置里站点只写 `"api": "csp_AppYs"`，爬虫类名并不写在配置里。真实生态靠约定：
 * `api` 里 `csp_` 后面那一段就是类名，落到默认包 `com.github.catvod.spider` 下 ——
 * 即 `csp_AppYs` → `com.github.catvod.spider.AppYs`。这个约定是**名字级的**，
 * 所以只要 api 名与 jar 里的类名对得上，jar 换版本、换来源都不影响。
 *
 * 但真实配置里这个约定经常被写歪（带 Spider 后缀、类放在自己的包里、大小写不一致），
 * 所以这里做三档：
 *
 * 1. **约定候选**（[candidates]）：按 TVBox 默认规则生成有序候选，
 *    有 jar 类名索引时按序命中即止；
 * 2. **索引定位**（[locate]）：候选里第一个真实存在于 jar 的类；
 * 3. **宽松定位**（[locateLenient]）：包名不同但简单类名对得上，**只在唯一时接受**，
 *    多个同名类宁可失败也不猜 —— 猜错了会加载到另一个站点的爬虫，表现是「能出内容但全是错的」，
 *    比直接报错难查得多。
 *
 * dex 形态的 jar 扫不出类名（里面只有 classes.dex），此时 [locate] 返回 null，
 * 由宿主在加载时按候选逐个 `loadClass` 试用 —— 这也是真实 TVBox 的做法。
 */
object CspResolver {

    /** TVBox 生态爬虫的默认包。 */
    const val SPIDER_PACKAGE = "com.github.catvod.spider"

    /** `csp_` 前缀。 */
    const val PREFIX = "csp_"

    /** `csp_AppYs` → `AppYs`；不是 csp 入口返回 null。 */
    fun keyOf(api: String): String? {
        val t = api.trim()
        if (!t.startsWith(PREFIX, ignoreCase = true)) return null
        return t.substring(PREFIX.length).trim().ifEmpty { null }
    }

    /**
     * 有序候选类名。
     *
     * 顺序即优先级：先 TVBox 默认包下的原名（绝大多数 jar 就是这样），
     * 再带 `Spider` 后缀，再裸类名（爬虫没写包或写在默认包），最后是另一套历史包名。
     * key 本身带点（`csp_com.foo.Bar`）时视为已给全限定名，只试它自己。
     */
    fun candidates(key: String): List<String> {
        val bare = key.trim().removePrefix(PREFIX).trim()
        if (bare.isEmpty()) return emptyList()
        if (bare.contains('.')) return listOf(bare)

        val out = LinkedHashSet<String>()
        // 大小写两种写法都试：配置里 `csp_appyS`、`csp_AppYs` 都见过
        val variants = listOf(bare, bare.replaceFirstChar { it.uppercaseChar() })
        for (v in variants) {
            out += "$SPIDER_PACKAGE.$v"
            out += "$SPIDER_PACKAGE.${v}Spider"
        }
        for (v in variants) {
            out += v
            out += "${v}Spider"
        }
        out += "com.github.catvod.crawler.$bare"
        return out.toList()
    }

    /**
     * 按候选顺序在已知类名集合里定位。返回命中的全限定名，未命中返回 null。
     * 类名集合为空（dex jar）时同样返回 null —— 这种情况必须由调用方转试加载。
     */
    fun locate(key: String, classNames: Collection<String>): String? {
        if (classNames.isEmpty()) return null
        val present = classNames.toHashSet()
        return candidates(key).firstOrNull { it in present }
    }

    /**
     * 宽松定位：包名对不上，但简单类名等于 key（或 key+Spider），且**全表唯一**。
     * 唯一性不满足就返回 null，交给调用方报错，不猜。
     */
    fun locateLenient(key: String, classNames: Collection<String>): String? {
        if (classNames.isEmpty()) return null
        val bare = key.trim().removePrefix(PREFIX).trim()
        if (bare.isEmpty()) return null
        val wanted = setOf(bare.lowercase(), "${bare.lowercase()}spider")
        val hits = classNames.filter { it.substringAfterLast('.').lowercase() in wanted }
        return hits.singleOrNull()
    }

    /** 推导失败时的说明：候选是什么、jar 里有什么，都写清楚，否则用户只知道「失败了」。 */
    fun failureMessage(key: String, classNames: Collection<String>, jarName: String): String {
        val cand = candidates(key).take(4).joinToString("、")
        return if (classNames.isEmpty()) {
            "在 $jarName 里找不到 csp_$key 对应的爬虫类（jar 内是 dex，无法枚举类名）。" +
                "已依次尝试：$cand。请核对配置里的 api 名字与 jar 版本是否匹配。"
        } else {
            val have = JarClassIndex.spiderClasses(classNames)
            "在 $jarName 里找不到 csp_$key 对应的爬虫类。已依次尝试：$cand。" +
                "该 jar 内的爬虫类有：${have.joinToString("、").ifEmpty { "（无 spider 包下的类）" }}"
        }
    }
}
