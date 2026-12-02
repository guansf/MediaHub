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

    public OkHttpClient() {
        this(15_000, 15_000);
    }

    private OkHttpClient(int connectTimeoutMs, int readTimeoutMs) {
        this.connectTimeoutMs = connectTimeoutMs;
        this.readTimeoutMs = readTimeoutMs;
    }

    public Call newCall(Request request) {
        return new ShimCall(request, connectTimeoutMs, readTimeoutMs);
    }

    public Builder newBuilder() {
        return new Builder(connectTimeoutMs, readTimeoutMs);
    }

    public int connectTimeoutMillis() { return connectTimeoutMs; }
    public int readTimeoutMillis() { return readTimeoutMs; }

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
