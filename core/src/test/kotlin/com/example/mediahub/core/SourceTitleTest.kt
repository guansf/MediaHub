package com.example.mediahub.core

import com.example.mediahub.core.vod.SourceTitle
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 配置源显示名：界面只说「哪份配置」，内部站点名不出现在标题里。
 *
 * 样本取自用户实际填的地址（饭太硬中文域名，配置本体里没有品牌名），
 * 以及几类会把推导带偏的地址（punycode、托管平台、纯 IP）。
 */
class SourceTitleTest {

    @Test
    fun `中文域名取中文标签，去掉 www 与后缀`() {
        assertEquals("饭太硬", SourceTitle.guess("http://www.饭太硬.cc/tv"))
        assertEquals("饭太硬", SourceTitle.guess("http://www.饭太硬.net/tv"))
        assertEquals("饭太硬", SourceTitle.guess("https://饭太硬.cc/tv"))
    }

    @Test
    fun `punycode 域名反解成中文`() {
        // 部分实现里 getHost 拿到的就是 punycode 形式
        assertEquals("饭太硬", SourceTitle.guess("http://www.xn--sss604efuw.cc/tv"))
    }

    @Test
    fun `ASCII 域名跳过通用子域取主标签`() {
        assertEquals("example", SourceTitle.guess("https://api.example.com/vod/config.json"))
        assertEquals("example", SourceTitle.guess("https://example.com/tv"))
    }

    @Test
    fun `托管平台标签整段跳过，退到二级域名`() {
        // 二级域名是托管平台时跳过通用段，用剩下的那个（jsdelivr）比拼完整 host 更好认
        assertEquals("jsdelivr", SourceTitle.guess("https://cdn.jsdelivr.net/gh/a/b@main/tv.json"))
        // 二级域名本身也是平台名（githubusercontent），至少不能为空且不越界
        val gh = SourceTitle.guess("https://raw.githubusercontent.com/a/b/tv.json")
        assertEquals("githubusercon…", gh)
    }

    @Test
    fun `纯 IP 原样显示`() {
        assertEquals("192.168.1.100", SourceTitle.guess("http://192.168.1.100:8090/tv.json"))
        assertEquals("127.0.0.1", SourceTitle.guess("http://127.0.0.1:9978/tv"))
    }

    @Test
    fun `空地址与非法串不产出名字`() {
        assertEquals("", SourceTitle.guess(""))
        assertEquals("", SourceTitle.guess("   "))
    }

    @Test
    fun `手写名优先于配置自报，配置自报优先于地址推导`() {
        val url = "http://www.饭太硬.cc/tv"
        assertEquals("我的饭太硬", SourceTitle.resolve(url, override = "我的饭太硬", configTitle = "自报名"))
        assertEquals("自报名", SourceTitle.resolve(url, configTitle = "自报名"))
        assertEquals("饭太硬", SourceTitle.resolve(url))
    }

    @Test
    fun `超长名字截断，避免挤掉右侧入口`() {
        val long = "一二三四五六七八九十一二三四五六七八"
        assertEquals(14, SourceTitle.resolve("", override = long).length)
    }
}
