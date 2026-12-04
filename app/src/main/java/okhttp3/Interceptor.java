package okhttp3;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

/**
 * okhttp3 垫片：拦截器接口。
 *
 * <p>真实爬虫普遍会 `client.newBuilder().addInterceptor(...)` 加 UA / 代理 / 重试，
 * 字节码里写死的是 okhttp3.Interceptor 与它的内部 Chain。宿主缺这个类时，
 * 症状和缺 Dns 一模一样：爬虫线程里 NoClassDefFoundError，进程直接死。
 *
 * <p>垫片本身不执行拦截链（我们的 OkHttpClient 走的是 HttpURLConnection），
 * 只要类型存在、方法能解析即可；需要时由调用方自行决定是否真的调用 proceed。
 */
public interface Interceptor {

    Response intercept(Chain chain) throws IOException;

    interface Chain {
        Request request();

        Response proceed(Request request) throws IOException;

        Call call();

        int connectTimeoutMillis();

        Chain withConnectTimeout(int timeout, TimeUnit unit);

        int readTimeoutMillis();

        Chain withReadTimeout(int timeout, TimeUnit unit);

        int writeTimeoutMillis();

        Chain withWriteTimeout(int timeout, TimeUnit unit);
    }
}
