package okhttp3;

import java.io.IOException;

/**
 * okhttp3 垫片：事件监听器。
 *
 * <p>catvod 系爬虫常写 `new OkHttpClient.Builder().eventListener(...)` 或
 * `eventListenerFactory(EventListener.Factory)`。我们不做真实事件回调，
 * 只要类型和签名在就行——缺类时报的是 NoClassDefFoundError:
 * Lokhttp3/EventListener$Factory，和本类一起补齐。
 */
public abstract class EventListener {

    public static final EventListener NONE = new EventListener() {};

    /** 工厂签名写死在 jar 里，必须是这个嵌套接口。 */
    public interface Factory {
        EventListener create(Call call);
    }

    // 爬虫会用匿名子类覆写这些回调；不声明成方法会编译进 jar 但运行时找不到覆写目标
    public void callStart(Call call) {}
    public void dnsStart(Call call, String domainName) {}
    public void dnsEnd(Call call, String domainName, java.util.List<java.net.InetAddress> inetAddressList) {}
    public void connectStart(Call call, java.net.InetSocketAddress inetSocketAddress, java.net.Proxy proxy) {}
    public void secureConnectStart(Call call) {}
    public void secureConnectEnd(Call call, Object handshake) {}
    public void connectEnd(Call call, java.net.InetSocketAddress inetSocketAddress, java.net.Proxy proxy, Object protocol) {}
    public void connectionAcquired(Call call, Object connection) {}
    public void connectionReleased(Call call, Object connection) {}
    public void requestHeadersStart(Call call) {}
    public void requestHeadersEnd(Call call, Request request) {}
    public void requestBodyStart(Call call) {}
    public void requestBodyEnd(Call call, long byteCount) {}
    public void responseHeadersStart(Call call) {}
    public void responseHeadersEnd(Call call, Response response) {}
    public void responseBodyStart(Call call) {}
    public void responseBodyEnd(Call call, long byteCount) {}
    public void callEnd(Call call) {}
    public void callFailed(Call call, IOException ioe) {}
}
