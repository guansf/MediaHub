package com.example.mediahub.core.dynamic

/**
 * Python 爬虫入口的模块名解析。
 *
 * 与 JS / JAR 的区别：JS 和 JAR 都能把「脚本正文」直接交给引擎，Python 走的是
 * Chaquopy 的模块导入机制，宿主要给的是**模块名**而不是源码。所以配置层写的
 * `py_demo_py_spider` 必须先收敛成一个合法标识符再交给 Python，否则报错会发生在
 * `import` 阶段，堆栈里全是 CPython 内部帧，看不出是配置写错了。
 */
object PythonEntryResolver {

    /** 只允许 Python 标识符：字母/下划线开头，后接字母数字下划线。 */
    private val MODULE_PATTERN = Regex("^[A-Za-z_][A-Za-z0-9_]*$")

    /** 校验模块名，合法返回 null，非法返回给用户看的原因。 */
    fun validateModule(name: String): String? {
        val n = name.trim()
        return when {
            n.isEmpty() -> "Python 模块名为空"
            !MODULE_PATTERN.matches(n) ->
                "Python 模块名 `$n` 不合法：只能用字母、数字、下划线，且不能以数字开头" +
                    "（中文名、路径、带扩展名的写法都不行）"
            n in RESERVED -> "Python 模块名 `$n` 是关键字，请换一个名字"
            else -> null
        }
    }

    /**
     * 从 entry.ref 反推模块名。
     *
     * 支持的写法：
     * - `demo_py_spider.py`            → `demo_py_spider`
     * - `assets://spiders/foo.py`      → `foo`
     * - `file:///data/.../bar.py`      → `bar`
     *
     * 取最后一段并去掉扩展名：模块名只跟文件名有关，包层级交给 sys.path 处理。
     */
    fun moduleOf(ref: String): String {
        val cleaned = ref.trim()
            .removePrefix("assets://")
            .removePrefix("file://")
            .trimStart('/')
            .substringAfterLast('/')
            .removeSuffix(".py")
        return cleaned.trim()
    }

    private val RESERVED = setOf(
        "and", "as", "assert", "async", "await", "break", "class", "continue", "def", "del",
        "elif", "else", "except", "finally", "for", "from", "global", "if", "import", "in",
        "is", "lambda", "nonlocal", "not", "or", "pass", "raise", "return", "try", "while",
        "with", "yield", "None", "True", "False",
    )
}
