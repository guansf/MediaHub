package okhttp3;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;

/**
 * okhttp3 垫片：DNS 解析接口。
 *
 * <p>爬虫里常见写法是 `new OkHttpClient.Builder().dns(hostname -> ...)`，
 * 或者直接把 `Dns.SYSTEM` 赋给字段。这属于**编译期引用**，jar 的字节码里写死了
 * `Lokhttp3/Dns;`，宿主没有这个类就是 NoClassDefFoundError —— 而且是在爬虫自己的
 * 后台线程里抛，宿主只能看到进程被杀。
 *
 * <p>签名按 okhttp 3.x 照抄：`List&lt;InetAddress&gt; lookup(String hostname)`。
 */
public interface Dns {

    /** 系统默认解析：行为等价于 InetAddress.getAllByName。 */
    Dns SYSTEM = new Dns() {
        @Override
        public List<InetAddress> lookup(String hostname) throws UnknownHostException {
            if (hostname == null) throw new UnknownHostException("hostname == null");
            return Arrays.asList(InetAddress.getAllByName(hostname));
        }
    };

    List<InetAddress> lookup(String hostname) throws UnknownHostException;
}
