package com.example.mediahub.core.dynamic

/**
 * 脚本入口解析：从站点配置的 `api` 前缀判断这站该用哪种爬虫。
 *
 * 支持的形式（对齐 TVBox 配置里 `api` 字段的常见写法）：
 * - `js_spider.js` / `xxx.js` / `assets://spider.js` / `file:///...js` → JS 引擎
 * - `jar://path/to.jar#com.foo.Bar`                                  → JAR 引擎（显式类名）
 * - `py_xxx` / `xxx.py` / `assets://spiders/x.py`                    → Python 引擎（Chaquopy）
 * - `csp_Xxx`                                                        → TVBox 生态 JAR（走 [ScriptEntryResolver.resolveCsp]）
 *
 * `csp_Xxx` 单独走一个入口，因为它比别的形态多一步：**入口类名不在配置里**，
 * 要么按约定推导（`com.github.catvod.spider.<Xxx>`），要么用配置层
 * `spider` 字段下发的 jar 定位。所以它必须等 jar 到手、类名确定后才能给出 entry，
 * 不能在同一层把「认不出形态」和「jar 还没下载」混成一句「不支持」。
 */
enum class ScriptKind {
    JAR,
    JS,
    PY,
    ;

    val label: String get() = when (this) {
        JAR -> "JAR"
        JS -> "JS"
        PY -> "PY"
    }
}

data class ScriptEntry(
    val kind: ScriptKind,
    /** jar 路径 / js 路径或 URL，可能是 assets:// file:// 或 http(s):// */
    val ref: String,
    /** JAR 专用：要实例化的全限定类名 */
    val className: String = "",
    /** 站点 ext，原样传给脚本 init */
    val ext: String = "",
    /** 原始 api，出问题时用于排查 */
    val origin: String = "",
    /** csp_ 专用：`csp_` 后面那一段（推导入口类的依据），其它形态为空 */
    val cspKey: String = "",
    /** 脚本正文的 sha256 声明（`sha256:<hex>` 或裸 hex）。空表示不校验，assets 脚本属此类。 */
    val sha256: String = "",
    /**
     * 非对称签名信封（`keyid=<id>;<base64>`，老写法纯 base64 也认）。
     * 声明了就一定验，验不过直接拒绝执行；空表示该入口不带签名（内置演示脚本属此类）。
     */
    val signature: String = "",
    /** 按站配置的执行资源上限。默认沿用全局默认，App 可按站点风险收紧。 */
    val limits: ScriptLimits = ScriptLimits.DEFAULT,
)

sealed interface ScriptResolution {
    data class Ok(val entry: ScriptEntry) : ScriptResolution

    /** 认得出来是动态源，但本工程还不支持的形态。 */
    data class Unsupported(val origin: String, val why: String) : ScriptResolution
}

object ScriptEntryResolver {

    fun resolve(api: String, ext: String = ""): ScriptResolution {
        val trimmed = api.trim()
        if (trimmed.isEmpty()) return ScriptResolution.Unsupported(api, "api 为空")
        return when {
            trimmed.startsWith("jar://") -> parseJar(trimmed, ext)
            isJs(trimmed) -> ScriptResolution.Ok(
                ScriptEntry(
                    kind = ScriptKind.JS,
                    ref = stripJsPrefix(trimmed),
                    ext = ext,
                    origin = trimmed,
                )
            )
            // TVBox 生态的 jar 爬虫：入口类名不在配置里，必须先拿到 jar 才能定位。
            // 这里不能直接当「不支持」——否则用户看到的是「缺能力」，而实际上缺的是
            // 「配置里的 spider 字段」这一个输入。所以把下一步动作写进提示里。
            trimmed.startsWith("csp_") -> ScriptResolution.Unsupported(
                trimmed,
                "TVBox 生态 JAR（${trimmed}）：入口类名需按 jar 内容推导，" +
                    "请用配置里的 spider 字段下发 jar 后走 resolveCsp()；" +
                    "也可以用 jar://<路径>#<类名> 显式指定",
            )
            trimmed.startsWith("py_") -> parsePy(trimmed, ext)
            isPyFile(trimmed) -> ScriptResolution.Ok(
                ScriptEntry(
                    kind = ScriptKind.PY,
                    ref = stripScriptPrefix(trimmed),
                    ext = ext,
                    origin = trimmed,
                )
            )
            else -> ScriptResolution.Unsupported(trimmed, "不是动态爬虫入口，按普通 API 处理")
        }
    }

    /** 配置里这一条到底是不是动态源（不看是否支持）。 */
    fun isDynamic(api: String): Boolean {
        val t = api.trim()
        return t.startsWith("jar://") ||
            t.startsWith("csp_") ||
            t.startsWith("py_") ||
            isPyFile(t) ||
            isJs(t)
    }

