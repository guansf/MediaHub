package org.jsoup.nodes;

import com.example.mediahub.core.shim.CssSelectors;
import com.example.mediahub.core.shim.HtmlDom;
import com.example.mediahub.core.shim.ShimNode;
import org.jsoup.select.Elements;
import java.util.Map;

/** jsoup 垫片的元素节点，只读操作。 */
public class Element {
    protected final ShimNode node;

    public Element(ShimNode node) {
        this.node = node;
    }

    protected ShimNode node() {
        return node;
    }

    public String tagName() {
        return node.getTag();
    }

    public String text() {
        return HtmlDom.text(node);
    }

    public String ownText() {
        return HtmlDom.ownText(node);
    }

    public String attr(String key) {
        return HtmlDom.attr(node, key);
    }

    public boolean hasAttr(String key) {
        return HtmlDom.hasAttr(node, key);
    }

    public String absUrl(String key) {
        return HtmlDom.absUrl(node, key, node.getBaseUri());
    }

    public String id() {
        return attr("id");
    }

    public String className() {
        return attr("class");
    }

    public Elements select(String css) {
        return new Elements(CssSelectors.select(node, css));
    }

    public Element selectFirst(String css) {
        ShimNode first = CssSelectors.selectFirst(node, css);
        return first == null ? null : new Element(first);
    }

    public Elements children() {
        return new Elements(node.getChildren());
    }

    public Elements getElementsByTag(String tag) {
        return select(tag);
    }

    public Elements getElementsByClass(String cls) {
        return select("." + cls);
    }

    public Element getElementById(String id) {
        return selectFirst("#" + id);
    }

    public String html() {
        StringBuilder sb = new StringBuilder();
        for (Object c : node.getContent()) {
            if (c instanceof String) sb.append((String) c);
            else if (c instanceof ShimNode) sb.append(serialize((ShimNode) c));
        }
        return sb.toString();
    }

    public String outerHtml() {
        return serialize(node);
    }

    private static String serialize(ShimNode n) {
        StringBuilder sb = new StringBuilder("<").append(n.getTag());
        for (Map.Entry<String, String> e : n.getAttrs().entrySet()) {
            sb.append(' ').append(e.getKey()).append("=\"").append(e.getValue()).append('"');
        }
        sb.append('>');
        for (Object c : n.getContent()) {
            if (c instanceof String) sb.append((String) c);
            else if (c instanceof ShimNode) sb.append(serialize((ShimNode) c));
        }
        if (!HtmlDom.isVoidTag(n.getTag())) sb.append("</").append(n.getTag()).append('>');
        return sb.toString();
    }

    @Override
    public String toString() {
        return outerHtml();
    }
}
