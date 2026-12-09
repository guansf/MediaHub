package okhttp3;

/** okhttp3 垫片：Authenticator。爬虫偶尔将其作为 Builder 配置项。 */
public interface Authenticator {
    Authenticator NONE = (route, response) -> null;

    Request authenticate(Object route, Response response);
}
