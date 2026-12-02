package com.example.mediahub.core

import com.example.mediahub.core.dynamic.SpiderNetBridge
import com.example.mediahub.core.net.HttpGet
import com.example.mediahub.core.net.HttpPost
import com.example.mediahub.core.net.NetworkException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 动态爬虫网络桥：catvod 垫片的 SpiderReq / OkHttp 全部落在这里，
 * 所以这层的「头有没有带过去」「POST 有没有走对通道」必须由单测锁死，
 * 否则设备上只能看到「搜索为空」，看不出是 GET/POST 用错了通道。
 */
class SpiderNetBridgeTest {

    private class FakeNet : HttpGet, HttpPost {
        val gets = mutableListOf<Pair<String, Map<String, String>>>()
        val posts = mutableListOf<Triple<String, Map<String, String>, String>>()
        var lastContentType = ""
        var lastBody = ""

        override fun get(url: String, headers: Map<String, String>): String {
            gets += url to headers
            return "GET:$url"
        }

        override fun post(
            url: String,
            headers: Map<String, String>,
            body: String,
            contentType: String,
        ): String {
            posts += Triple(url, headers, body)
            lastContentType = contentType
            lastBody = body
            return "POST:$url"
        }
    }

    @After
    fun tearDown() {
        SpiderNetBridge.installAll(null)
    }

    @Test
    fun mapHeadersAreForwardedAsIs() {
        val net = FakeNet()
        SpiderNetBridge.installAll(net)

        // catvod 垫片走的就是这个重载：Java 侧直接传 Map，不经 JSON
        val body = SpiderNetBridge.req(
            "https://api.demo/vod?ac=videolist",
            mapOf("User-Agent" to "MediaHub-CatVod/1.0", "Referer" to "https://api.demo/"),
        )

        assertEquals("GET:https://api.demo/vod?ac=videolist", body)
        val (url, headers) = net.gets.single()
        assertEquals("https://api.demo/vod?ac=videolist", url)
        assertEquals("MediaHub-CatVod/1.0", headers["User-Agent"])
        assertEquals("https://api.demo/", headers["Referer"])
    }

    @Test
    fun jsonHeadersAreDecodedForJsSide() {
        val net = FakeNet()
        SpiderNetBridge.installAll(net)

        SpiderNetBridge.req("https://api.demo/x", "{\"Referer\":\"https://site/\",\"X-N\":1}")

        val headers = net.gets.single().second
        assertEquals("https://site/", headers["Referer"])
        // 数字也要能当头的值用，否则脚本写 {"X-N":1} 就会丢掉整个头
        assertEquals("1", headers["X-N"])
    }

    @Test
    fun postGoesToPostChannelWithFormContentType() {
        val net = FakeNet()
        SpiderNetBridge.installAll(net)

        val body = SpiderNetBridge.post("https://api.demo/vod", emptyMap(), "wd=庆余年&ac=detail")

        assertEquals("POST:https://api.demo/vod", body)
        assertEquals("wd=庆余年&ac=detail", net.lastBody)
        assertEquals("application/x-www-form-urlencoded", net.lastContentType)
        // 只走 POST 通道，不能偷偷退化成 GET —— 否则采集站会返回 405 或空结果
        assertTrue(net.gets.isEmpty())
    }

    @Test
    fun postFailsLoudlyWhenOnlyGetIsInstalled() {
        SpiderNetBridge.install(FakeNet())
        try {
            SpiderNetBridge.post("https://api.demo/vod", emptyMap(), "wd=x")
            fail("只装了 GET 时必须抛异常，而不是静默返回空串")
        } catch (e: NetworkException) {
            assertTrue("异常信息要指明是 POST 通道缺失：${e.message}", "POST" in (e.message ?: ""))
        }
    }

    @Test
    fun installAllNullClosesBothChannels() {
        SpiderNetBridge.installAll(FakeNet())
        SpiderNetBridge.installAll(null)

        try {
            SpiderNetBridge.req("https://api.demo/x", emptyMap())
            fail("撤掉网络后 GET 必须失败")
        } catch (e: NetworkException) {
            assertTrue("网络未注入" in (e.message ?: ""))
        }
        try {
            SpiderNetBridge.post("https://api.demo/x", emptyMap(), "a=1")
            fail("撤掉网络后 POST 必须失败")
        } catch (e: NetworkException) {
            assertTrue("POST" in (e.message ?: ""))
        }
    }
}
