package com.example.mediahub.core

import com.example.mediahub.core.net.UrlIdn
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 中文域名只在建连接前转 punycode，用户填的原文保持不变。
 *
 * 用户填的是 `http://www.饭太硬.net/tv`：要求地址框里显示的就是这一串，
 * 同时请求不能因为非 ASCII host 直接 `Unable to resolve host`。
 */
class UrlIdnTest {

    @Test
    fun `中文域名转 punycode，路径与查询串原样`() {
        assertEquals(
            "http://www.xn--sss604efuw.net/tv",
            UrlIdn.toAscii("http://www.饭太硬.net/tv"),
        )
        assertEquals(
            "https://www.xn--sss604efuw.cc/tv?u=1&sig=a%2Bb",
            UrlIdn.toAscii("https://www.饭太硬.cc/tv?u=1&sig=a%2Bb"),
        )
    }

    @Test
    fun `端口与 userinfo 不被破坏`() {
        assertEquals(
            "http://www.xn--sss604efuw.net:8080/tv",
            UrlIdn.toAscii("http://www.饭太硬.net:8080/tv"),
        )
        assertEquals(
            "http://u:p@www.xn--sss604efuw.net/tv",
            UrlIdn.toAscii("http://u:p@www.饭太硬.net/tv"),
        )
    }

    @Test
    fun `已经是 ASCII 的地址一字不改`() {
        val ascii = "https://cdn.example.com/tv.json?x=1"
        assertEquals(ascii, UrlIdn.toAscii(ascii))
        assertEquals("http://192.168.1.100:8090/tv.json", UrlIdn.toAscii("http://192.168.1.100:8090/tv.json"))
        // 已经是 punycode 的不重复转换
        assertEquals("https://www.xn--sss604efuw.cc/tv", UrlIdn.toAscii("https://www.xn--sss604efuw.cc/tv"))
    }

    @Test
    fun `没有 scheme 或空串原样返回，交给下游报错`() {
        assertEquals("www.饭太硬.net/tv", UrlIdn.toAscii("www.饭太硬.net/tv"))
        assertEquals("", UrlIdn.toAscii(""))
    }

    @Test
    fun `中文路径不属于 IDN 范围，保持原样`() {
        // host 是 ASCII、路径是中文：不该被 host 转换波及
        assertEquals("https://example.com/影视/配置.json", UrlIdn.toAscii("https://example.com/影视/配置.json"))
    }
}
