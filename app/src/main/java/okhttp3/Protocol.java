package okhttp3;

/** okhttp3 垫片：Protocol 枚举。爬虫常引用 HTTP_1_1 / HTTP_2。 */
public enum Protocol {
    HTTP_1_0("http/1.0"),
    HTTP_1_1("http/1.1"),
    HTTP_2("h2"),
    SPDY_3("spdy/3.1"),
    QUIC("quic");

    private final String protocol;

    Protocol(String protocol) {
        this.protocol = protocol;
    }

    public static Protocol get(String name) throws java.io.IOException {
        for (Protocol p : values()) if (p.protocol.equals(name)) return p;
        throw new java.io.IOException("Unexpected protocol: " + name);
    }

    @Override
    public String toString() {
        return protocol;
    }
}
