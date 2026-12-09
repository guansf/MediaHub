package okhttp3;

import android.util.Log;
import com.example.mediahub.core.shim.ShimHttp;
import com.example.mediahub.shim.ShimHttpBridge;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * okhttp3 垫片主入口。
 *
 * 爬虫里最常见的 `new OkHttpClient().newCall(request).execute()` 与 enqueue 都覆盖，
 * 所有请求最终经 [ShimHttpBridge] 走宿主的 HttpURLConnection 通道 —— 这样 Referer、
 * UA 和超时规则和 catvod / jsoup 两条路径完全一致，日志也收在一个地方。
 */
public class OkHttpClient {

    private static final ExecutorService CALLBACKS = Executors.newCachedThreadPool();

    private final int connectTimeoutMs;
    private final int readTimeoutMs;
    private final Dispatcher dispatcher = new Dispatcher();
    private final ConnectionPool connectionPool = new ConnectionPool();

    public OkHttpClient() {
        this(15_000, 15_000);
    }

    private OkHttpClient(int connectTimeoutMs, int readTimeoutMs) {
        this.connectTimeoutMs = connectTimeoutMs;
        this.readTimeoutMs = readTimeoutMs;
    }

    public Dispatcher dispatcher() { return dispatcher; }
    public ConnectionPool connectionPool() { return connectionPool; }

    public Call newCall(Request request) {
        return new ShimCall(request, connectTimeoutMs, readTimeoutMs);
    }

    public Builder newBuilder() {
        return new Builder(connectTimeoutMs, readTimeoutMs);
    }

    public int connectTimeoutMillis() { return connectTimeoutMs; }
    public int readTimeoutMillis() { return readTimeoutMs; }
    public int writeTimeoutMillis() { return readTimeoutMs; }
    public Cache cache() { return null; }
    public CookieJar cookieJar() { return CookieJar.NO_COOKIES; }
    public java.util.List<Interceptor> interceptors() { return java.util.Collections.emptyList(); }
    public java.util.List<Interceptor> networkInterceptors() { return java.util.Collections.emptyList(); }

    public static class Builder {
        private int connectTimeoutMs;
        private int readTimeoutMs;

        Builder(int connect, int read) {
            this.connectTimeoutMs = connect;
            this.readTimeoutMs = read;
        }

        public Builder connectTimeout(long timeout, TimeUnit unit) {
            this.connectTimeoutMs = ShimHttp.timeoutMs(timeout, unit.name());
            return this;
        }

        public Builder readTimeout(long timeout, TimeUnit unit) {
            this.readTimeoutMs = ShimHttp.timeoutMs(timeout, unit.name());
            return this;
        }

        public Builder writeTimeout(long timeout, TimeUnit unit) {
            return this;
        }

        public Builder followRedirects(boolean value) { return this; }
        public Builder followSslRedirects(boolean value) { return this; }
        public Builder retryOnConnectionFailure(boolean value) { return this; }

