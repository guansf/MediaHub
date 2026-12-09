package okio;

/** okio 垫片：BufferedSource 接口。爬虫常把 ResponseBody.source() 读成 string。 */
public interface BufferedSource extends Source {
    String readUtf8() throws java.io.IOException;
    String readUtf8(long byteCount) throws java.io.IOException;
    byte[] readByteArray() throws java.io.IOException;
    String readString(java.nio.charset.Charset charset) throws java.io.IOException;
    boolean exhausted() throws java.io.IOException;
    BufferedSource skip(long byteCount) throws java.io.IOException;
}
