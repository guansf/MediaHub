package okhttp3;

import java.util.ArrayList;
import java.util.List;

/** okhttp3 垫片：FormBody。POST 表单请求，需要能吐出纯文本 body 供桥接层发送。 */
public class FormBody extends RequestBody {
    private final List<String> names = new ArrayList<>();
    private final List<String> values = new ArrayList<>();

    private FormBody() {}

    public int size() { return names.size(); }
    public String name(int index) { return names.get(index); }
    public String value(int index) { return values.get(index); }
    public String encodedName(int index) { return names.get(index); }
    public String encodedValue(int index) { return values.get(index); }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) sb.append('&');
            sb.append(names.get(i)).append('=').append(values.get(i));
        }
        return sb.toString();
    }

    public static class Builder {
        private final List<String> names = new ArrayList<>();
        private final List<String> values = new ArrayList<>();

        public Builder add(String name, String value) {
            names.add(name);
            values.add(value);
            return this;
        }

        public Builder addEncoded(String name, String value) {
            return add(name, value);
        }

        public FormBody build() {
            FormBody body = new FormBody();
            body.names.addAll(names);
            body.values.addAll(values);
            return body;
        }
    }
}
