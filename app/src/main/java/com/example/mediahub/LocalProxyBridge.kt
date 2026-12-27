package com.example.mediahub

/**
 * 宿主侧的本地反代地址注册表。
 *
 * com.github.catvod.Proxy（给爬虫 jar 用）通过这里拿到端口，避免把端口写死在垫片里。
 * 端口每次启动都不同（回环服务绑 0 让系统分配），所以必须在服务 start() 后注册。
 */
object LocalProxyBridge {

    @Volatile
    private var loopbackPort: Int = 0

    @Volatile
    private var lanAddress: String = ""

    /** 回环服务启动时注册。未注册前 port() 返回 0，调用方据此判断反代尚未就绪。 */
    @JvmStatic
    fun register(port: Int, lanHost: String = "127.0.0.1") {
        loopbackPort = port
        lanAddress = "http://$lanHost:$port/proxy"
    }

    @JvmStatic
    fun clear() {
        loopbackPort = 0
        lanAddress = ""
    }

    @JvmStatic
    fun port(): Int = loopbackPort

    @JvmStatic
    fun lanUrl(): String = lanAddress.ifBlank { "http://127.0.0.1:$loopbackPort/proxy" }

    /** 回环反代地址（App 内播放器用）。未就绪时返回空串，让调用方显式报错。 */
    fun proxyBase(): String = if (loopbackPort > 0) "http://127.0.0.1:$loopbackPort/proxy" else ""

}
