package com.example.mediahub.core

import com.example.mediahub.core.dynamic.CacheVerdict
import com.example.mediahub.core.dynamic.ContentRange
import com.example.mediahub.core.dynamic.JarCacheCodec
import com.example.mediahub.core.dynamic.JarCacheEntry
import com.example.mediahub.core.dynamic.JarCacheKeys
import com.example.mediahub.core.dynamic.JarCachePolicy
import com.example.mediahub.core.dynamic.PartialTransfer
import com.example.mediahub.core.dynamic.ResumePlanner
import com.example.mediahub.core.dynamic.RetryPolicy
import com.example.mediahub.core.dynamic.TransferFailKind
import com.example.mediahub.core.dynamic.TransferFailures
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * jar 下发的三件传输层能力：重试、断点续传、缓存 TTL。
 *
 * 这三样都有「看起来能用、出事时完全查不出来」的共同点：
 * 重试退避算错只会慢一点，续传偏移算错得到的是错位文件（md5 才报错），
 * 缓存判定错会静默加载旧 jar。所以判据必须锁在这里，而不是留给真机试出来的手感。
 */
class JarTransferTest {

    private val now = 1_700_000_000_000L
    private val hour = 3_600_000L

    private fun entry(
        url: String = "https://cdn.example.com/spider.jar",
        declaredMd5: String = HASH_A,
        actualMd5: String = HASH_A,
        fetchedAtMs: Long = now,
    ) = JarCacheEntry(
        url = url,
        declaredMd5 = declaredMd5,
        actualMd5 = actualMd5,
        fileName = "spider.jar",
        size = 3452,
        fetchedAtMs = fetchedAtMs,
    )

    // ---------- 缓存 TTL ----------

    @Test
    fun noEntryIsMiss() {
        val d = JarCachePolicy.evaluate(null, "https://x/spider.jar", HASH_A, now)
        assertEquals(CacheVerdict.MISS, d.verdict)
        assertTrue(d.needsNetwork)
        assertFalse(d.usable)
    }

    @Test
    fun declaredMd5MatchIsFreshEvenLongAfterTtl() {
        // 配置给了 md5 时它才是版本号，时间完全不该参与判定：
        // 否则「jar 一年没变但配置没动」的情况下会白下一次
        val d = JarCachePolicy.evaluate(
            entry(fetchedAtMs = now - 1000 * hour),
            "https://cdn.example.com/spider.jar",
            HASH_A,
            now,
            ttlMs = hour,
        )
        assertEquals(CacheVerdict.FRESH, d.verdict)
        assertFalse(d.needsNetwork)
        assertTrue("md5" in d.reason, "reason 要写明是 md5 命中的，否则日志里看不出为什么没联网")
    }

    @Test
    fun declaredMd5ChangedIsMissEvenIfFresh() {
        // 缓存一小时前刚下，但配置改成了另一个 md5：必须重下。
        // 这条错了的后果是加载旧爬虫去跑新站点，现象是「能出内容但全错」
        val d = JarCachePolicy.evaluate(
            entry(fetchedAtMs = now - 60_000),
            "https://cdn.example.com/spider.jar",
            HASH_B,
            now,
        )
        assertEquals(CacheVerdict.MISS, d.verdict)
        assertTrue(d.needsNetwork)
    }

    @Test
    fun noDeclaredMd5UsesTtl() {
        val fresh = JarCachePolicy.evaluate(
            entry(declaredMd5 = "", fetchedAtMs = now - hour / 2),
            "https://cdn.example.com/spider.jar",
            "",
            now,
            ttlMs = hour,
        )
        assertEquals(CacheVerdict.FRESH, fresh.verdict)

        val stale = JarCachePolicy.evaluate(
            entry(declaredMd5 = "", fetchedAtMs = now - 3 * hour),
            "https://cdn.example.com/spider.jar",
            "",
            now,
            ttlMs = hour,
        )
        assertEquals(CacheVerdict.STALE, stale.verdict)
        assertTrue(stale.usableAsFallback, "过期缓存必须能在网络全挂时兜底，否则离线就等于不可用")
        assertTrue(stale.needsNetwork, "但正常情况下还是要先试联网取新的")
    }

    @Test
    fun noDeclaredMd5AndUrlChangedIsMiss() {
        // 没有 md5 时地址是唯一身份：拿 A 站缓存去跑 B 站，比失败更难查
        val d = JarCachePolicy.evaluate(
            entry(declaredMd5 = "", fetchedAtMs = now - 60_000),
            "https://other.example.com/spider.jar",
            "",
            now,
        )
        assertEquals(CacheVerdict.MISS, d.verdict)
    }

