package com.google.gson;

import com.example.mediahub.core.shim.GsonTree;
import com.google.gson.annotations.SerializedName;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * gson 垫片的 POJO 绑定器。
 *
 * <p>为什么必须做：TVBox 生态的爬虫几乎都会定义一批数据传输类，然后
 * `new Gson().fromJson(body, ConfigBean.class)` 直接映射。只支持 Map / List 的垫片
 * 在这些站点上表现为静态初始化就炸：
 * <pre>
 * ExceptionInInitializerError
 * Caused by: JsonParseException: gson 垫片不支持 POJO 反序列化：...ConfigBean
 * </pre>
 * 而且 `&lt;clinit&gt;` 失败是**不可恢复**的 —— 同一个类之后每次引用都直接抛错，
 * 整个站点在这一进程里彻底废掉。
 *
 * <p>实现边界（够覆盖爬虫实际用法即可）：
 * <ul>
 *   <li>字段名匹配 + {@code @SerializedName} 覆盖名</li>
 *   <li>父子类字段都取，跳过 static / transient / synthetic</li>
 *   <li>基本类型、String、枚举、数组、List / Set / Map（含泛型实参）</li>
 *   <li>嵌套 POJO 递归绑定</li>
 *   <li>无参构造优先；没有就用 Unsafe 分配实例（爬虫里常见只有带参构造的 Bean）</li>
 * </ul>
 */
final class PojoBinder {

    private PojoBinder() {
    }

    /** 按目标类型绑定；type 可能是 Class，也可能是 List&lt;X&gt; 这类带实参的 Type。 */
    static Object bind(Object value, Type type) {
        if (value == null) return null;
        if (type instanceof Class<?>) return bindClass(value, (Class<?>) type);
        if (type instanceof ParameterizedType) {
            ParameterizedType pt = (ParameterizedType) type;
            Type rawType = pt.getRawType();
            Type[] args = pt.getActualTypeArguments();
            if (!(rawType instanceof Class<?>)) return value;
            Class<?> raw = (Class<?>) rawType;

            if (Collection.class.isAssignableFrom(raw)) {
                List<Object> list = new ArrayList<>();
                Type itemType = args.length > 0 ? args[0] : Object.class;
                for (Object item : GsonTree.asList(value)) list.add(bind(item, itemType));
                if (Set.class.isAssignableFrom(raw)) return new LinkedHashSet<>(list);
                return list;
            }
            if (Map.class.isAssignableFrom(raw)) {
                Map<String, Object> src = GsonTree.asMap(value);
                Map<Object, Object> out = new LinkedHashMap<>();
                Type valueType = args.length > 1 ? args[1] : Object.class;
                for (Map.Entry<String, Object> e : src.entrySet()) {
                    out.put(e.getKey(), bind(e.getValue(), valueType));
                }
                return out;
            }
            return bindClass(value, raw);
        }
        return value;
    }

    static Object bindClass(Object value, Class<?> cls) {
        if (value == null) return null;
        if (cls == Object.class) return value;
        if (cls == String.class) return GsonTree.string(value);
        if (cls == int.class || cls == Integer.class) return GsonTree.asInt(value);
        if (cls == long.class || cls == Long.class) return GsonTree.asLong(value);
        if (cls == boolean.class || cls == Boolean.class) return GsonTree.bool(value);
        if (cls == double.class || cls == Double.class) return toNumber(value).doubleValue();
        if (cls == float.class || cls == Float.class) return toNumber(value).floatValue();
        if (cls == short.class || cls == Short.class) return toNumber(value).shortValue();
        if (cls == byte.class || cls == Byte.class) return toNumber(value).byteValue();
        if (cls == char.class || cls == Character.class) {
            String s = GsonTree.string(value);
            return s.isEmpty() ? '\0' : s.charAt(0);
        }
        if (cls == JsonElement.class) return new JsonElement(value);
        if (cls == JsonObject.class) return new JsonObject(GsonTree.asMap(value));
        if (cls == JsonArray.class) return new JsonArray(GsonTree.asList(value));
        if (cls.isEnum()) {
            String name = GsonTree.string(value);
            for (Object constant : cls.getEnumConstants()) {
                if (((Enum<?>) constant).name().equals(name)) return constant;
            }
            return null;
        }
        if (cls.isArray()) {
            List<Object> list = GsonTree.asList(value);
            Object array = Array.newInstance(cls.getComponentType(), list.size());
            for (int i = 0; i < list.size(); i++) {
                Array.set(array, i, bind(list.get(i), cls.getComponentType()));
            }
            return array;
        }
        if (Map.class.isAssignableFrom(cls)) return GsonTree.asMap(value);
        if (Collection.class.isAssignableFrom(cls)) return GsonTree.asList(value);
        return bindPojo(value, cls);
    }

    private static Object bindPojo(Object value, Class<?> cls) {
        Map<String, Object> map = GsonTree.asMap(value);
        if (map.isEmpty()) return newInstance(cls);
        Object target = newInstance(cls);
        if (target == null) return null;
        for (Field field : fieldsOf(cls)) {
            String key = keyOf(field);
            if (!map.containsKey(key)) continue;
            try {
                field.set(target, bind(map.get(key), field.getGenericType()));
            } catch (Throwable ignored) {
                // 单个字段绑不上不该毁掉整个对象：爬虫里常有 类型声明与真实数据不一致 的字段，
                // 真实 gson 会尽力转，我们保持 null 让它继续跑。
            }
        }
        return target;
    }

    private static List<Field> fieldsOf(Class<?> cls) {
        List<Field> out = new ArrayList<>();
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                int modifiers = field.getModifiers();
                if (Modifier.isStatic(modifiers) || Modifier.isTransient(modifiers)) continue;
                if (field.isSynthetic()) continue;
                field.setAccessible(true);
                out.add(field);
            }
        }
        return out;
    }

    private static String keyOf(Field field) {
        SerializedName annotation = field.getAnnotation(SerializedName.class);
        if (annotation != null && annotation.value() != null && !annotation.value().isEmpty()) {
            return annotation.value();
        }
        return field.getName();
    }

    private static Object newInstance(Class<?> cls) {
        Throwable ctorError = null;
        try {
            Constructor<?> constructor = cls.getDeclaredConstructor();
            constructor.setAccessible(true);
            return constructor.newInstance();
        } catch (Throwable t) {
            // 没有无参构造是常态（Bean 只有带参构造），走 Unsafe 分配
            ctorError = t;
        }
        try {
            Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
            Field field = unsafeClass.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            Object unsafe = field.get(null);
            return unsafeClass.getMethod("allocateInstance", Class.class).invoke(unsafe, cls);
        } catch (Throwable t) {
            // 两条路都断时必须把原因带出来：只报「无法构造该类型」的话，
            // 到底是构造器签名不对、还是类被卸载，现场完全看不出来。
            throw new JsonParseException(
                    "无法实例化 " + cls.getName()
                            + "：构造=" + describe(ctorError)
                            + "，unsafe=" + describe(t));
        }
    }

    private static String describe(Throwable t) {
        if (t == null) return "（无）";
        Throwable cause = t.getCause() != null ? t.getCause() : t;
        return cause.getClass().getSimpleName() + ": " + cause.getMessage();
    }

    private static Number toNumber(Object value) {
        if (value instanceof Number) return (Number) value;
        if (value instanceof Boolean) return ((Boolean) value) ? 1 : 0;
        String text = GsonTree.string(value).trim();
        try {
            return text.indexOf('.') >= 0 ? Double.valueOf(text) : Long.valueOf(text);
        } catch (Throwable ignored) {
            return 0;
        }
    }
}
