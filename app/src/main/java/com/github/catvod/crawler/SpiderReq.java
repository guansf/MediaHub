package com.github.catvod.crawler;

import com.example.mediahub.core.dynamic.SpiderNetBridge;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Map;

/**
 * catvod 的 HTTP 工具（兼容垫片）。
 *
 * jar 里的接口逻辑全靠它发请求，而宿主不允许 jar 自己开 socket，所以这里把请求
 * 一律转给 {@link SpiderNetBridge}：请求会经过宿主的 UA、超时、异常归一与日志，
 * 换源/断网时也能一次性掐断，不会留下脚本自己的连接池。
 *
 * 三个方法都按 catvod 的精确签名保留（{@code post} 同时有 Map 和 String 两种第三参数），
 * 因为 jar 是运行时按签名找方法的，少一个就是 NoSuchMethodError。
 */
public class SpiderReq {

    private static final String FORM = "application/x-www-form-urlencoded";

    /** GET，params 拼到 query。 */
    public static SpiderReqResult get(String url, Map<String, String> headers, Map<String, String> params) {
        String full = appendQuery(url, params);
        return exec(full, "GET", headers, null, FORM);
    }

    /** POST 表单（最常见的采集站搜索方式）。 */
    public static SpiderReqResult post(String url, Map<String, String> headers, Map<String, String> params) {
        return exec(url, "POST", headers, toForm(params), FORM);
    }

    /** POST 原始 body（JSON 接口用）。 */
    public static SpiderReqResult post(String url, Map<String, String> headers, String body) {
        return exec(url, "POST", headers, body == null ? "" : body, "application/json");
    }

    public static SpiderReqResult postJson(String url, Map<String, String> headers, String json) {
        return post(url, headers, json);
    }

    private static SpiderReqResult exec(String url, String method, Map<String, String> headers,
                                        String body, String contentType) {
        Map<String, String> h = headers == null ? new HashMap<String, String>() : headers;
        try {
            String content = "GET".equals(method)
                    ? SpiderNetBridge.req(url, h)
                    : SpiderNetBridge.post(url, h, body == null ? "" : body, contentType);
            SpiderDebug.log("SpiderReq", method + " " + url + " -> " + (content == null ? 0 : content.length()) + " chars");
            SpiderReqResult result = new SpiderReqResult(content, url, h);
            result.setCode(200);
            return result;
        } catch (Throwable e) {
            // catvod 的行为是「失败返回空内容」而不是抛异常：jar 里大量代码不写 try/catch，
            // 这里抛出去会让整个接口动作炸掉，而降级成空内容至少能让上层走空列表分支。
            SpiderDebug.log("SpiderReq", method + " FAILED " + url + " : " + e);
            SpiderReqResult result = new SpiderReqResult("", url, h);
            result.setCode(500);
            return result;
        }
    }

    private static String appendQuery(String url, Map<String, String> params) {
        if (params == null || params.isEmpty()) return url;
        String q = toForm(params);
        if (q.isEmpty()) return url;
        return url + (url.indexOf('?') >= 0 ? "&" : "?") + q;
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
