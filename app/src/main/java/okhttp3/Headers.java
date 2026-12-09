package okhttp3;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class Headers implements Iterable<Map.Entry<String, String>> {
    private final Map<String, String> values;

    Headers(Map<String, String> values) {
        this.values = new LinkedHashMap<>(values);
    }

    public String get(String name) {
        for (Map.Entry<String, String> e : values.entrySet()) {
            if (e.getKey().equalsIgnoreCase(name)) return e.getValue();
        }
        return null;
    }

    public String get(String name, String defaultValue) {
        String v = get(name);
        return v == null ? defaultValue : v;
    }

    public List<String> values(String name) {
        List<String> out = new ArrayList<>();
        String v = get(name);
        if (v != null) out.add(v);
        return out;
    }

    public int size() {
        return values.size();
    }

    /**
     * okhttp3 真实 API：按名字分组，名字统一转小写。
     *
     * <p>catvod 系爬虫大量用它把响应头转成 {@code Map<String, List<String>>}，
     * 例如读 'content-type' / 'location'。缺这个方法时爬虫在 homeContent 里
     * 直接抛 NoSuchMethodError，表现是「配置加载成功、片单却是 0 条」——
     * 真机实测王二小的 csp_AiNewGuanYingGuard 就卡在这里。
     */
    public Map<String, List<String>> toMultimap() {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : values.entrySet()) {
            String name = e.getKey().toLowerCase(Locale.US);
            List<String> list = out.get(name);
            if (list == null) {
                list = new ArrayList<>();
                out.put(name, list);
            }
            list.add(e.getValue());
        }
        return out;
    }

    /** 真实 okhttp3 里 toMultimap 依赖这两个按下标取值的方法，爬虫偶尔也直接用。 */
    public String name(int index) {
        if (index < 0 || index >= values.size()) {
            throw new IndexOutOfBoundsException("index=" + index);
        }
        int i = 0;
        for (String key : values.keySet()) {
            if (i++ == index) return key;
        }
        return null;
    }

    public String value(int index) {
        if (index < 0 || index >= values.size()) {
            throw new IndexOutOfBoundsException("index=" + index);
        }
        int i = 0;
        for (String v : values.values()) {
            if (i++ == index) return v;
        }
        return null;
    }

    public Set<String> names() {
        return new LinkedHashSet<>(values.keySet());
    }

    public Map<String, String> toMap() {
        return new LinkedHashMap<>(values);
    }

    @Override
    public Iterator<Map.Entry<String, String>> iterator() {
        return values.entrySet().iterator();
    }

    public static class Builder {
        private final Map<String, String> values = new LinkedHashMap<>();

        public Builder add(String name, String value) {
            values.put(name, value);
            return this;
        }

        public Builder set(String name, String value) {
            values.put(name, value);
            return this;
        }

        public Builder removeAll(String name) {
            values.keySet().removeIf(k -> k.equalsIgnoreCase(name));
            return this;
        }

        public Headers build() {
            return new Headers(values);
        }
    }
}
