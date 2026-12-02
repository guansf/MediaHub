package com.google.gson;

import com.example.mediahub.core.shim.GsonTree;

/** gson 垫片的元素基类，底层是一棵 Map/List 树。 */
public class JsonElement {
    protected final Object value;

    public JsonElement(Object value) {
        this.value = value;
    }

    protected Object raw() {
        return value;
    }

    public String getAsString() {
        return GsonTree.string(value);
    }

    public int getAsInt() {
        return GsonTree.asInt(value);
    }

    public long getAsLong() {
        return GsonTree.asLong(value);
    }

    public double getAsDouble() {
        return value instanceof Number ? ((Number) value).doubleValue() : 0d;
    }

    public boolean getAsBoolean() {
        return GsonTree.bool(value);
    }

    public JsonObject getAsJsonObject() {
        return new JsonObject(GsonTree.asMap(value));
    }

    public JsonArray getAsJsonArray() {
        return new JsonArray(GsonTree.asList(value));
    }

    public JsonPrimitive getAsJsonPrimitive() {
        return new JsonPrimitive(getAsString());
    }

    public boolean isJsonNull() {
        return GsonTree.isNull(value);
    }

    public boolean isJsonObject() {
        return value instanceof java.util.Map;
    }

    public boolean isJsonArray() {
        return value instanceof java.util.List;
    }

    public boolean isJsonPrimitive() {
        return value instanceof String || value instanceof Number || value instanceof Boolean;
    }

    @Override
    public String toString() {
        return GsonTree.serialize(value);
    }
}
