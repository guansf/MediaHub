package okhttp3;

public class Request {
    private final String url;
    private final String method;
    private final Headers headers;
    private final RequestBody body;

    Request(String url, String method, Headers headers, RequestBody body) {
        this.url = url;
        this.method = method;
        this.headers = headers;
        this.body = body;
    }

    public HttpUrl url() {
        return HttpUrl.parse(url);
    }

    public String urlString() {
        return url;
    }

    public String method() {
        return method;
    }

    public Headers headers() {
        return headers;
    }

    public String header(String name) {
        return headers.get(name);
    }

    public RequestBody body() {
        return body;
    }

    public Builder newBuilder() {
        Builder b = new Builder().url(url);
        for (java.util.Map.Entry<String, String> e : headers) b.header(e.getKey(), e.getValue());
        if (body != null) b.method(method, body);
        return b;
    }

    public static class Builder {
        private String url = "";
        private String method = "GET";
        private final Headers.Builder headers = new Headers.Builder();
        private RequestBody body;

        public Builder url(String value) {
            this.url = value;
            return this;
        }

        public Builder url(HttpUrl value) {
            this.url = value == null ? "" : value.toString();
            return this;
        }

        public Builder header(String name, String value) {
            headers.set(name, value);
            return this;
        }

        public Builder addHeader(String name, String value) {
            headers.add(name, value);
            return this;
        }

        public Builder headers(Headers value) {
            if (value != null) for (java.util.Map.Entry<String, String> e : value) headers.set(e.getKey(), e.getValue());
            return this;
        }

        public Builder removeHeader(String name) {
            headers.removeAll(name);
            return this;
        }

        public Builder get() {
            method = "GET";
            body = null;
            return this;
        }

        public Builder post(RequestBody value) {
            return method("POST", value);
        }

        public Builder method(String name, RequestBody value) {
            method = name;
            body = value;
            return this;
        }

        public Request build() {
            return new Request(url, method, headers.build(), body);
        }
    }
}
