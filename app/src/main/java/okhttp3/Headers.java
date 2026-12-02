package okhttp3;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
