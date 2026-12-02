package com.google.gson;

import com.example.mediahub.core.shim.GsonTree;

public final class JsonParser {

    public static JsonElement parseString(String json) {
        return new JsonElement(GsonTree.parse(json));
    }

    /** 老版本 gson 的入口，很多采集站爬虫还在用。 */
    public static JsonElement parse(String json) {
        return parseString(json);
    }

    public JsonElement fromJson(String json) {
        return parseString(json);
    }
}
