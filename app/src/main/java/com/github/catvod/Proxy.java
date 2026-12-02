package com.github.catvod;

/**
 * catvod 契约里的本地反代地址提供者。
 *
 * 真实 TVBox 爬虫会调用 `Proxy.getUrl(true)` 得到 `http://127.0.0.1:<port>/proxy`，
 * 把播放地址改写到这个端点上，本地服务再从 query 里取 UA/Referer 去反代真实源。
 * 这个签名照抄 TVBoxOS 的 com.github.catvod.Proxy，爬虫 jar 编译期就能看到。
 *
 * 具体端口由宿主（[com.example.mediahub.LocalProxyBridge]）在启动时注入，
 * 不在这里写死 —— 每次启动端口都变，写死必然连不上。
 */
public final class Proxy {
    private static int port = 0;

    /** 宿主回环服务启动时调用，注入实际端口。 */
    public static void set(int value) {
        port = value;
    }

    public static int getPort() {
        return port > 0 ? port : com.example.mediahub.LocalProxyBridge.port();
    }

    /** local=true 用回环地址（App 内播放器），false 用宿主注入的局域网地址。 */
    public static String getUrl(boolean local) {
        return local
            ? "http://127.0.0.1:" + getPort() + "/proxy"
            : com.example.mediahub.LocalProxyBridge.lanUrl();
    }
}
