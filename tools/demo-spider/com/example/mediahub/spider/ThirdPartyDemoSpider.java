package com.example.mediahub.spider;

import android.content.Context;
import android.util.Log;

import com.github.catvod.crawler.Spider;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.select.Elements;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 第三方垫片演练爬虫：一个 catvod 契约的 jar，但完全不碰宿主自己的 SpiderReq / OkHttp，
 * 只用 gson、jsoup、okhttp3 三个「生态里本来就该有的库」。
 *
 * <p>三条证据分别落在：
 * <ol>
 *   <li>okhttp3：`new OkHttpClient().newCall(request).execute()` 取回 JSON 与 HTML；</li>
 *   <li>gson：`JsonParser.parseString` 读 JSON、`Gson.toJson` 写回 catvod 结构；</li>
 *   <li>jsoup：`Jsoup.parse(...).select("ul.list li a.title").eachText()` 取片名。</li>
 * </ol>
 * jar 里一个垫片类都不打包，全部由 DexClassLoader 从宿主 dex 解析 —— 这正是
 * 真实 TVBox 生态爬虫的运行方式。
 */
public class ThirdPartyDemoSpider extends Spider {

    private static final String TAG = "MediaHub";
    private static final String UA = "MediaHub-ThirdParty/1.0";

    private String jsonUrl = "";
    private String htmlUrl = "";
    private String postUrl = "";
    private String playUrl = "";
    private int homeCalls = 0;

    /**
     * 直接继承宿主的 Spider 垫片，而不是复用 CatVodDemoSpider。
     *
     * 后者只存在于 catvod_spider.jar 里，不在宿主 APK 中 —— DexClassLoader 的
     * 父加载器看不到它，运行时就会因「找不到父类」让所有候选类全部 ClassNotFound。
     * 这正是真实生态 jar 的规矩：只能依赖宿主 dex 里确实有的类。
     */
    @Override
    public void init(Context context, String extend) {
        String ext = extend == null ? "" : extend;
        for (String token : ext.split("&")) {
            if (token.startsWith("json=")) jsonUrl = token.substring(5);
            else if (token.startsWith("html=")) htmlUrl = token.substring(5);
            else if (token.startsWith("post=")) postUrl = token.substring(5);
            else if (token.startsWith("play=")) playUrl = token.substring(5);
        }
        Log.i(TAG, "[CHECK] thirdparty init json=" + jsonUrl + " html=" + htmlUrl + " play=" + playUrl);
    }

    @Override
    public String homeContent(boolean filter) {
        homeCalls++;
        try {
            // okhttp3 垫片取数据
            String json = fetch(jsonUrl, "GET", null, null);
            String html = fetch(htmlUrl, "GET", null, null);

            // gson 垫片解析 JSON
            JsonArray list = JsonParser.parseString(json).getAsJsonObject().getAsJsonArray("list");

            // jsoup 垫片解析 HTML：用 HTML 里的片名覆盖 JSON 片名，界面上能直接看出它生效了
            Document doc = Jsoup.parse(html, htmlUrl);
            Elements titles = doc.select("ul.list li a.title");
            List<String> names = titles.eachText();
            Log.i(TAG, "[CHECK] thirdparty home gsonItems=" + list.size()
                    + " jsoupTitles=" + names.size() + " call=" + homeCalls);

            List<Object> items = new ArrayList<Object>();
            for (int i = 0; i < list.size(); i++) {
                JsonObject src = list.get(i).getAsJsonObject();
                Map<String, Object> item = new LinkedHashMap<String, Object>();
                item.put("vod_id", src.getAsString("vod_id"));
                item.put("vod_name", "Gson+Jsoup " + (i < names.size() ? names.get(i) : src.getAsString("vod_name")));
                item.put("vod_pic", "");
                item.put("vod_remarks", "第三方垫片");
                item.put("type_name", "垫片分类");
                items.add(item);
            }
            Map<String, Object> root = new LinkedHashMap<String, Object>();
            root.put("class", new ArrayList<Object>());
            root.put("list", items);
            // gson 垫片写回 catvod 结构
            return new Gson().toJson(root);
        } catch (Throwable e) {
            Log.e(TAG, "[CHECK] thirdparty home failed: " + e);
            return "{\"class\":[],\"list\":[]}";
        }
    }

