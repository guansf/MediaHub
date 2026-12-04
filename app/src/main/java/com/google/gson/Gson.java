package com.google.gson;

import com.example.mediahub.core.shim.GsonTree;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.List;
import java.util.Map;

/**
 * gson 垫片主入口。只支持 Map / List / 基本类型 / JsonElement 树。
 *
 * 不支持 POJO 反序列化是刻意的边界：要实现它得连 TypeToken、泛型擦除、
 * @SerializedName、字段可见性一起做，而采集站爬虫几乎全部走 JsonParser 手动取字段。
 * 遇到 POJO 时明确抛异常并点名类型，比悄悄返回空对象好排查得多。
 */
public class Gson {

    @SuppressWarnings("unchecked")
    public <T> T fromJson(String json, Class<T> cls) {
        Object v = GsonTree.parse(json);
        if (cls == null || cls == Object.class) return (T) v;
        if (cls == JsonElement.class) return (T) new JsonElement(v);
        if (cls == JsonObject.class) return (T) new JsonObject(GsonTree.asMap(v));
        if (cls == JsonArray.class) return (T) new JsonArray(GsonTree.asList(v));
        if (cls == Map.class) return (T) GsonTree.asMap(v);
        if (cls == List.class) return (T) GsonTree.asList(v);
        if (cls == String.class) return (T) GsonTree.string(v);
        if (cls == Integer.class || cls == int.class) return (T) Integer.valueOf(GsonTree.asInt(v));
        if (cls == Long.class || cls == long.class) return (T) Long.valueOf(GsonTree.asLong(v));
        if (cls == Boolean.class || cls == boolean.class) return (T) Boolean.valueOf(GsonTree.bool(v));
        if (cls == Double.class || cls == double.class) {
            return (T) Double.valueOf(v instanceof Number ? ((Number) v).doubleValue() : 0d);
        }
        // 走到这里就是 POJO：交给反射绑定器。
        Object bound = PojoBinder.bindClass(v, cls);
        if (bound != null) return (T) bound;
        // 空输入/空响应：真实 gson 返回 null，调用方自己判空。
        // 这里若抛异常，爬虫的 <clinit> 会直接失败，整个站点在该进程内永久不可用 ——
        // 一个空响应不该有这种杀伤力。
        if (v == null) return null;
        throw new JsonParseException(
                "gson 垫片无法构造该类型：" + cls.getName() + "（原始值 " + v.getClass().getSimpleName() + "）");
    }

    @SuppressWarnings("unchecked")
    public <T> T fromJson(String json, Type type) {
        if (type instanceof Class) return fromJson(json, (Class<T>) type);
        Object v = GsonTree.parse(json);
        if (type instanceof ParameterizedType) {
            Type raw = ((ParameterizedType) type).getRawType();
            if (raw == Map.class) return (T) GsonTree.asMap(v);
            if (raw == List.class) return (T) GsonTree.asList(v);
        }
        // List<Bean> / Map<String, Bean> 这类带实参的类型
        return (T) PojoBinder.bind(v, type);
    }

    public String toJson(Object src) {
        if (src instanceof JsonElement) return src.toString();
        return GsonTree.serialize(src);
    }

    @SuppressWarnings("unchecked")
    public <T> T fromJson(java.io.Reader reader, Class<T> cls) throws java.io.IOException {
        StringBuilder sb = new StringBuilder();
        char[] buf = new char[4096];
        int n;
        while ((n = reader.read(buf)) >= 0) sb.append(buf, 0, n);
        return fromJson(sb.toString(), cls);
    }

    public void toJson(Object src, Appendable writer) {
        try {
            writer.append(toJson(src));
        } catch (java.io.IOException e) {
            throw new JsonParseException("写入失败：" + e.getMessage(), e);
        }
    }
}
