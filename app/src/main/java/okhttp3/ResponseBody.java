package okhttp3;

import java.io.Closeable;
import java.nio.charset.StandardCharsets;

public class ResponseBody implements Closeable {
    private final String body;
    private final MediaType type;

    ResponseBody(String body, MediaType type) {
        this.body = body == null ? "" : body;
        this.type = type;
    }

    public static ResponseBody create(MediaType type, String content) {
        return new ResponseBody(content, type);
    }

    public static ResponseBody create(String content, MediaType type) {
        return new ResponseBody(content, type);
    }

    public String string() {
        return body;
    }

    public byte[] bytes() {
        return body.getBytes(StandardCharsets.UTF_8);
    }

    public MediaType contentType() {
        return type;
    }

    public long contentLength() {
        return bytes().length;
    }

    @Override
    public void close() {}
}
