package okhttp3;

import java.util.concurrent.TimeUnit;

/**
 * okhttp3 垫片：连接池。
 *
 * <p>爬虫会在静态字段里先 `new ConnectionPool()` 再喂给 Builder，属于 `&lt;clinit&gt;` 阶段的
 * 硬引用。缺它的时候 JVM 报的是「类初始化失败」而不是缺类本身：
 * <pre>
 * NoClassDefFoundError: &lt;clinit&gt; failed for class ...see exception in other thread
 * </pre>
 * 真正的根因在另一个线程的堆栈里，很容易看错方向。
 *
 * <p>我们的 OkHttpClient 走 HttpURLConnection，没有连接池概念，这里只做占位。
 */
public final class ConnectionPool {

    public ConnectionPool() {
    }

    public ConnectionPool(int maxIdleConnections, long keepAliveDuration, TimeUnit timeUnit) {
    }

    public int idleConnectionCount() {
        return 0;
    }

    public int connectionCount() {
        return 0;
    }

    public void evictAll() {
    }
}
