package okhttp3;

import java.util.Collections;
import java.util.List;

/** okhttp3 垫片：CookieJar。爬虫常传 CookieJar.NO_COOKIES 给 Builder。 */
public interface CookieJar {
    CookieJar NO_COOKIES = new CookieJar() {
        @Override public void saveFromResponse(HttpUrl url, List<Cookie> cookies) {}
        @Override public List<Cookie> loadForRequest(HttpUrl url) { return Collections.emptyList(); }
    };

    void saveFromResponse(HttpUrl url, List<Cookie> cookies);
    List<Cookie> loadForRequest(HttpUrl url);
}
