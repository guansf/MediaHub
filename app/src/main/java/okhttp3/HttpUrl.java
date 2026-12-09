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

    public String encodedUrl() { return url; }
    public String query() {
        int q = url.indexOf('?');
        if (q < 0) return null;
        int hash = url.indexOf('#', q);
        return hash < 0 ? url.substring(q + 1) : url.substring(q + 1, hash);
    }
    public String queryParameter(String name) {
        String q = query();
        if (q == null) return null;
        for (String pair : q.split("&")) {
            int eq = pair.indexOf('=');
            String key = eq < 0 ? pair : pair.substring(0, eq);
            if (key.equals(name)) return eq < 0 ? "" : pair.substring(eq + 1);
        }
        return null;
    }
    public int port() {
        try {
            int start = url.indexOf("://") + 3;
            String authority = url.substring(start).split("/")[0];
            int colon = authority.lastIndexOf(':');
            if (colon > 0) return Integer.parseInt(authority.substring(colon + 1));
        } catch (Exception ignored) {}
        return 80;
    }
    public String encodedQuery() { return query(); }
    public boolean isHttps() { return url.startsWith("https://"); }

    public Builder newBuilder() { return new Builder(url); }

    @Override
    public String toString() {
        return url;
    }

    public static class Builder {
        private String value;

        public Builder(String value) { this.value = value; }
        public Builder scheme(String scheme) { return this; }
        public Builder host(String host) { return this; }
        public Builder port(int port) { return this; }
        public Builder encodedPath(String path) { return this; }
        public Builder addQueryParameter(String name, String value) { return this; }
        public Builder setQueryParameter(String name, String value) { return this; }
        public Builder removeAllQueryParameters(String name) { return this; }
        public HttpUrl build() { return HttpUrl.parse(value); }
    }
}
