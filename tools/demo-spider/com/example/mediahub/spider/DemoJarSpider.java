package com.example.mediahub.spider;

import com.example.mediahub.core.dynamic.DynamicSpiderAbi;
import com.example.mediahub.core.dynamic.SpiderNetBridge;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;

/**
 * 演示用 JAR 爬虫：编译成 dex 打进 apk 的 assets，运行时由 DexClassLoader 动态加载。
 *
 * 这个类不存在于 app 的编译期，只依赖 core 里两个公开契约：
 * - DynamicSpiderAbi：宿主调用的方法签名
 * - SpiderNetBridge.req：回到宿主网络层的唯一出口
 *
 * 所以它能证明三件事：dex 能被加载、类能被实例化并转成接口、静态桥能被跨 classloader 解析。
 */
public class DemoJarSpider implements DynamicSpiderAbi {

    private String api = "https://api.ffzyapi.com/api.php/provide/vod/";
    private String ua = "MediaHub-JAR/1.0";
    private int callCount = 0;

    @Override
    public void init(String ext) {
        String e = ext == null ? "" : ext;
        int i = e.indexOf("api=");
        if (i >= 0) {
            String rest = e.substring(i + 4);
            int amp = rest.indexOf('&');
            api = amp >= 0 ? rest.substring(0, amp) : rest;
        }
    }

    @Override
    public String home() {
        callCount++;
        return fetch("ac=videolist&pg=1");
    }

    @Override
    public String category(String tid, int page) {
        callCount++;
        return fetch("ac=videolist&t=" + enc(tid) + "&pg=" + page);
    }

    @Override
    public String search(String keyword) {
        callCount++;
        return fetch("wd=" + enc(keyword) + "&ac=detail");
    }

    @Override
    public String detail(String id) {
        callCount++;
        return fetch("ac=detail&ids=" + enc(id));
    }

    @Override
    public String player(String flag, String url) {
        callCount++;
        return "{\"url\":\"" + esc(url) + "\",\"parse\":0,\"headers\":{\"User-Agent\":\"" + ua + "\"},"
                + "\"title\":\"jar-calls-" + callCount + "\"}";
    }

    private String fetch(String params) {
        String sep = api.indexOf('?') >= 0 ? "&" : "?";
        return SpiderNetBridge.req(api + sep + params, "{\"User-Agent\":\"" + ua + "\"}");
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return "";
        }
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
