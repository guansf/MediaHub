package org.jsoup;

import com.example.mediahub.core.shim.HtmlDom;
import org.jsoup.nodes.Document;

public final class Jsoup {

    public static Document parse(String html) {
        return new Document(HtmlDom.parse(html));
    }

    public static Document parse(String html, String baseUri) {
        return new Document(HtmlDom.parse(html, baseUri));
    }

    public static Connection connect(String url) {
        return new Connection(url);
    }

    public static String clean(String bodyHtml) {
        return Jsoup.parse(bodyHtml).text();
    }
}
