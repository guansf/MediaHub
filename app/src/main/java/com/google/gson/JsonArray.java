package com.google.gson;

import com.example.mediahub.core.shim.GsonTree;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

public class JsonArray extends JsonElement implements Iterable<JsonElement> {

    public JsonArray() {
        this(new ArrayList<Object>());
    }

    public JsonArray(List<Object> list) {
        super(list);
    }

    public int size() {
        return GsonTree.asList(raw()).size();
    }

    public JsonElement get(int index) {
        Object v = GsonTree.at(raw(), index);
        return v == null ? JsonNull.INSTANCE : new JsonElement(v);
    }

    public List<JsonElement> asList() {
        List<JsonElement> out = new ArrayList<>();
        for (Object v : GsonTree.asList(raw())) out.add(v == null ? JsonNull.INSTANCE : new JsonElement(v));
        return out;
    }

    @SuppressWarnings("unchecked")
    public void add(JsonElement element) {
        ((List<Object>) raw()).add(element == null ? null : element.raw());
    }

    @Override
    public Iterator<JsonElement> iterator() {
        return asList().iterator();
    }
}
