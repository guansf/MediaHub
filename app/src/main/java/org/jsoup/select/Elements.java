package org.jsoup.select;

import com.example.mediahub.core.shim.ShimNode;
import org.jsoup.nodes.Element;
import java.util.ArrayList;
import java.util.List;

/** jsoup 的选择结果集合，爬虫最常调用的是 eachText / attr。 */
public class Elements extends ArrayList<Element> {

    public Elements() {}

    public Elements(List<ShimNode> nodes) {
        for (ShimNode n : nodes) add(new Element(n));
    }

    public String text() {
        StringBuilder sb = new StringBuilder();
        for (Element e : this) {
            String t = e.text();
            if (t.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(t);
        }
        return sb.toString();
    }

    public List<String> eachText() {
        List<String> out = new ArrayList<>();
        for (Element e : this) out.add(e.text());
        return out;
    }

    public String attr(String key) {
        return isEmpty() ? "" : get(0).attr(key);
    }

    public List<String> eachAttr(String key) {
        List<String> out = new ArrayList<>();
        for (Element e : this) out.add(e.attr(key));
        return out;
    }

    public Elements select(String css) {
        Elements out = new Elements();
        for (Element e : this) out.addAll(e.select(css));
        return out;
    }

    public Element first() {
        return isEmpty() ? null : get(0);
    }

    public Element last() {
        return isEmpty() ? null : get(size() - 1);
    }

    public boolean hasText() {
        return !text().isEmpty();
    }
}
