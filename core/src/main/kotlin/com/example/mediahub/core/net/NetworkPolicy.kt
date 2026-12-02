package com.example.mediahub.core.net

import java.net.URI

/**
 * 动态爬虫的网络出口策略。
 *
 * 沙箱的 `ClassShutter` 只保证脚本「不能直接开 socket」，但脚本仍可通过 `req()` 回宿主
 * 请求任意地址（SSRF：读内网管理页、云元数据 169.254.169.254、本地回环演练端口）。
 * 这一层就是补上「所有请求必经宿主」之后的第二道闸：**去哪也可管**。
 *
 * 设计取舍：
 * - 默认 [Config.OPEN]（不拦截），保证既有源与 228 项基线不受影响；只有宿主显式
 *   `configure()` 后才生效。生产 App 在装配真实源时开启，演练/单测保持放行。
 * - 白名单支持精确域名与 `*.example.com` 子域名；回环地址单独开关，方便 App 内
 *   `LoopbackProbeServer` 演练。
 * - HTTPS 强制用 `requireHttps`，非安全配置源在生产模式可据此拒绝。
 * - 只做纯策略判断，不碰网络，可在 JVM 单测完整覆盖。
 */
object NetworkPolicy {

    /**
     * @param allowedHosts 允许的域名集合。空集合表示不限制域名（但其它规则仍生效）。
     *   支持三种写法：精确 `api.demo.com`、子域 `*.demo.com`、大小写不敏感。
     * @param allowLoopback 是否允许回环/本机地址（127.0.0.1、localhost、::1、10.0.2.2）。
     *   App 内回环演练服务走这里，生产环境应关掉。
     * @param requireHttps 是否只允许 https。关闭时 http 明文源可用。
     */
    data class Config(
        val allowedHosts: Set<String> = emptySet(),
        val allowLoopback: Boolean = true,
        val requireHttps: Boolean = false,
    ) {
        companion object {
            /** 完全放行，兼容旧行为与演练环境。 */
            val OPEN = Config()
        }
    }

    @Volatile
    private var current: Config = Config.OPEN

    /** 安装策略。切回普通源或进入演练时传 [Config.OPEN]。 */
    @JvmStatic
    fun configure(config: Config) {
        current = config
    }

    @JvmStatic
    fun reset() = configure(Config.OPEN)

    @JvmStatic
    fun snapshot(): Config = current

    /**
     * 校验一个请求地址。
     * @return null 表示放行；非 null 是供日志/UI 展示的中文拒绝原因。
     */
    @JvmStatic
    fun validate(url: String): String? {
        val cfg = current
        // 只有完全默认的 OPEN 才能短路。若宿主显式配置过（哪怕只关了回环），
        // 协议白名单等基础规则也必须生效，否则 file:/data: 会从缺口漏进来。
        if (cfg === Config.OPEN) return null

        val parsed = runCatching { URI(url) }.getOrNull()
            ?: return "网络策略拒绝：url 无法解析（$url）"
        val scheme = parsed.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            return "网络策略拒绝：只支持 http/https，实际为 ${scheme ?: "无协议"}"
        }
        if (cfg.requireHttps && scheme != "https") {
            return "网络策略拒绝：生产模式要求 https，实际为 http（$url）"
        }

        val host = parsed.host?.lowercase()
            ?: return "网络策略拒绝：url 缺少主机名（$url）"
        if (isLoopback(host)) {
            return if (cfg.allowLoopback) null
            else "网络策略拒绝：本机/回环地址不在白名单内（$host）"
        }
        if (cfg.allowedHosts.isEmpty()) return null
        if (cfg.allowedHosts.any { it.matchesHost(host) }) return null
        return "网络策略拒绝：域名 $host 不在白名单内（允许：${cfg.allowedHosts.joinToString()}）"
    }

    /** 校验失败就抛 [NetworkException]，供 SpiderNetBridge 直接调用。 */
    @JvmStatic
    fun enforce(url: String) {
        validate(url)?.let { throw NetworkException(it) }
    }

    private fun String.matchesHost(host: String): Boolean {
        val rule = trim().lowercase().removePrefix("*.")
        return if (startsWith("*.")) {
            host == rule || host.endsWith(".$rule")
        } else {
            host == rule
        }
    }

    private fun isLoopback(host: String): Boolean =
        host == "localhost" || host == "::1" || host == "0.0.0.0" ||
            host == "10.0.2.2" || host.startsWith("127.")
}
