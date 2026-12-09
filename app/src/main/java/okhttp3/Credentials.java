package okhttp3;

/** okhttp3 垫片：Credentials。HTTP Basic 认证头生成，爬虫偶用。 */
public final class Credentials {
    private Credentials() {}

    public static String basic(String userName, String password) {
        String token = userName + ":" + password;
        return "Basic " + android.util.Base64.encodeToString(
            token.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1),
            android.util.Base64.NO_WRAP
        );
    }
}
