package okhttp3;

import java.io.Closeable;
import java.util.LinkedHashMap;
import java.util.Map;

public class Response implements Closeable {
    private final Request request;
    private final int code;
    private final String message;
    private final Headers headers;
    private final ResponseBody body;

    Response(Request request, int code, String message, Headers headers, ResponseBody body) {
        this.request = request;
        this.code = code;
        this.message = message;
        this.headers = headers;
        this.body = body;
    }

    public int code() { return code; }
    public boolean isSuccessful() { return code >= 200 && code <= 299; }
    public String message() { return message; }
    public Request request() { return request; }
    public ResponseBody body() { return body; }
    public Headers headers() { return headers; }
    public String header(String name) { return headers.get(name); }

    @Override
    public void close() {}

    public static class Builder {
        private Request request;
        private int code = 200;
        private String message = "OK";
        private final Map<String, String> headers = new LinkedHashMap<>();
        private ResponseBody body = ResponseBody.create("", null);

        public Builder request(Request value) { this.request = value; return this; }
        public Builder code(int value) { this.code = value; return this; }
        public Builder message(String value) { this.message = value; return this; }
        public Builder header(String name, String value) { headers.put(name, value); return this; }
        public Builder addHeader(String name, String value) { headers.put(name, value); return this; }
        public Builder removeHeader(String name) { headers.remove(name); return this; }
        public Builder headers(Headers value) {
            if (value != null) for (java.util.Map.Entry<String, String> e : value) headers.put(e.getKey(), e.getValue());
            return this;
        }
        public Builder body(ResponseBody value) { this.body = value; return this; }

        public Response build() {
            Headers.Builder h = new Headers.Builder();
            for (Map.Entry<String, String> e : headers.entrySet()) h.set(e.getKey(), e.getValue());
            return new Response(request, code, message, h.build(), body);
        }
    }
}
