package com.google.gson;

public class JsonPrimitive extends JsonElement {
    public JsonPrimitive(String value) { super(value); }
    public JsonPrimitive(Number value) { super(value); }
    public JsonPrimitive(Boolean value) { super(value); }
}
