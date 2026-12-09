package com.example.mediahub.shim;

import java.util.Map;

/**
 * 第三方垫片的唯一网络出口。
 *
 * 垫片本身是 Java 类，要能被演示爬虫 jar 的 javac 源码路径看到；真正的网络
 * 实现在 Kotlin 侧（AndroidHttp）。用一个 Java 接口 + 静态桥接，既让 javac
 * 编得过，又保证所有请求都走同一条可控通道（超时、UA、日志都在这里收口）。
 */
public final class ShimHttpBridge {
    private ShimHttpBridge() {}

    public interface Bridge {
        ShimResult request(String method, String url, Map<String, String> headers,
                           String body, String contentType, int timeoutMs) throws Exception;
    }

    /** 由 AppState 在进程启动时安装。未安装时明确报错，不悄悄退回默认网络。 */
    public static volatile Bridge current = null;

    public static ShimResult request(String method, String url, Map<String, String> headers,
                                     String body, String contentType, int timeoutMs) throws Exception {
        Bridge bridge = current;
        if (bridge == null) {
            throw new IllegalStateException("第三方垫片网络桥未安装：宿主尚未初始化");
        }
        ShimResult result = bridge.request(method, url, headers, body, contentType, timeoutMs);
        // 记下 PoW 验证页：爬虫会把它解析成「有分类、list 空」的假片单，
        // 只有在这里还能看到原始 HTML。CatalogCache 读空片单时消费这个标记。
        PowDetector.observe(url, result.body, result.code);
        return result;
    }

    public static final class ShimResult {
        public final int code;
        public final String body;
        public final Map<String, String> headers;

        public ShimResult(int code, String body, Map<String, String> headers) {
            this.code = code;
            this.body = body == null ? "" : body;
            this.headers = headers == null ? java.util.Collections.emptyMap() : headers;
        }
    }
}
