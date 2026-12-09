package okhttp3.internal.http;

import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** okhttp3 垫片：HttpDate。爬虫解析 Last-Modified / Expires 时用到。 */
public final class HttpDate {
    private static final SimpleDateFormat FORMAT =
        new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);

    private HttpDate() {}

    public static Date parse(String s) {
        if (s == null) return null;
        return FORMAT.parse(s, new ParsePosition(0));
    }

    public static String format(Date date) {
        return date == null ? "" : FORMAT.format(date);
    }

    public static long parseDate(String s) {
        Date d = parse(s);
        return d == null ? Long.MIN_VALUE : d.getTime();
    }
}
