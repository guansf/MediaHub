package com.github.catvod.crawler;

import android.content.Context;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * catvod 爬虫基类（兼容垫片）。
 *
 * <h3>为什么需要这个类</h3>
 * TVBox 生态里配置写 `csp_Xxx` 的站点，逻辑在运行时下载的 jar 里，而那个 jar 的类都是
 * {@code extends com.github.catvod.crawler.Spider}。jar 自己**不带**这个基类，它指望宿主提供 —— 
 * 打不开就全是 NoClassDefFoundError。所以宿主必须在自己的 dex 里有同名同签名的类。
 *
 * <h3>签名对齐原则</h3>
 * 这里的方法签名（含参数类型、`throws Exception`）按 catvod 官方版本照抄，不做任何「优化」：
 * jar 是通过 invoke-virtual 按**精确签名**找方法的，参数类型差一个字（比如
 * {@code HashMap} 换成 {@code Map}）就会变成另一个重载，调用直接落到基类的空实现上，
 * 表现为「片单永远是空的」，极难排查。所以宁可多留几个用不到的方法，也不改签名。
 *
 * <h3>未覆盖的部分（jar 会抛 NoClassDefFoundError 或 NoSuchMethodError）</h3>
 * - {@code proxyLocal} 的本地代理通道：返回 null，调用方需自行降级
 * - {@code com.github.catvod.net.OkHttp} 里返回 okhttp3 类型的方法（{@code newCall}/{@code client}）
 * - 第三方运行时：gson、jsoup、okhttp3、org.apache.commons
 * 这些要靠宿主逐步补垫片或直接引对应依赖。
 */
public abstract class Spider {

    /** 老式入口：部分 jar 只覆写这一个。 */
    public void init(Context context) throws Exception {
    }

    /** 标准入口：ext 就是配置里的 ext（形如 `{"api":"..."}` 或 `api=...`）。 */
    public void init(Context context, String extend) throws Exception {
        init(context);
    }

    /**
     * 首页 + 分类。
     *
     * @param filter 是否要求返回筛选条件（{@code filters} 字段），列表数据本身不受影响
     * @return {@code {"class":[...],"filters":{...},"list":[...]}}
     */
    public String homeContent(boolean filter) throws Exception {
        return "";
    }

    /** 首页推荐位（部分 jar 只实现这个）。 */
    public String homeVideoContent() throws Exception {
        return "";
    }

    /**
     * 分类分页。
     *
     * @param extend 筛选条件；判空后再遍历，宿主这里传空 HashMap
     * @return {@code {"page":1,"pagecount":9,"limit":20,"total":180,"list":[...]}}
     */
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend)
            throws Exception {
        return "";
    }

    /** 详情。ids 是列表——catvod 支持一次查多条，多数 jar 只取 get(0)。 */
    public String detailContent(List<String> ids) throws Exception {
        return "";
    }

    public String searchContent(String key, boolean quick) throws Exception {
        return "";
    }

    /** 翻页搜索；默认退回不带页码的版本，避免老 jar 因为没实现这个方法就搜不出东西。 */
    public String searchContent(String key, boolean quick, String pg) throws Exception {
        return searchContent(key, quick);
    }

    /**
     * 播放。
     *
     * @param flag 线路名（`vod_play_from` 里的一段）
     * @param id 分集地址（`vod_play_url` 里 `$` 后面那段）
     * @param vipFlags 配置里声明的需要解析的线路名，jar 据此判断要不要走解析
     * @return {@code {"parse":0,"url":"...","header":"..."}}
     */
    public String playerContent(String flag, String id, List<String> vipFlags) throws Exception {
        return "";
    }

    /** 是否需要用户手动选择播放器。宿主不实现，返回 false。 */
    public boolean manualVideoCheck() throws Exception {
        return false;
    }

    /** jar 用这个判断某个 URL 是不是能直接喂给播放器。 */
    public boolean isVideoFormat(String url) throws Exception {
        return false;
    }

    /**
     * 本地代理通道：jar 想让宿主把某个 URL 反代出去（绕过防盗链、改 m3u8）。
     * 返回 {@code {响应体, 状态码, 头...}}，宿主未实现，返回 null。
     */
    public Object[] proxyLocal(Map<String, String> params) throws Exception {
        return null;
    }

    /** 直播源；宿主暂不使用。 */
    public String liveContent(String url) throws Exception {
        return "";
    }

    /** 取消带某 tag 的请求。宿主没有请求池，空实现即可。 */
    public void cancelByTag(String tag) {
    }
}
