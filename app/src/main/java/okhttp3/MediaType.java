package okhttp3;

public final class MediaType {
    private final String value;

    private MediaType(String value) {
        this.value = value;
    }

    public static MediaType parse(String value) {
        if (value == null || value.trim().isEmpty()) return null;
        return new MediaType(value.trim());
    }

    /** okhttp 4 的 Kotlin 入口，爬虫里两种写法都有。 */
    public static MediaType get(String value) {
        return parse(value);
    }

    public String type() {
        int slash = Math.max(0, value.indexOf('/'));
        return value.substring(0, slash);
    }

    public String subtype() {
        int i = value.indexOf('/');
        return i < 0 ? "" : value.substring(i + 1).split(";")[0].trim();
    }

    @Override
    public String toString() {
        return value;
    }
}
