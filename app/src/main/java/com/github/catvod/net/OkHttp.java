package com.github.catvod.net;

import com.example.mediahub.core.dynamic.SpiderNetBridge;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Map;

/**
 * catvod 的 OkHttp 工具（兼容垫片）。
 *
 * 真实 catvod 这里包的是真 okhttp3，返回 {@code okhttp3.Response}，jar 里直接
 * {@code OkHttp.string(url)} 拿字符串是最常见的用法，所以先只把
 * <b>返回 String 的那几个</b>垫上，请求同样转给 {@link SpiderNetBridge}。
 *
 * 明确不支持（调用会 NoClassDefFoundError，报错信息会指向 okhttp3）：
 * {@code OkHttp.client()}、{@code OkHttp.newCall(Request)}、{@code OkHttp.newCall(Request, tag)}
 * —— 它们返回/接收 okhttp3 类型，没有真依赖就垫不出来。用这些方法的 jar 需要宿主引入 okhttp。
 */
public class OkHttp {

    public static String string(String url) {
        return string(url, null, null);
    }

    public static String string(String url, Map<String, String> headers) {
        return string(url, headers, null);
    }

    /** params 作为 query 拼接（catvod 里这个重载就是「带参数的 GET」）。 */
    public static String string(String url, Map<String, String> headers, Map<String, String> params) {
        String full = url + (params == null || params.isEmpty() ? "" : (url.indexOf('?') >= 0 ? "&" : "?") + toForm(params));
        try {
            return SpiderNetBridge.req(full, headers == null ? new HashMap<String, String>() : headers);
        } catch (Throwable e) {
            // 与 catvod 一致：失败返回空串，由 jar 自己判空
            return "";
        }
    }

    /** 表单 POST。真实 catvod 用 OkHttp.post(...)，签名保持一样。 */
    public static String post(String url, Map<String, String> headers, Map<String, String> params) {
        try {
            return SpiderNetBridge.post(
                    url,
                    headers == null ? new HashMap<String, String>() : headers,
                    toForm(params),
                    "application/x-www-form-urlencoded");
        } catch (Throwable e) {
            return "";
        }
    }

    private static String toForm(Map<String, String> params) {
        if (params == null || params.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(enc(e.getKey())).append('=').append(enc(e.getValue()));
        }
        return sb.toString();
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return "";
        }
    }
}
