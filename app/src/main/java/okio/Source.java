package okio;

import java.io.Closeable;

/** okio 垫片：Source 接口。 */
public interface Source extends Closeable {
    long read(Buffer sink, long byteCount) throws java.io.IOException;
    Timeout timeout();
}
