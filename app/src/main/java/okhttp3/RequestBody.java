package okhttp3;

import java.nio.charset.StandardCharsets;

public class RequestBody {
    private final String body;
    private final MediaType type;

    private RequestBody(String body, MediaType type) {
        this.body = body == null ? "" : body;
        this.type = type;
    }

    /** 供 FormBody / MultipartBody 等子类继承；正文由子类自己的 toString 负责。 */
    protected RequestBody() {
        this.body = "";
        this.type = null;
    }

    public static RequestBody create(MediaType type, String content) {
        return new RequestBody(content, type);
    }

    /** 老版本 okhttp 的参数顺序，采集站 jar 里两种都能见到。 */
    public static RequestBody create(String content, MediaType type) {
        return new RequestBody(content, type);
    }

    public static RequestBody create(MediaType type, byte[] content) {
        return new RequestBody(new String(content, StandardCharsets.UTF_8), type);
    }

    public static RequestBody create(String content) {
        return new RequestBody(content, null);
    }

    public MediaType contentType() {
        return type;
    }

    public long contentLength() {
        return body.getBytes(StandardCharsets.UTF_8).length;
    }

    @Override
    public String toString() {
        return body;
    }
}
