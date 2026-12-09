package okio;

import java.io.IOException;

/** okio 垫片：GzipSource。真实解压已在桥接层完成，这里透传底层 source。 */
public final class GzipSource implements Source {
    private final Source source;
    private final Timeout timeout = new Timeout();

    public GzipSource(Source source) {
        this.source = source;
    }

    @Override
    public long read(Buffer sink, long byteCount) throws IOException {
        return source.read(sink, byteCount);
    }

    @Override
    public Timeout timeout() {
        return source == null ? timeout : source.timeout();
    }

    @Override
    public void close() throws IOException {
        if (source != null) source.close();
    }
}
