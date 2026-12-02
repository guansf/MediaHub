package com.example.mediahub.core

import com.example.mediahub.core.epg.EpgFetchCache
import com.example.mediahub.core.epg.EpgUrlTemplate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/** EPG URL 模板与缓存：真实 EPG 源接入的前置层。 */
class EpgTemplateTest {

    private val tz = TimeZone.getTimeZone("GMT+8")
    private val dateMillis: Long = Calendar.getInstance(tz).apply {
        set(2026, 10, 29, 20, 30, 0) // 2026-11-29 20:30 GMT+8
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    @Test
    fun expandsAllKnownPlaceholders() {
        val url = EpgUrlTemplate.expand(
            "http://epg.demo/{name}/{date}/{yyyy}/{MM}/{dd}/{time}.xml",
            "CCTV-1",
            dateMillis,
        )
        assertEquals(
            "http://epg.demo/CCTV-1/2026-11-29/2026/11/29/20261129203000.xml",
            url,
        )
    }

    @Test
    fun channelNameIsUrlEncoded() {
        val url = EpgUrlTemplate.expand("http://epg.demo/{name}.xml", "CCTV-1 综合&高清", dateMillis)
        assertEquals("http://epg.demo/CCTV-1%20%E7%BB%BC%E5%90%88%26%E9%AB%98%E6%B8%85.xml", url)
    }

    @Test
    fun channelAndNameAreAliases() {
        val a = EpgUrlTemplate.expand("http://x/{name}", "CCTV1", dateMillis)
        val b = EpgUrlTemplate.expand("http://x/{channel}", "CCTV1", dateMillis)
        assertEquals(a, b)
    }

    @Test
    fun unknownPlaceholderIsLeftIntact() {
        val url = EpgUrlTemplate.expand("http://x/{unknown}/{date}", "CCTV1", dateMillis)
        assertTrue(url.contains("{unknown}"))
        assertTrue(url.contains("2026-11-29"))
    }

    @Test
    fun hasPlaceholderDetectsTemplate() {
        assertTrue(EpgUrlTemplate.hasPlaceholder("http://x/{date}.xml"))
        assertFalse(EpgUrlTemplate.hasPlaceholder("http://x/epg.xml"))
    }

    @Test
    fun cacheHitWithinTtl() {
        val cache = EpgFetchCache(defaultTtlMs = 1000)
        val url = "http://epg.demo/a.xml"
        cache.put(url, "BODY", now = 1000)
        assertEquals("BODY", cache.get(url, now = 1999))
        assertNull(cache.get(url, now = 2000))
    }

    @Test
    fun negativeTtlForcesRevalidation() {
        val cache = EpgFetchCache(defaultTtlMs = 10_000)
        cache.put("http://x", "BODY", now = 0)
        assertNull(cache.get("http://x", ttlMs = -1, now = 100))
        assertEquals("BODY", cache.get("http://x", now = 100))
    }

    @Test
    fun staleServesOfflineFallback() {
        val cache = EpgFetchCache(defaultTtlMs = 100)
        cache.put("http://x", "BODY", now = 0)
        assertNull(cache.get("http://x", now = 500))
        assertEquals("BODY", cache.stale("http://x"))
        cache.invalidate("http://x")
        assertNull(cache.stale("http://x"))
    }

    @Test
    fun putWithNegativeTtlUsesDefault() {
        val cache = EpgFetchCache(defaultTtlMs = 1000)
        cache.put("http://x", "BODY", ttlMs = -1, now = 100)
        assertEquals("BODY", cache.get("http://x", now = 1000))
        assertNull(cache.get("http://x", now = 1100))
    }
}
