package okhttp3;

import java.io.File;

/** okhttp3 垫片：Cache。签名存在即可，我们不落盘缓存。 */
public class Cache {
    public Cache(File directory, long maxSize) {}
    public File directory() { return null; }
    public long size() { return 0L; }
    public void evictAll() {}
    public void close() {}
}
