package com.google.gson;

import com.example.mediahub.core.shim.GsonTree;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

public class JsonObject extends JsonElement {

    public JsonObject() {
        this(new LinkedHashMap<String, Object>());
    }

    public JsonObject(Map<String, Object> map) {
        super(map);
    }

    public JsonElement get(String key) {
        Object v = GsonTree.get(raw(), key);
        return v == null ? null : new JsonElement(v);
    }

    public String getAsString(String key) {
        return GsonTree.string(GsonTree.get(raw(), key));
    }

    public int getAsInt(String key) {
        return GsonTree.asInt(GsonTree.get(raw(), key));
    }

    public boolean getAsBoolean(String key) {
        return GsonTree.bool(GsonTree.get(raw(), key));
    }

    public JsonObject getAsJsonObject(String key) {
        Object v = GsonTree.get(raw(), key);
        return v == null ? null : new JsonObject(GsonTree.asMap(v));
    }

    public JsonArray getAsJsonArray(String key) {
        Object v = GsonTree.get(raw(), key);
        return v == null ? null : new JsonArray(GsonTree.asList(v));
    }

    public boolean has(String key) {
        return GsonTree.has(raw(), key);
    }

    public int size() {
        return GsonTree.asMap(raw()).size();
    }

    public Set<String> keySet() {
        return GsonTree.asMap(raw()).keySet();
    }

    public Set<Map.Entry<String, JsonElement>> entrySet() {
        Set<Map.Entry<String, JsonElement>> out = new LinkedHashSet<>();
        for (Map.Entry<String, Object> e : GsonTree.asMap(raw()).entrySet()) {
            out.add(new java.util.AbstractMap.SimpleEntry<>(e.getKey(), new JsonElement(e.getValue())));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    public void add(String key, JsonElement element) {
        ((Map<String, Object>) raw()).put(key, element == null ? null : element.raw());
    }

    @SuppressWarnings("unchecked")
    public void addProperty(String key, String value) {
        ((Map<String, Object>) raw()).put(key, value);
    }

    @SuppressWarnings("unchecked")
    public void addProperty(String key, Number value) {
        ((Map<String, Object>) raw()).put(key, value);
    }

    @SuppressWarnings("unchecked")
    public void addProperty(String key, Boolean value) {
        ((Map<String, Object>) raw()).put(key, value);
    }
}