    @Test
    fun ttlBoundaryIsInclusive() {
        // 正好等于 TTL 算新鲜：边界写成 < 还是 <= 会让「设 1h 结果 59 分 59 秒又重下」这种怪事出现
        val d = JarCachePolicy.evaluate(
            entry(declaredMd5 = "", fetchedAtMs = now - hour),
            "https://cdn.example.com/spider.jar",
            "",
            now,
            ttlMs = hour,
        )
        assertEquals(CacheVerdict.FRESH, d.verdict)
    }

    @Test
    fun negativeTtlForcesRevalidateButKeepsFallback() {
        // 「强制重下」用 ttl<0 表达，而不是 ttl=0：后者会和「age==ttl 算新鲜」的边界规则打架，
        // 结果是想强制的时候不生效 —— 这种歧义在真机验证时会非常费时
        val d = JarCachePolicy.evaluate(
            entry(declaredMd5 = "", fetchedAtMs = now),
            "https://cdn.example.com/spider.jar",
            "",
            now,
            ttlMs = -1,
        )
        assertEquals(CacheVerdict.STALE, d.verdict)
        assertTrue(d.needsNetwork)
        assertTrue(d.usableAsFallback, "强制重验不等于丢掉兜底：网络挂了仍应能起来")
    }

    // ---------- 缓存 key ----------

    @Test
    fun keyPrefersDeclaredMd5SoCdnLinesShareCache() {
        // 主备两条线路指向同一份 jar 是常态，内容寻址让换线路不必重下
        val a = JarCacheKeys.keyOf("https://cdn1.example.com/spider.jar", HASH_A)
        val b = JarCacheKeys.keyOf("https://cdn2.example.com/spider.jar", HASH_A)
        assertEquals(a, b)
        assertTrue(a.startsWith("md5-"))
    }

    @Test
    fun keyFallsBackToUrlHashWhenNoMd5() {
        val a = JarCacheKeys.keyOf("https://cdn1.example.com/spider.jar", "")
        val b = JarCacheKeys.keyOf("https://cdn2.example.com/spider.jar", "")
        assertTrue(a.startsWith("url-"))
        assertTrue(a != b, "没有 md5 时不同地址必须是不同缓存，否则会串站")
        assertEquals(a, JarCacheKeys.keyOf("https://cdn1.example.com/spider.jar", ""), "同一地址必须稳定")
    }

    @Test
    fun keyIgnoresMalformedMd5() {
        // 长度不对的 hash 不能当身份用，否则一段随手写的字符串会让所有站点共享一个缓存名
        val k = JarCacheKeys.keyOf("https://cdn.example.com/spider.jar", "not-a-hash")
        assertTrue(k.startsWith("url-"))
    }

    // ---------- meta 编解码 ----------

    @Test
    fun codecRoundTrips() {
        val src = entry().copy(etag = "\"abc-123\"", lastModified = "Sat, 29 Nov 2026 10:00:00 GMT")
        val back = JarCacheCodec.decode(JarCacheCodec.encode(src))
        assertEquals(src, back)
    }

    @Test
    fun codecSurvivesNewlinesInValues() {
        // url 里换行概率是 0，但 spider 字段解析出来的东西没人保证干净；
        // 一个换行会让 meta 解不出来，缓存于是永远 miss —— 而且完全不报错
        val src = entry().copy(url = "https://a/b\nc.jar")
        assertEquals(src, JarCacheCodec.decode(JarCacheCodec.encode(src)))
    }

    @Test
    fun codecRejectsUnknownVersionAndGarbage() {
        // 版本变了就当没有缓存：读到半截旧格式去用，比重新下载危险得多
        assertNull(JarCacheCodec.decode("version=v0\nurl=x\nactualMd5=y\n"))
        assertNull(JarCacheCodec.decode(""))
        assertNull(JarCacheCodec.decode("随便什么东西"))
        assertNull(JarCacheCodec.decode("version=v1\nurl=x\n"), "缺 actualMd5 必须视为坏 meta")
    }

    // ---------- 失败分类 ----------

    @Test
    fun classifiesHttpCodes() {
        assertEquals(TransferFailKind.CLIENT, TransferFailures.classify(404).kind)
        assertEquals(TransferFailKind.CLIENT, TransferFailures.classify(403).kind)
        assertEquals(TransferFailKind.SERVER, TransferFailures.classify(503).kind)
        assertEquals(TransferFailKind.SERVER, TransferFailures.classify(500).kind)
        assertEquals(TransferFailKind.EMPTY, TransferFailures.classify(204).kind)
        assertFalse(TransferFailures.classify(404).kind.retryable, "地址错了重试一百次也一样，必须立刻停")
    }

