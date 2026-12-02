package com.example.mediahub.spider;

import android.content.Context;

import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.crawler.SpiderReq;
import com.github.catvod.crawler.SpiderReqResult;
import com.github.catvod.net.OkHttp;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 演示用 catvod 爬虫：一个「完全按 TVBox 生态规矩写」的 jar。
 *
 * <p>关键点：它 {@code extends com.github.catvod.crawler.Spider}，而这个基类
 * <b>不打包在 jar 里</b> —— 由宿主的兼容垫片提供。所以它能跑通就同时证明了三件事：
 * <ol>
 *   <li>jar 里的类能从父 ClassLoader 解析到宿主 dex 里的 catvod 基类（否则 NoClassDefFoundError）</li>
 *   <li>方法签名逐一比对通过（差一个参数类型，override 就失效、调用落到基类空实现，表现为空片单）</li>
 *   <li>jar 用 catvod 的 HTTP 工具（SpiderReq / OkHttp）能真正把请求发出去</li>
 * </ol>
 *
 * <p>编译期它对着宿主 app 模块里的垫片源码编译（见 tools/build_demo_jar.sh 的 -sourcepath），
 * 所以「编译期契约」和「运行期契约」是同一份代码，不会出现两边各写一遍然后签名漂移。
 */
public class CatVodDemoSpider extends Spider {

    private static final String DEFAULT_API = "https://api.ffzyapi.com/api.php/provide/vod/";
    private static final String UA = "MediaHub-CatVod/1.0";

    private String api = DEFAULT_API;
    private String postEcho = "";
    private Context context;
    private int homeCalls = 0;
    private int searchCalls = 0;

    /** catvod 特有：jar 能拿到 Android Context（做缓存目录、资源、Toast 都靠它）。 */
    @Override
    public void init(Context context, String extend) {
        this.context = context;
        String ext = extend == null ? "" : extend;
        for (String token : ext.split("&")) {
            if (token.startsWith("api=")) {
                api = token.substring(4);
            } else if (token.startsWith("post=")) {
                postEcho = token.substring(5);
            }
        }
        SpiderDebug.log("CatVodDemo", "init context="
                + (context == null ? "null" : context.getClass().getName())
                + " api=" + api + " postEcho=" + (postEcho.isEmpty() ? "（无）" : postEcho));
        postSelfCheck();
    }

    @Override
    public String homeContent(boolean filter) {
        homeCalls++;
        SpiderDebug.log("CatVodDemo", "homeContent filter=" + filter + " call=" + homeCalls);
        return SpiderReq.get(withQuery("ac=videolist&pg=1"), headers(), null).getContent();
    }

    @Override
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) {
        SpiderDebug.log("CatVodDemo", "categoryContent tid=" + tid + " pg=" + pg
                + " extend=" + (extend == null ? 0 : extend.size()));
        return SpiderReq.get(withQuery("ac=videolist&t=" + enc(tid) + "&pg=" + pg), headers(), null).getContent();
    }

    @Override
    public String detailContent(List<String> ids) {
        if (ids == null || ids.isEmpty()) return "";
        SpiderDebug.log("CatVodDemo", "detailContent ids=" + ids.size() + " first=" + ids.get(0));
        return SpiderReq.get(withQuery("ac=detail&ids=" + enc(ids.get(0))), headers(), null).getContent();
    }

    /** 搜索走 OkHttp 垫片，验证 catvod 的第二条网络入口，而不是只有 SpiderReq 能通。 */
    @Override
    public String searchContent(String key, boolean quick) {
        searchCalls++;
        String url = withQuery("wd=" + enc(key) + "&ac=detail");
        String content = OkHttp.string(url, headers());
        SpiderDebug.log("CatVodDemo", "searchContent key=" + key + " quick=" + quick
                + " call=" + searchCalls + " chars=" + (content == null ? 0 : content.length()));
        return content;
    }

    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) {
        int flags = vipFlags == null ? 0 : vipFlags.size();
        SpiderDebug.log("CatVodDemo", "playerContent flag=" + flag + " vipFlags=" + flags);
        // 老式 header 写法（`"header":"K=V&K=V"`），用来验证映射器两种格式都认
        return "{\"parse\":0,\"url\":\"" + esc(id) + "\",\"header\":\"User-Agent=" + UA + "\","
                + "\"title\":\"catvod flag=" + esc(flag) + " vip=" + flags + "\"}";
    }

    /** catvod 的 isVideoFormat：这里只做演示，真实 jar 用正则判直链。 */
    @Override
    public boolean isVideoFormat(String url) {
        return url != null && (url.endsWith(".m3u8") || url.endsWith(".mp4"));
    }

    /**
     * POST 自检：往宿主的回环端点提交一次表单，验证「表单 POST 真的发出去了」。
     *
     * 为什么单独验：采集站的搜索是表单 POST，只有 GET 的话片单能出、搜索恒空，
     * 而这种缺陷在本地 mock 上完全暴露不出来。失败只记日志，不能让 init 炸掉整个源。
     */
    private void postSelfCheck() {
        if (postEcho.isEmpty()) return;
        try {
            Map<String, String> form = new LinkedHashMap<String, String>();
            form.put("wd", "测试");
            form.put("ac", "detail");
            SpiderReqResult res = SpiderReq.post(postEcho, headers(), form);
            SpiderDebug.log("CatVodDemo", "post self-check code=" + res.getCode()
                    + " content=" + res.getContent());
        } catch (Throwable e) {
            SpiderDebug.log("CatVodDemo", "post self-check failed: " + e);
        }
    }

    private HashMap<String, String> headers() {
        HashMap<String, String> h = new HashMap<String, String>();
        h.put("User-Agent", UA);
        h.put("Referer", api);
        return h;
    }

    private String withQuery(String query) {
        return api + (api.indexOf('?') >= 0 ? "&" : "?") + query;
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
