package com.google.gson;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;

public class TypeToken<T> {
    protected TypeToken() {}

    public Type getType() {
        Type superclass = getClass().getGenericSuperclass();
        if (superclass instanceof ParameterizedType) {
            return ((ParameterizedType) superclass).getActualTypeArguments()[0];
        }
        return Object.class;
    }

    @SuppressWarnings("unchecked")
    public static <T> TypeToken<T> get(Class<T> cls) {
        return new TypeToken<T>() {
            @Override public Type getType() { return cls; }
        };
    }
}
