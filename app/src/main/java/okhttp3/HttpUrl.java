package okhttp3;

import com.example.mediahub.core.shim.ShimHttp;

public final class HttpUrl {
    private final String url;

    private HttpUrl(String url) {
        this.url = url;
    }

    /** 真实 okhttp 对非法地址返回 null，这里保持一致。 */
    public static HttpUrl parse(String value) {
        if (value == null) return null;
        try {
            return new HttpUrl(ShimHttp.validateUrl(value));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public static HttpUrl get(String value) {
        return parse(value);
    }

    public String host() {
        int start = url.indexOf("://") + 3;
        return url.substring(start).split("[/:?]")[0];
    }

    public String scheme() {
        return url.substring(0, url.indexOf("://"));
    }

    public String encodedPath() {
        int start = url.indexOf("://") + 3;
        int slash = url.indexOf('/', start);
        return slash < 0 ? "/" : url.substring(slash).split("\\?")[0];
    }

    public String url() {
        return url;
    }

    @Override
    public String toString() {
        return url;
    }
}
