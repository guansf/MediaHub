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

    /** 爬虫常用 `body().source().readUtf8()` 读正文，返回带内容的 Buffer。 */
    public okio.BufferedSource source() {
        return new okio.Buffer(body);
    }

    public java.io.InputStream byteStream() {
        return new java.io.ByteArrayInputStream(bytes());
    }

    public java.io.Reader charStream() {
        return new java.io.StringReader(body);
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