    @Override
    public String detailContent(List<String> ids) {
        if (ids == null || ids.isEmpty()) return "";
        try {
            String json = fetch(jsonUrl, "GET", null, null);
            JsonArray list = JsonParser.parseString(json).getAsJsonObject().getAsJsonArray("list");
            String wanted = ids.get(0);
            String name = wanted;
            for (int i = 0; i < list.size(); i++) {
                JsonObject item = list.get(i).getAsJsonObject();
                if (wanted.equals(item.getAsString("vod_id"))) {
                    name = item.getAsString("vod_name");
                    break;
                }
            }
            String target = playUrl.isEmpty() ? wanted : playUrl;
            StringBuilder episodesA = new StringBuilder();
            StringBuilder episodesB = new StringBuilder();
            for (int i = 1; i <= 18; i++) {
                if (i > 1) { episodesA.append('#'); episodesB.append('#'); }
                episodesA.append("第").append(i).append("集$").append(target);
                episodesB.append("备线").append(i).append("$").append(target);
            }
            Map<String, Object> detail = new LinkedHashMap<String, Object>();
            detail.put("vod_id", wanted);
            detail.put("vod_name", name);
            detail.put("vod_content", "gson/jsoup/okhttp3 垫片详情页");
            detail.put("vod_play_from", "垫片线路$$$备用线路");
            detail.put("vod_play_url", episodesA.toString() + "$$$" + episodesB.toString());
            List<Object> one = new ArrayList<Object>();
            one.add(detail);
            return new Gson().toJson(java.util.Collections.singletonMap("list", one));
        } catch (Throwable e) {
            Log.e(TAG, "[CHECK] thirdparty detail failed: " + e);
            return "";
        }
    }

    @Override
    public String searchContent(String key, boolean quick) {
        if (postUrl.isEmpty()) return "{\"list\":[]}";
        try {
            String form = "wd=" + URLEncoder.encode(key == null ? "" : key, "UTF-8") + "&ac=detail";
            String echo = fetch(postUrl, "POST", form, "application/x-www-form-urlencoded");
            String echoed = JsonParser.parseString(echo).getAsJsonObject().getAsString("body");
            Log.i(TAG, "[CHECK] thirdparty search okhttp3 POST echoed='" + echoed + "'");
            List<Object> items = new ArrayList<Object>();
            for (int i = 1; i <= 8; i++) {
                Map<String, Object> item = new LinkedHashMap<String, Object>();
                item.put("vod_id", "search-" + i);
                item.put("vod_name", "搜索 " + key + " · " + i);
                item.put("vod_pic", "");
                item.put("vod_remarks", echoed);
                items.add(item);
            }
            return new Gson().toJson(java.util.Collections.singletonMap("list", items));
        } catch (Throwable e) {
            Log.e(TAG, "[CHECK] thirdparty search failed: " + e);
            return "{\"list\":[]}";
        }
    }

    /** okhttp3 垫片的统一入口，GET / POST 都从这条路径过。 */
    private static String fetch(String url, String method, String body, String contentType) throws IOException {
        Request.Builder builder = new Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Referer", "http://127.0.0.1/");
        if (body == null) {
            builder.get();
        } else {
            builder.method(method, RequestBody.create(MediaType.parse(contentType), body));
        }
        Response response = new OkHttpClient().newCall(builder.build()).execute();
        try {
            if (!response.isSuccessful()) throw new IOException("HTTP " + response.code() + " for " + url);
            return response.body().string();
        } finally {
            response.close();
        }
    }
}