    /**
     * `csp_Xxx` 的完整解析：jar 已拿到、类名索引已建立（可能为空）之后调用。
     *
     * @param classNames jar 里的类名表（dex 形态的 jar 扫不出类名，传空表即可）
     * @param resolvedClassName 已经确定的类名（宿主逐候选试加载命中后回填），传了就不再推导
     *
     * 两步走是有原因的：dex jar 无法从结构上枚举类名，只能靠 `loadClass` 试。
     * 试加载属于平台层（要 DexClassLoader），所以「试出来的结果」必须能回填到这里，
     * 由同一处逻辑生成 entry —— 否则「API 名 → entry」这条链路会被拆成两套各写一遍。
     */
    fun resolveCsp(
        api: String,
        jarRef: String,
        classNames: Collection<String> = emptyList(),
        ext: String = "",
        resolvedClassName: String = "",
    ): ScriptResolution {
        val key = CspResolver.keyOf(api)
            ?: return ScriptResolution.Unsupported(api, "不是 csp_ 入口（缺少 csp_ 前缀）")
        if (jarRef.isBlank()) {
            return ScriptResolution.Unsupported(api, "csp_$key 没有可用的 jar：配置缺少 spider 字段，或下发地址为空")
        }
        val className = resolvedClassName.ifBlank {
            CspResolver.locate(key, classNames)
                ?: CspResolver.locateLenient(key, classNames)
                ?: ""
        }
        if (className.isBlank()) {
            return ScriptResolution.Unsupported(
                api,
                CspResolver.failureMessage(key, classNames, jarRef.substringAfterLast('/').ifBlank { jarRef }),
            )
        }
        return ScriptResolution.Ok(
            ScriptEntry(
                kind = ScriptKind.JAR,
                ref = jarRef,
                className = className,
                ext = ext,
                origin = api,
                cspKey = key,
            ),
        )
    }

    private fun isJs(api: String): Boolean =
        api.startsWith("js_") ||
            api.endsWith(".js", ignoreCase = true) ||
            (api.startsWith("assets://") && api.contains(".js", ignoreCase = true))

    private fun stripJsPrefix(api: String): String =
        when {
            api.startsWith("js_") -> api.removePrefix("js_")
            else -> api
        }

    /** `.py` 结尾即认作 Python 爬虫，兼容 `assets://spiders/x.py` 这类写法。 */
    private fun isPyFile(api: String): Boolean = api.endsWith(".py", ignoreCase = true)

    private fun stripScriptPrefix(api: String): String =
        api.removePrefix("assets://").removePrefix("file://").trimStart('/')

    /**
     * `py_<模块名>` 形态。
     *
     * 模块名先校验再放行：Python 的 `import` 只认标识符，配置里写成 `py_demo-spider`
     * 或中文名时，如果不在这里拦，错误会以 `ModuleNotFoundError` 的形式出现在
     * CPython 内部堆栈里，用户根本看不出是配置写错。
     */
    private fun parsePy(api: String, ext: String): ScriptResolution {
        val body = api.removePrefix("py_").trim().removeSuffix(".py")
        if (body.isEmpty()) {
            return ScriptResolution.Unsupported(api, "py_ 后面缺少 Python 模块名，例：py_demo_py_spider")
        }
        PythonEntryResolver.validateModule(body)?.let {
            return ScriptResolution.Unsupported(api, it)
        }
        return ScriptResolution.Ok(
            ScriptEntry(
                kind = ScriptKind.PY,
                ref = "$body.py",
                ext = ext,
                origin = api,
            )
        )
    }

    /**
     * `jar://<ref>#<className>` 或 `jar://<ref>`（后者类名留空，由调用方按命名约定推导）。
     * 用 # 而不是 ? 分隔，避免与 http URL 的 query 混淆。
     */
    private fun parseJar(api: String, ext: String): ScriptResolution {
        val body = api.removePrefix("jar://")
        if (body.isBlank()) return ScriptResolution.Unsupported(api, "jar:// 后面缺少路径")
        val hash = body.indexOf('#')
        val ref: String
        val className: String
        if (hash >= 0) {
            ref = body.substring(0, hash)
            className = body.substring(hash + 1)
        } else {
            ref = body
            className = ""
        }
        if (ref.isBlank()) return ScriptResolution.Unsupported(api, "jar 路径为空")
        return ScriptResolution.Ok(
            ScriptEntry(
                kind = ScriptKind.JAR,
                ref = ref,
                className = className,
                ext = ext,
                origin = api,
            )
        )
    }
}
