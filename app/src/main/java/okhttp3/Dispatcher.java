package okhttp3;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * okhttp3 垫片：任务调度器。
 *
 * <p>真实爬虫的 OkHttp 封装类在 `&lt;clinit&gt;` 里就会 `new Dispatcher()` 并挂到客户端上，
 * 有些还会 `setMaxRequests` / `setMaxRequestsPerHost` 控制并发。缺类时整个封装类的
 * 静态初始化失败，之后每次使用都变成「类初始化失败」，同一进程内再也救不回来。
 *
 * <p>我们的客户端走 HttpURLConnection，没有真实调度器，这里保持状态可用但不起作用。
 */
public final class Dispatcher {

    private final ExecutorService executor;
    private int maxRequests = 64;
    private int maxRequestsPerHost = 5;

    public Dispatcher() {
        this(Executors.newCachedThreadPool());
    }

    public Dispatcher(ExecutorService executorService) {
        this.executor = executorService;
    }

    public synchronized ExecutorService executorService() {
        return executor;
    }

    public synchronized int maxRequests() {
        return maxRequests;
    }

    public synchronized void setMaxRequests(int value) {
        this.maxRequests = value;
    }

    public synchronized int maxRequestsPerHost() {
        return maxRequestsPerHost;
    }

    public synchronized void setMaxRequestsPerHost(int value) {
        this.maxRequestsPerHost = value;
    }

    public synchronized void setIdleCallback(Runnable idleCallback) {
    }

    public synchronized void cancelAll() {
    }

    public synchronized List<Call> queuedCalls() {
        return Collections.emptyList();
    }

    public synchronized List<Call> runningCalls() {
        return Collections.emptyList();
    }

    public synchronized int queuedCallsCount() {
        return 0;
    }

    public synchronized int runningCallsCount() {
        return 0;
    }
}
