package com.example.mediahub.shim;

import android.util.Log;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 浏览器安全验证（PoW）页检测。
 *
 * <p>越来越多采集站对非浏览器请求返回一段 JS 工作量证明验证页，而不是影片数据。
 * 纯 HTTP 客户端拿到的只有这页 HTML；爬虫 jar 会把它当成片单 JSON 硬解析，
 * 结果就是「有 class 分类、list 却是空的」——界面只显示「站点暂时没有返回片单」，
 * 用户根本不知道该换源还是该等。
 *
 * <p>验证页只在网络出口能看到原始 HTML，爬虫拿到后已经把它转成空列表了，
 * 所以检测必须放在 [ShimHttpBridge] 这一层。这里只记一个「最近命中过」的标记，
 * 由 CatalogCache 在读空片单时一次性消费，换成能指导操作的提示。
 */
public final class PowDetector {
    private static final AtomicLong LAST_HIT_AT = new AtomicLong(0L);

    /** 标记有效期：一次片单加载从发请求到落 UI 通常几秒内，留 30 秒足够跨过最慢的站。 */
    private static final long TTL_MS = 30_000L;

    private PowDetector() {}

    /** 每次第三方垫片拿到响应体都喂进来；命中验证页就打时间戳。 */
    public static void observe(String url, String body, int code) {
        if (!looksLikeChallenge(body)) return;
        long now = System.currentTimeMillis();
        LAST_HIT_AT.set(now);
        Log.i("MediaHub", "[CHECK] pow challenge detected url=" + url + " code=" + code);
    }

    /**
     * 读取并清除标记（一次性消费，避免一次命中在后续每次刷新里反复误报）。
     * 只有 TTL 内的命中才算数。
     */
    public static boolean consumeRecent() {
        long at = LAST_HIT_AT.getAndSet(0L);
        return at != 0L && System.currentTimeMillis() - at < TTL_MS;
    }

    /** 清除旧标记：换源加载开始时调用，避免上一个源的命中误报成新源的问题。 */
    public static void clear() {
        LAST_HIT_AT.set(0L);
    }

    /**
     * 只读不消费：设置页加载配置完成后判断这次是否撞上 PoW。
     * 设置页不能抢片单页的标记——CatalogCache 还要靠 consumeRecent() 给出换源提示，
     * 所以这里 peek，两边各自显示各自的提示。
     */
    public static boolean peekRecent() {
        long at = LAST_HIT_AT.get();
        return at != 0L && System.currentTimeMillis() - at < TTL_MS;
    }

    /** 识别 PoW 验证页。这些字符串取自实测页面，足够独特，不会误伤正常片单 JSON。 */
    static boolean looksLikeChallenge(String body) {
        if (body == null || body.length() < 80) return false;
        // 验证页是 HTML；正常片单是 JSON，先用标签快速分流，避免每页都做全串匹配
        String head = body.length() > 2048 ? body.substring(0, 2048) : body;
        boolean html = head.indexOf('<') >= 0 &&
            (head.contains("<html") || head.contains("<!DOCTYPE") || head.contains("<script"));
        if (!html) return false;
        return head.contains("powChallengeId")
            || head.contains("pow.core")
            || head.contains("powSolve")
            || head.contains("pow.worker")
            || (head.contains("安全验证") && head.contains("pow"));
    }
}
