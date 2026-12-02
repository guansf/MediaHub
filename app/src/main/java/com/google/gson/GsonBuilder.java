package com.google.gson;

/** 常用 builder 方法都接受，但输出策略只有一种 —— 垫片的意义是让 jar 跑起来。 */
public class GsonBuilder {
    public GsonBuilder serializeNulls() { return this; }
    public GsonBuilder disableHtmlEscaping() { return this; }
    public GsonBuilder setPrettyPrinting() { return this; }
    public GsonBuilder setLenient() { return this; }
    public GsonBuilder setDateFormat(String pattern) { return this; }
    public Gson create() { return new Gson(); }
}
