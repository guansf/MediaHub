package org.jsoup;

import com.example.mediahub.core.shim.ShimHttp;
import com.example.mediahub.shim.ShimHttpBridge;
import org.jsoup.nodes.Document;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * jsoup 的 connect 链。真实实现默认会跟随跳转、处理 cookie，垫片只做最基本的
 * GET/POST + 头透传；对采集站的详情页抓取来说这已经够用。
 */
public class Connection {
    private String url;
    private String userAgent = "Mozilla/5.0 (Linux; Android 9; MediaHub/0.1)";
    private String referrer = "";
    private int timeoutMs = 15_000;
    private boolean ignoreHttpErrors;
    private final Map<String, String> headers = new LinkedHashMap<>();
    private final Map<String, String> data = new LinkedHashMap<>();

    public Connection(String url) {
        this.url = url;
    }

    public Connection url(String value) {
        this.url = value;
        return this;
    }

    public Connection userAgent(String value) {
        this.userAgent = value;
        return this;
    }

    public Connection referrer(String value) {
        this.referrer = value;
        return this;
    }

    public Connection timeout(int millis) {
        this.timeoutMs = millis;
        return this;
    }

    public Connection header(String key, String value) {
        headers.put(key, value);
        return this;
    }

    public Connection ignoreHttpErrors(boolean value) {
        this.ignoreHttpErrors = value;
        return this;
    }

    public Connection data(String key, String value) {
        data.put(key, value);
        return this;
    }

    public Response get() throws IOException {
        return execute("GET", "", "");
    }

    public Response post() throws IOException {
        StringBuilder body = new StringBuilder();
        for (Map.Entry<String, String> e : data.entrySet()) {
            if (body.length() > 0) body.append('&');
            body.append(e.getKey()).append('=').append(e.getValue());
        }
        return execute("POST", body.toString(), "application/x-www-form-urlencoded");
    }

    public Response execute() throws IOException {
        return get();
    }

    private Response execute(String method, String body, String contentType) throws IOException {
        String safeUrl = ShimHttp.validateUrl(url);
        Map<String, String> all = new LinkedHashMap<>();
        all.put("User-Agent", userAgent);
        if (!referrer.isEmpty()) all.put("Referer", referrer);
        all.putAll(headers);
        all = ShimHttp.mergeHeaders(all);
        try {
            ShimHttpBridge.ShimResult result = ShimHttpBridge.request(
                method, safeUrl, all, body, contentType, timeoutMs
            );
            if (!ignoreHttpErrors && (result.code < 200 || result.code > 299)) {
                throw new HttpStatusException("HTTP " + result.code + " for " + safeUrl, result.code, safeUrl);
            }
            return new Response(result.code, result.body, Jsoup.parse(result.body, safeUrl), result.headers);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("jsoup 垫片请求失败：" + safeUrl + " (" + e.getMessage() + ")", e);
        }
    }

    public static final class Response {
        private final int code;
        private final String body;
        private final Document document;
        private final Map<String, String> headers;

        Response(int code, String body, Document document, Map<String, String> headers) {
            this.code = code;
            this.body = body;
            this.document = document;
            this.headers = headers;
        }

        public int statusCode() { return code; }
        public String body() { return body; }
        public Document parse() { return document; }
        public String header(String key) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (e.getKey().equalsIgnoreCase(key)) return e.getValue();
            }
            return "";
        }
    }
}
