package okio;

import java.nio.charset.StandardCharsets;

/**
 * okio 垫片：Buffer。持有一份字节内容，实现 Source/BufferedSource，
 * 让爬虫 `response.body().source().readUtf8()` 这类调用能拿到真实正文。
 */
public final class Buffer implements BufferedSource {
    private final Timeout timeout = new Timeout();
    private byte[] data = new byte[0];
    private int pos = 0;

    public Buffer() {}

    public Buffer(String content) {
        if (content != null) data = content.getBytes(StandardCharsets.UTF_8);
    }

    public Buffer writeUtf8(String content) {
        byte[] add = content == null ? new byte[0] : content.getBytes(StandardCharsets.UTF_8);
        byte[] merged = new byte[data.length + add.length];
        System.arraycopy(data, 0, merged, 0, data.length);
        System.arraycopy(add, 0, merged, data.length, add.length);
        data = merged;
        return this;
    }

    public Buffer write(byte[] bytes) {
        return writeUtf8(new String(bytes, StandardCharsets.UTF_8));
    }

    @Override
    public long read(Buffer sink, long byteCount) {
        int n = (int) Math.min(byteCount, data.length - pos);
        if (n <= 0) return -1;
        sink.writeUtf8(new String(data, pos, n, StandardCharsets.UTF_8));
        pos += n;
        return n;
    }

    @Override
    public Timeout timeout() { return timeout; }

    @Override
    public String readUtf8() {
        String out = new String(data, pos, data.length - pos, StandardCharsets.UTF_8);
        pos = data.length;
        return out;
    }

    @Override
    public String readUtf8(long byteCount) {
        int n = (int) Math.min(byteCount, data.length - pos);
        String out = new String(data, pos, n, StandardCharsets.UTF_8);
        pos += n;
        return out;
    }

    @Override
    public byte[] readByteArray() {
        byte[] out = new byte[data.length - pos];
        System.arraycopy(data, pos, out, 0, out.length);
        pos = data.length;
        return out;
    }

    @Override
    public String readString(java.nio.charset.Charset charset) {
        return new String(readByteArray(), charset);
    }

    @Override
    public boolean exhausted() { return pos >= data.length; }

    @Override
    public BufferedSource skip(long byteCount) {
        pos = (int) Math.min(data.length, pos + byteCount);
        return this;
    }

    @Override
    public void close() {}
}
