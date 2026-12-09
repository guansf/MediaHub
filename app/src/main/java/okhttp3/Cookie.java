package okhttp3;

/** okhttp3 垫片：Cookie。爬虫常从响应里解析 Set-Cookie，签名齐全即可。 */
public class Cookie {
    private final String name;
    private final String value;

    private Cookie(String name, String value) {
        this.name = name;
        this.value = value;
    }

    public String name() { return name; }
    public String value() { return value; }
    public String toString() { return name + "=" + value; }

    public static Cookie parse(String s) {
        int eq = s == null ? -1 : s.indexOf('=');
        if (eq < 0) return new Cookie(s == null ? "" : s, "");
        return new Cookie(s.substring(0, eq).trim(), s.substring(eq + 1).trim());
    }

    public static class Builder {
        private String name = "";
        private String value = "";

        public Builder name(String v) { this.name = v; return this; }
        public Builder value(String v) { this.value = v; return this; }
        public Cookie build() { return new Cookie(name, value); }
    }
}