    @Test
    fun rateLimitIsRetryableEvenThoughItIs4xx() {
        // 408/429 是「暂时别来」，与 403/404 的「别来了」完全不同；限流时退避一下就过
        assertTrue(TransferFailures.classify(429).kind.retryable)
        assertTrue(TransferFailures.classify(408).kind.retryable)
    }

    @Test
    fun classifiesExceptions() {
        assertEquals(TransferFailKind.TIMEOUT, TransferFailures.classify(null, SocketTimeoutException("timeout")).kind)
        assertEquals(TransferFailKind.NETWORK, TransferFailures.classify(null, UnknownHostException("x")).kind)
        assertEquals(TransferFailKind.NETWORK, TransferFailures.classify(null, IOException("premature EOF")).kind)
        assertTrue(TransferFailures.classify(null, IOException("connection reset")).kind.retryable)
    }

    @Test
    fun integrityFailureIsRetryableButForcesRestart() {
        // 关键差异：md5 不对可以重下，但**不能续传** —— 续传只会把坏字节拼进好字节
        val f = TransferFailures.classify(null, null)
        assertEquals(TransferFailKind.UNKNOWN, f.kind)
        assertTrue(TransferFailKind.INTEGRITY.retryable)
        assertTrue(TransferFailKind.INTEGRITY.requiresRestart)
        assertFalse(TransferFailKind.NETWORK.requiresRestart, "普通网络错误重试要接着续，不能白下")
    }

    // ---------- 重试退避 ----------

    @Test
    fun backoffGrowsExponentiallyAndCaps() {
        val p = RetryPolicy(maxAttempts = 5, baseDelayMs = 500, maxDelayMs = 4000, jitterRatio = 0.0)
        assertEquals(0, p.delayBefore(1), "第一次尝试前不等待")
        assertEquals(500, p.delayBefore(2))
        assertEquals(1000, p.delayBefore(3))
        assertEquals(2000, p.delayBefore(4))
        assertEquals(4000, p.delayBefore(5))
        assertEquals(4000, p.delayBefore(9), "超过上限必须被钳住，否则第 10 次会等几分钟")
    }

    @Test
    fun jitterStaysWithinRatio() {
        val p = RetryPolicy(maxAttempts = 3, baseDelayMs = 1000, maxDelayMs = 10_000, jitterRatio = 0.25)
        val low = p.delayBefore(2, random = 0.0)
        val high = p.delayBefore(2, random = 1.0)
        assertEquals(1000, low)
        assertTrue(high in 1001..1250, "抖动上限应为 base*(1+25%)，实际 $high")
    }

    @Test
    fun stopsAtMaxAttemptsOrNonRetryable() {
        val p = RetryPolicy(maxAttempts = 3)
        assertTrue(p.shouldRetry(1, TransferFailKind.NETWORK))
        assertTrue(p.shouldRetry(2, TransferFailKind.TIMEOUT))
        assertFalse(p.shouldRetry(3, TransferFailKind.NETWORK), "第 3 次是最后一次，之后必须放弃")
        assertFalse(p.shouldRetry(1, TransferFailKind.CLIENT))
    }

    @Test
    fun forcedRevalidateOverridesMd5Hit() {
        // 真机上抓到的缺陷：配置给了 md5 且命中时直接返回 fresh，ttl<0 被跳过，
        // 于是「强制重下」按钮按下去毫无反应。这条路必须先判 md5 再判强制
        val d = JarCachePolicy.evaluate(
            entry(fetchedAtMs = now - 60_000),
            "https://cdn.example.com/spider.jar",
            HASH_A,
            now,
            ttlMs = -1,
        )
        assertEquals(CacheVerdict.STALE, d.verdict)
        assertTrue(d.needsNetwork)
        assertTrue(d.usableAsFallback)
        assertTrue("强制重验" in d.reason)
    }

    @Test
    fun truncatedStreamIsNetworkFailure() {
        // 真机上抓到的第二个缺陷：HttpURLConnection 断流报的是
        // "unexpected end of stream"，只匹配 "eof" 抓不到，于是被判成「未知」不可重试，
        // 第一次断流就放弃 —— 断点续传永远轮不到执行
        val f = TransferFailures.classify(null, RuntimeException("download failed: http://x (unexpected end of stream)"))
        assertEquals(TransferFailKind.NETWORK, f.kind)
        assertTrue(f.kind.retryable)
        assertFalse(f.kind.requiresRestart, "断流后已经收到的字节是好的，必须接着续")
    }

