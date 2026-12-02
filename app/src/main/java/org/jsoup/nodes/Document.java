package org.jsoup.nodes;

import com.example.mediahub.core.shim.ShimNode;

public class Document extends Element {

    public Document(ShimNode node) {
        super(node);
    }

    public String title() {
        Element t = selectFirst("title");
        return t == null ? "" : t.text();
    }

    public Element head() {
        return selectFirst("head");
    }

    public Element body() {
        return selectFirst("body");
    }

    public String location() {
        return node().getBaseUri();
    }
}
