package com.github.catvod.crawler;

import java.util.HashMap;
import java.util.Map;

/**
 * catvod 的 HTTP 返回包装。
 *
 * 字段刻意同时给 public 与 getter/setter：不同版本的 jar 这两种访问方式都有，
 * 少一种就是 NoSuchFieldError / NoSuchMethodError，而报错信息根本看不出缺的是哪个。
 */
public class SpiderReqResult {

    public String content;
    public String url;
    public Map<String, String> headers;
    public Map<String, String> cookie;
    public int code = 200;

    public SpiderReqResult() {
        this("", "", new HashMap<String, String>());
    }

    public SpiderReqResult(String content, String url, Map<String, String> headers) {
        this.content = content == null ? "" : content;
        this.url = url == null ? "" : url;
        this.headers = headers == null ? new HashMap<String, String>() : headers;
        this.cookie = new HashMap<String, String>();
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public Map<String, String> getHeaders() {
        return headers;
    }

    public void setHeaders(Map<String, String> headers) {
        this.headers = headers;
    }

    public Map<String, String> getCookie() {
        return cookie;
    }

    public void setCookie(Map<String, String> cookie) {
        this.cookie = cookie;
    }

    public int getCode() {
        return code;
    }

    public void setCode(int code) {
        this.code = code;
    }
}