    @Test
    fun unrecognizedFailureIsStillRetryable() {
        // 认不出来的异常多半是链路抖动，判成不可重试会把一次偶发失败变成「这个源废了」
        assertTrue(TransferFailures.classify(null, IllegalStateException("weird")).kind.retryable)
    }

    @Test
    fun connectionRefusedIsNetworkNotUnknown() {
        // 真机上抓到的第三个分类缺陷：Android 报的是
        // "Failed to connect to /127.0.0.1:38543"，判成「未知」虽仍可重试，
        // 但日志里显示「未知」会让人以为是代码问题，实际是服务没起来
        val f = TransferFailures.classify(null, RuntimeException("download failed: http://x (Failed to connect to /127.0.0.1:38543)"))
        assertEquals(TransferFailKind.NETWORK, f.kind)
    }

    @Test
    fun onlyClientErrorStopsRetrying() {
        // 反向锁定：除了 4xx，其余分类都必须可重试
        TransferFailKind.values()
            .filter { it != TransferFailKind.CLIENT }
            .forEach { assertTrue(it.retryable, "$it 应当可重试") }
        assertFalse(TransferFailKind.CLIENT.retryable)
    }

    // ---------- Content-Range 解析 ----------

    @Test
    fun parsesContentRange() {
        val r = ContentRange.parse("bytes 1200-3451/3452")
        assertEquals(1200, r?.start)
        assertEquals(3451, r?.end)
        assertEquals(3452, r?.total)
    }

    @Test
    fun parsesContentRangeWithUnknownTotal() {
        assertEquals(-1, ContentRange.parse("bytes 0-99/*")?.total)
    }

    @Test
    fun rejectsMalformedContentRange() {
        // 宁可判为「不可解析」也不猜位置：猜错的结果是错位拼接
        assertNull(ContentRange.parse(null))
        assertNull(ContentRange.parse(""))
        assertNull(ContentRange.parse("bytes */3452"))
        assertNull(ContentRange.parse("bytes abc-def/3452"))
        assertNull(ContentRange.parse("items 0-1/2"))
        assertNull(ContentRange.parse("bytes 200-100/3452"), "end 小于 start 非法")
    }

    // ---------- 续传规划 ----------

    @Test
    fun resumesWhenUrlAndMd5Match() {
        val plan = ResumePlanner.plan(
            PartialTransfer(url = U, declaredMd5 = HASH_A, downloadedBytes = 1000, totalBytes = 3452, etag = "\"v1\""),
            url = U,
            declaredMd5 = HASH_A,
        )
        assertEquals(1000, plan.offset)
        assertEquals("\"v1\"", plan.ifRange, "必须带 If-Range，否则服务端换文件后会拼出错位内容")
    }

    @Test
    fun resumesAcrossUrlsWhenMd5Matches() {
        // 主备 CDN 是同一份 jar 的两个地址，进程重启后回环端口也会变。
        // md5 一致就敢续 —— 真正防拼接的是 If-Range + Content-Range 起点校验
        val plan = ResumePlanner.plan(
            PartialTransfer(
                url = "http://127.0.0.1:41001/jar/catvod_spider.jar",
                declaredMd5 = HASH_A,
                downloadedBytes = 1000,
                totalBytes = 3452,
                etag = "\"v1\"",
            ),
            url = "http://127.0.0.1:41002/jar/catvod_spider.jar",
            declaredMd5 = HASH_A,
        )
        assertEquals(1000, plan.offset)
        assertEquals("\"v1\"", plan.ifRange)
        assertTrue("跨地址" in plan.reason, "日志要能看出这是跨地址续，便于复核")
    }

    @Test
    fun restartsWhenUrlChangedWithoutMd5() {
        // 没有 md5 时地址是唯一身份，换了地址就无法确认同一份，必须从头下
        val plan = ResumePlanner.plan(
            PartialTransfer(url = "https://cdn1/x.jar", declaredMd5 = "", downloadedBytes = 1000),
            url = "https://cdn2/x.jar",
            declaredMd5 = "",
        )
        assertTrue(plan.isRestart)
        assertTrue("地址变了" in plan.reason)
    }

    @Test
    fun restartsWhenCrossUrlButMd5Differs() {
        // 地址变了、md5 也变了：最危险的组合，必须拒绝，否则拼出「前半旧 + 后半新」
        val plan = ResumePlanner.plan(
            PartialTransfer(url = "https://cdn1/x.jar", declaredMd5 = HASH_A, downloadedBytes = 1000),
            url = "https://cdn2/x.jar",
            declaredMd5 = HASH_B,
        )
        assertTrue(plan.isRestart)
        assertTrue("md5" in plan.reason)
    }

