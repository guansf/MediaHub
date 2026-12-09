package okhttp3;

import java.util.ArrayList;
import java.util.List;

/** okhttp3 垫片：MultipartBody。签名齐全即可，body 用占位串。 */
public class MultipartBody extends RequestBody {
    private final MediaType type;
    private final String boundary;
    private final List<String> parts = new ArrayList<>();

    private MultipartBody(MediaType type, String boundary) {
        this.type = type;
        this.boundary = boundary == null ? "----MediaHubBoundary" : boundary;
    }

    public String boundary() { return boundary; }
    public int size() { return parts.size(); }
    public MediaType type() { return type; }
    @Override public MediaType contentType() { return type; }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        for (String part : parts) sb.append("--").append(boundary).append('\n').append(part).append('\n');
        return sb.toString();
    }

    public static class Builder {
        private final MediaType type;
        private String boundary;
        private final List<String> parts = new ArrayList<>();

        public Builder(String boundary) { this(null, boundary); }
        public Builder(MediaType type) { this(type, null); }
        public Builder(MediaType type, String boundary) {
            this.type = type;
            this.boundary = boundary;
        }

        public Builder addPart(RequestBody body) {
            parts.add(body == null ? "" : body.toString());
            return this;
        }

        public Builder addPart(Headers headers, RequestBody body) {
            return addPart(body);
        }

        public Builder addFormDataPart(String name, String value) {
            parts.add(name + "=" + value);
            return this;
        }

        public Builder setType(MediaType type) { return this; }
        public Builder boundary(String boundary) { this.boundary = boundary; return this; }

        public MultipartBody build() {
            MultipartBody body = new MultipartBody(type, boundary);
            body.parts.addAll(parts);
            return body;
        }
    }
}
