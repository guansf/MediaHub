package com.example.mediahub.core.shim

/** 宿主为动态爬虫提供的第三方类清单。 */
data class ShimSpec(
    val packagePrefix: String,
    val label: String,
    val note: String,
)

/**
 * 垫片清单与缺类诊断。
 *
 * 真实爬虫 jar 里一个 `NoClassDefFoundError: com/google/gson/Gson` 对用户来说
 * 等于天书。这里把「哪些第三方类是宿主提供的、谁没提供」变成一句人话，
 * 让失败信息直接指出缺哪一层垫片，而不是只在日志里留一串 JVM 类名。
 */
object ShimRegistry {

    private val SPECS = listOf(
        ShimSpec("com.google.gson.", "gson", "JsonParser / JsonObject / Gson.fromJson(Map.class)"),
        ShimSpec("org.jsoup.", "jsoup", "Jsoup.parse / select / text / attr"),
        ShimSpec("okhttp3.", "okhttp3", "OkHttpClient.newCall / Request.Builder / Response.body"),
        ShimSpec("com.github.catvod.", "catvod", "Spider / SpiderReq / OkHttp"),
    )

    @JvmStatic
    fun specs(): List<ShimSpec> = SPECS

    @JvmStatic
    fun isShimmed(className: String): Boolean =
        SPECS.any { className.startsWith(it.packagePrefix) }

    /** 输入可以是 JVM 类名（com.google.gson.Gson）或描述符（com/google/gson/Gson）。 */
    @JvmStatic
    fun describeMissing(className: String): String? {
        val normalized = className.trim().replace('/', '.').trimStart('L').trimEnd(';')
        val spec = SPECS.firstOrNull { normalized.startsWith(it.packagePrefix) } ?: return null
        return "$normalized 属于宿主垫片 ${spec.label}（${spec.note}），" +
            "但当前宿主里找不到它 —— 检查 APK 是否编入了该垫片包，或 jar 里是否夹带了同名类。"
    }

    /** 给出 jar 引用了但宿主未覆盖的包，用于启动时自检。 */
    @JvmStatic
    fun unsupportedPackages(referenced: Collection<String>): List<String> {
        val thirdParty = referenced.filter {
            it.startsWith("gson.") || it.startsWith("jsoup.") || it.startsWith("okhttp3.")
        }
        return thirdParty.filterNot { name -> SPECS.any { it.label == name.substringBefore('.') } }.distinct()
    }
}
