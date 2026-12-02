package com.example.mediahub.core

import com.example.mediahub.core.dynamic.SpiderNetBridge
import com.example.mediahub.core.net.HttpGet
import com.example.mediahub.core.net.HttpPost
import com.example.mediahub.core.net.NetworkException
import com.example.mediahub.core.net.NetworkPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 网络出口策略：脚本沙箱挡住了 java.*，但 req() 仍可请求任意地址。
 * 这里的单测锁死白名单/HTTPS/回环三条规则，防止演练配置泄漏到生产后被 SSRF 打穿。
 */
class NetworkPolicyTest {

    private class FakeNet : HttpGet, HttpPost {
        val hits = mutableListOf<String>()
        override fun get(url: String, headers: Map<String, String>): String {
            hits += url
            return "ok"
        }
        override fun post(url: String, headers: Map<String, String>, body: String, contentType: String): String {
            hits += url
            return "ok"
        }
    }

    @After
    fun tearDown() {
        NetworkPolicy.reset()
        SpiderNetBridge.installAll(null)
    }

    @Test
    fun openByDefaultKeepsLegacySourcesWorking() {
        assertNull(NetworkPolicy.validate("http://any-host.invalid/api"))
        val net = FakeNet()
        SpiderNetBridge.installAll(net)
        assertEquals("ok", SpiderNetBridge.req("http://any-host.invalid/api", emptyMap()))
        assertEquals(1, net.hits.size)
    }

    @Test
    fun exactHostAllowedSubdomainRejected() {
        NetworkPolicy.configure(NetworkPolicy.Config(allowedHosts = setOf("api.demo.com")))
        assertNull(NetworkPolicy.validate("https://api.demo.com/vod"))
        assertTrue(NetworkPolicy.validate("https://evil.demo.com/vod")!!.contains("不在白名单"))
        assertTrue(NetworkPolicy.validate("https://api.demo.com.evil.net/")!!.contains("不在白名单"))
    }

    @Test
    fun wildcardSubdomainRuleWorks() {
        NetworkPolicy.configure(NetworkPolicy.Config(allowedHosts = setOf("*.demo.com")))
        assertNull(NetworkPolicy.validate("https://api.demo.com/vod"))
        assertNull(NetworkPolicy.validate("https://deep.sub.demo.com/vod"))
        // *.demo.com 的语义包含裸域本身，避免配置漏写 api.demo.com 还得再列一遍 demo.com
        assertNull(NetworkPolicy.validate("https://demo.com/vod"))
        assertTrue(NetworkPolicy.validate("https://demo.com.evil.net/")!!.contains("不在白名单"))
    }

    @Test
    fun hostMatchIsCaseInsensitive() {
        NetworkPolicy.configure(NetworkPolicy.Config(allowedHosts = setOf("API.Demo.COM")))
        assertNull(NetworkPolicy.validate("https://api.demo.com/"))
    }

    @Test
    fun requireHttpsRejectsPlainHttp() {
        NetworkPolicy.configure(NetworkPolicy.Config(requireHttps = true))
        assertNull(NetworkPolicy.validate("https://anything.invalid/"))
        assertTrue(NetworkPolicy.validate("http://anything.invalid/")!!.contains("要求 https"))
    }

    @Test
    fun nonHttpSchemesAlwaysRejected() {
        NetworkPolicy.configure(NetworkPolicy.Config(requireHttps = false))
        assertTrue(NetworkPolicy.validate("file:///etc/passwd")!!.contains("只支持 http/https"))
        assertTrue(NetworkPolicy.validate("data:text/plain,hello")!!.contains("只支持 http/https"))
        assertTrue(NetworkPolicy.validate("ftp://api.demo.com/x")!!.contains("只支持 http/https"))
    }

    @Test
    fun loopbackAllowedInDrillRejectedInProduction() {
        NetworkPolicy.configure(NetworkPolicy.Config(allowLoopback = true))
        assertNull(NetworkPolicy.validate("http://127.0.0.1:8765/probe"))
        assertNull(NetworkPolicy.validate("http://localhost:8080/x"))
        assertNull(NetworkPolicy.validate("http://10.0.2.2:8000/x"))

        NetworkPolicy.configure(NetworkPolicy.Config(allowLoopback = false))
        assertTrue(NetworkPolicy.validate("http://127.0.0.1:8765/probe")!!.contains("回环"))
        assertTrue(NetworkPolicy.validate("http://localhost:8080/x")!!.contains("回环"))
    }

    @Test
    fun bridgeEnforcesPolicyOnBothChannels() {
        NetworkPolicy.configure(NetworkPolicy.Config(allowedHosts = setOf("api.demo.com")))
        val net = FakeNet()
        SpiderNetBridge.installAll(net)

        SpiderNetBridge.req("https://api.demo.com/vod", emptyMap())
        assertTrue(net.hits.size == 1)

        try {
            SpiderNetBridge.req("https://169.254.169.254/latest/meta-data/", emptyMap())
            fail("元数据地址必须被拦下")
        } catch (e: NetworkException) {
            assertTrue(e.message!!.contains("不在白名单"))
        }

        try {
            SpiderNetBridge.post("https://169.254.169.254/latest/", emptyMap(), "wd=x")
            fail("POST 通道也必须过策略")
        } catch (e: NetworkException) {
            assertTrue(e.message!!.contains("不在白名单"))
        }
        assertEquals(1, net.hits.size)
    }

    @Test
    fun malformedUrlRejectedWhenPolicyActive() {
        NetworkPolicy.configure(NetworkPolicy.Config(requireHttps = true))
        assertTrue(NetworkPolicy.validate("not a url")!!.contains("无法解析"))
    }
}