        // 真实爬虫拿这些配置项做过「新客户端 = 老客户端 + 改一处」，方法不存在就是
        // NoSuchMethodError（编译期签名写死在 jar 里）。垫片不实现拦截链，吞掉即可。
        //
        // 参数类型必须精确：jar 是按 `(Ljavax/net/ssl/HostnameVerifier;)` 这种完整签名
        // invoke-virtual 的，写成 Object 就等于没有这个方法（本轮实测踩过）。
        public Builder dns(Dns dns) { return this; }
        public Builder dispatcher(Dispatcher dispatcher) { return this; }
        public Builder connectionPool(ConnectionPool pool) { return this; }
        public Builder addInterceptor(Interceptor interceptor) { return this; }
        public Builder addNetworkInterceptor(Interceptor interceptor) { return this; }
        public Builder proxy(java.net.Proxy proxy) { return this; }
        public Builder proxySelector(java.net.ProxySelector selector) { return this; }
        public Builder hostnameVerifier(javax.net.ssl.HostnameVerifier verifier) { return this; }
        public Builder sslSocketFactory(javax.net.ssl.SSLSocketFactory factory) { return this; }
        public Builder sslSocketFactory(
            javax.net.ssl.SSLSocketFactory factory, javax.net.ssl.X509TrustManager manager) { return this; }
        public Builder callTimeout(long timeout, TimeUnit unit) { return this; }
        public Builder pingInterval(long interval, TimeUnit unit) { return this; }
        public Builder connectionSpecs(java.util.List<?> specs) { return this; }
        public Builder protocols(java.util.List<?> protocols) { return this; }
        public Builder eventListener(EventListener listener) { return this; }
        public Builder eventListenerFactory(EventListener.Factory factory) { return this; }
        public Builder cookieJar(CookieJar jar) { return this; }
        public Builder cache(Cache cache) { return this; }
        public Builder authenticator(Authenticator authenticator) { return this; }
        public Builder proxyAuthenticator(Authenticator authenticator) { return this; }
        public Builder certificatePinner(Object pinner) { return this; }
        public Builder socketFactory(javax.net.SocketFactory factory) { return this; }
        public Builder sslSocketFactory(javax.net.ssl.SSLSocketFactory factory, javax.net.ssl.X509TrustManager trustManager, java.util.List<?> cipherSuites) { return this; }

        public OkHttpClient build() {
            return new OkHttpClient(connectTimeoutMs, readTimeoutMs);
        }
    }

    private static final class ShimCall implements Call {
        private final Request request;
        private final int connectTimeoutMs;
        private final int readTimeoutMs;
        private final AtomicBoolean executed = new AtomicBoolean(false);
        private final AtomicBoolean canceled = new AtomicBoolean(false);

        ShimCall(Request request, int connectTimeoutMs, int readTimeoutMs) {
            this.request = request;
            this.connectTimeoutMs = connectTimeoutMs;
            this.readTimeoutMs = readTimeoutMs;
        }

        @Override
        public Response execute() throws IOException {
            if (!executed.compareAndSet(false, true)) throw new IllegalStateException("Call 已执行过");
            if (canceled.get()) throw new IOException("Call 已取消");
            return perform();
        }

        @Override
        public void enqueue(final Callback callback) {
            if (!executed.compareAndSet(false, true)) throw new IllegalStateException("Call 已执行过");
            CALLBACKS.execute(() -> {
                try {
                    callback.onResponse(this, perform());
                } catch (IOException e) {
                    callback.onFailure(this, e);
                }
            });
        }

        @Override public void cancel() { canceled.set(true); }
        @Override public boolean isExecuted() { return executed.get(); }
        @Override public boolean isCanceled() { return canceled.get(); }
        @Override public Request request() { return request; }

        private Response perform() throws IOException {
            String url = request.urlString();
            String safeUrl = ShimHttp.validateUrl(url);
            Map<String, String> mapped = ShimHttp.mergeHeaders(
                request.headers() == null ? null : request.headers().toMap()
            );
            String method = request.method() == null ? "GET" : request.method().toUpperCase();
            RequestBody payload = request.body();
            String body = payload == null ? "" : payload.toString();
            String contentType = payload == null || payload.contentType() == null
                ? "" : payload.contentType().toString();
            int timeout = Math.max(connectTimeoutMs, readTimeoutMs);
            try {
                ShimHttpBridge.ShimResult result = ShimHttpBridge.request(
                    method, safeUrl, mapped, body, contentType, timeout
                );
                Log.i("MediaHub", "[CHECK] okhttp3 shim " + method + " " + safeUrl +
                        " -> " + result.code + " " + result.body.length() + "B");
                String ct = result.headers.get("Content-Type");
                MediaType type = ct == null ? null : MediaType.parse(ct);
                return new Response.Builder()
                    .request(request)
                    .code(result.code)
                    .message(result.code == 200 ? "OK" : "HTTP " + result.code)
                    .body(ResponseBody.create(type, result.body))
                    .build();
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException("okhttp3 垫片请求失败：" + safeUrl + " (" + e.getMessage() + ")", e);
            }
        }
    }
}