    @Test
    fun restartsWhenDeclaredMd5Changed() {
        val plan = ResumePlanner.plan(
            PartialTransfer(url = U, declaredMd5 = HASH_A, downloadedBytes = 1000),
            url = U,
            declaredMd5 = HASH_B,
        )
        assertTrue(plan.isRestart)
        assertTrue("md5" in plan.reason)
    }

    @Test
    fun restartsWhenServerValidatorChanged() {
        val partial = PartialTransfer(url = U, declaredMd5 = HASH_A, downloadedBytes = 1000, etag = "\"v1\"")
        assertTrue(ResumePlanner.plan(partial, U, HASH_A, serverEtag = "\"v2\"").isRestart)
        assertTrue(
            ResumePlanner.plan(
                partial.copy(etag = "", lastModified = "Sat, 01 Nov 2026 00:00:00 GMT"),
                U,
                HASH_A,
                serverLastModified = "Sat, 29 Nov 2026 00:00:00 GMT",
            ).isRestart,
        )
    }

    @Test
    fun restartsWhenPartialAlreadyFullLength() {
        // 下满了却没通过校验：内容不可信，只能重头来
        val plan = ResumePlanner.plan(
            PartialTransfer(url = U, declaredMd5 = HASH_A, downloadedBytes = 3452, totalBytes = 3452),
            U,
            HASH_A,
        )
        assertTrue(plan.isRestart)
    }

    @Test
    fun restartsWithoutPartial() {
        assertTrue(ResumePlanner.plan(null, U, HASH_A).isRestart)
        assertTrue(ResumePlanner.plan(PartialTransfer(U, HASH_A, 0), U, HASH_A).isRestart)
    }

    @Test
    fun prefersEtagOverLastModifiedForIfRange() {
        val plan = ResumePlanner.plan(
            PartialTransfer(
                url = U,
                declaredMd5 = HASH_A,
                downloadedBytes = 10,
                totalBytes = 100,
                etag = "\"e\"",
                lastModified = "Sat, 29 Nov 2026 00:00:00 GMT",
            ),
            U,
            HASH_A,
        )
        // ETag 是内容级校验器，Last-Modified 只到秒级：同一秒内换文件它分辨不出来
        assertEquals("\"e\"", plan.ifRange)
    }

    // ---------- 续传响应校验 ----------

    @Test
    fun acceptsMatching206() {
        val plan = ResumePlanner.plan(
            PartialTransfer(url = U, declaredMd5 = HASH_A, downloadedBytes = 1200, totalBytes = 3452),
            U,
            HASH_A,
        )
        assertNull(ResumePlanner.validateResponse(plan, 206, ContentRange(1200, 3451, 3452)))
    }

    @Test
    fun rejects200WhenResuming() {
        // 服务端不支持 Range（或内容换了）会回 200 全量。把全量追加到半成品后面 = 文件翻倍
        val plan = ResumePlanner.plan(
            PartialTransfer(url = U, declaredMd5 = HASH_A, downloadedBytes = 1200, totalBytes = 3452),
            U,
            HASH_A,
        )
        val why = ResumePlanner.validateResponse(plan, 200, null)
        assertTrue(why != null && "200" in why)
    }

    @Test
    fun rejectsMismatchedContentRangeStart() {
        val plan = ResumePlanner.plan(
            PartialTransfer(url = U, declaredMd5 = HASH_A, downloadedBytes = 1200, totalBytes = 3452),
            U,
            HASH_A,
        )
        // 中间有代理改写了范围，接上去就是错位
        assertTrue(ResumePlanner.validateResponse(plan, 206, ContentRange(0, 3451, 3452)) != null)
        assertTrue(ResumePlanner.validateResponse(plan, 206, null) != null)
    }

    @Test
    fun firstRequestNeedsNoValidation() {
        // offset=0 就是普通全量下载，200 完全正常，不能因为「期望 206」而拒绝
        assertNull(ResumePlanner.validateResponse(ResumePlanner.restart("首次"), 200, null))
    }

    companion object {
        private const val U = "https://cdn.example.com/spider.jar"
        private const val HASH_A = "5f36e586a1b2c3d4e5f60718293a4b5c"
        private const val HASH_B = "0a1b2c3d4e5f60718293a4b5c6d7e8f9"
    }
}
