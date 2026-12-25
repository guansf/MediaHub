package com.example.mediahub.core

import com.example.mediahub.core.parse.ParseMode
import com.example.mediahub.core.player.CandidateCodec
import com.example.mediahub.core.player.FailureKind
import com.example.mediahub.core.player.FailoverPlanner
import com.example.mediahub.core.player.PlayCandidate
import com.example.mediahub.core.player.Quality
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlayerFailoverTest {

    private fun candidate(
        flag: String,
        url: String = "http://cdn/$flag/index.m3u8",
        quality: Quality = Quality.detect(flag),
    ) = PlayCandidate(
        title = "第01集",
        url = url,
        lineFlag = flag,
        quality = quality,
        parseMode = ParseMode.JSON_API,
        via = "test-parser",
    )

    // ---------- Quality 识别 ----------

    @Test
    fun qualityDetects4kBeforeHd() {
        // "4K高清" 同时含 4k 与 高清，必须判成 4K 而不是 720P
        assertEquals(Quality.UHD4K, Quality.detect("4K高清"))
        assertEquals(Quality.UHD4K, Quality.detect("2160P"))
        assertEquals(Quality.UHD4K, Quality.detect("UHD线路"))
    }

    @Test
    fun qualityDetectsBlurayRemux() {
        assertEquals(Quality.BLURAY, Quality.detect("蓝光线路"))
        assertEquals(Quality.BLURAY, Quality.detect("BluRay"))
        assertEquals(Quality.BLURAY, Quality.detect("REMUX原盘"))
    }

    @Test
    fun qualityDetectsSuperHdBeforeHd() {
        // "超高清" 含 "高清"，顺序错了会退成 720P
        assertEquals(Quality.FHD, Quality.detect("超高清"))
        assertEquals(Quality.FHD, Quality.detect("1080P"))
        assertEquals(Quality.FHD, Quality.detect("超清VIP"))
    }

    @Test
    fun qualityDetectsHdAndSd() {
        assertEquals(Quality.HD, Quality.detect("720P"))
        assertEquals(Quality.HD, Quality.detect("高清"))
        assertEquals(Quality.SD, Quality.detect("标清"))
        assertEquals(Quality.SD, Quality.detect("流畅"))
    }

    @Test
    fun qualityUnknownForPlainLineName() {
        // 「线路1」不含任何清晰度信息，不能猜成低清
        assertEquals(Quality.UNKNOWN, Quality.detect("线路1"))
        assertEquals(Quality.UNKNOWN, Quality.detect(""))
    }

    // ---------- 失败分类 ----------

    @Test
    fun failureKindClassifiesMessages() {
        assertEquals(FailureKind.TIMEOUT, FailureKind.classify("Read timed out"))
        assertEquals(FailureKind.NETWORK, FailureKind.classify("Unable to connect to host"))
        assertEquals(FailureKind.HTTP, FailureKind.classify("Response code: 403"))
        assertEquals(FailureKind.DECODE, FailureKind.classify("Decoder init failed: omx"))
        assertEquals(FailureKind.UNKNOWN, FailureKind.classify(null))
    }

    // ---------- 换线路调度 ----------

    @Test
    fun plannerOrdersByQualityDescending() {
        val planner = FailoverPlanner(
            listOf(
                candidate("线路1", quality = Quality.HD),
                candidate("蓝光线路", quality = Quality.BLURAY),
                candidate("4K超清", quality = Quality.UHD4K),
            )
        )
        assertEquals(listOf("4K超清", "蓝光线路", "线路1"), planner.ordered.map { it.lineFlag })
        assertEquals("4K超清", planner.current()?.lineFlag)
    }

    @Test
    fun plannerKeepsOriginalOrderWithinSameQuality() {
        val planner = FailoverPlanner(
            listOf(
                candidate("线路1", quality = Quality.UNKNOWN),
                candidate("线路2", quality = Quality.UNKNOWN),
                candidate("线路3", quality = Quality.UNKNOWN),
            )
        )
        assertEquals(listOf("线路1", "线路2", "线路3"), planner.ordered.map { it.lineFlag })
    }

    @Test
    fun plannerAdvancesToNextOnFailure() {
        val planner = FailoverPlanner(listOf(candidate("线路1"), candidate("线路2")))
        val first = planner.current()!!
        val next = planner.markFailed(first, FailureKind.NETWORK)
        assertEquals("线路2", next?.lineFlag)
        assertEquals(1, planner.attempts)
        assertEquals(listOf("线路1"), planner.failedFlags())
    }

    @Test
    fun plannerNeverPicksSameFailedLineTwice() {
        val a = candidate("线路1")
        val b = candidate("线路2")
        val c = candidate("线路3")
        val planner = FailoverPlanner(listOf(a, b, c))
        planner.markFailed(a)
        // 用户手动跳回线路1 再失败，仍要往前推进而不是原地打转
        planner.select(a)
        val next = planner.markFailed(a)
        assertFalse(next?.lineFlag == "线路1")
        assertEquals(listOf("线路1"), planner.failedFlags().distinct())
    }

    @Test
    fun plannerStopsAtMaxAttempts() {
        val planner = FailoverPlanner(
            listOf(candidate("线路1"), candidate("线路2"), candidate("线路3")),
            maxAttempts = 2,
        )
        val first = planner.current()!!
        val second = planner.markFailed(first)!!
        // 第二次失败已达上限，不再切换
        assertNull(planner.markFailed(second))
        assertEquals(2, planner.attempts)
        assertTrue(planner.exhausted)
    }

    @Test
    fun plannerSingleCandidateExhaustsImmediately() {
        val planner = FailoverPlanner(listOf(candidate("线路1")))
        assertFalse(planner.exhausted)
        assertNull(planner.markFailed(planner.current()!!))
        assertTrue(planner.exhausted)
    }

    @Test
    fun plannerSelectAndResetRestoreFirstChoice() {
        val planner = FailoverPlanner(listOf(candidate("线路1"), candidate("线路2")))
        val target = planner.ordered[1]
        assertTrue(planner.select(target))
        assertEquals("线路2", planner.current()?.lineFlag)
        assertEquals(0, planner.attempts) // 手动切换不算失败

        planner.markFailed(target)
        planner.reset()
        assertEquals("线路1", planner.current()?.lineFlag)
        assertEquals(0, planner.attempts)
        assertTrue(planner.failedFlags().isEmpty())
        assertFalse(planner.exhausted)
    }

    @Test
    fun plannerEmptyListIsExhausted() {
        val planner = FailoverPlanner(emptyList())
        assertTrue(planner.isEmpty)
        assertTrue(planner.exhausted)
        assertNull(planner.current())
    }

    @Test
    fun plannerRecordsLastFailureForUi() {
        val planner = FailoverPlanner(listOf(candidate("线路1"), candidate("线路2")))
        val first = planner.current()!!
        planner.markFailed(first, FailureKind.HTTP)
        val failure = assertNotNull(planner.lastFailure)
        assertEquals("线路1", failure.first.lineFlag)
        assertEquals(FailureKind.HTTP, failure.second)
    }

    // ---------- 候选序列化（Activity 传参） ----------

    @Test
    fun candidateCodecRoundTripsWithHeaders() {
        val origin = listOf(
            PlayCandidate(
                title = "第01集",
                url = "https://cdn.example.com/a.m3u8?k=1&t=2",
                lineFlag = "4K高清",
                headers = mapOf("User-Agent" to "okhttp/3.8.0 (Linux; Android)", "Referer" to "https://v.example.com/"),
                parseMode = ParseMode.JSON_API,
                via = "真解析器",
                quality = Quality.UHD4K,
            ),
            PlayCandidate(title = "第01集", url = "http://cdn2/b.mp4", lineFlag = "线路2", quality = Quality.UNKNOWN),
        )
        val restored = CandidateCodec.decode(CandidateCodec.encode(origin))

        assertEquals(2, restored.size)
        assertEquals(origin[0], restored[0])
        assertEquals(origin[1], restored[1])
        assertEquals("https://v.example.com/", restored[0].headers["Referer"])
    }

    @Test
    fun candidateCodecEscapesQuotesAndNewlines() {
        val c = PlayCandidate(title = "带\"引号\"的标题\n换行", url = "http://x/1.m3u8", lineFlag = "线路1")
        val restored = CandidateCodec.decode(CandidateCodec.encode(listOf(c)))
        assertEquals(c.title, restored.first().title)
    }

    @Test
    fun candidateCodecToleratesBadInput() {
        assertTrue(CandidateCodec.decode("").isEmpty())
        assertTrue(CandidateCodec.decode("not-json").isEmpty())
        // 缺 url 的条目被丢弃，其余保留
        val partial = CandidateCodec.decode("""[{"title":"无地址"},{"url":"http://ok/1.m3u8","line":"高清"}]""")
        assertEquals(1, partial.size)
        assertEquals(Quality.HD, partial.first().quality) // 无 quality 字段时按线路名推断
    }

    // ---------- 起播后补线路 ----------

    @Test
    fun mergeKeepsCurrentAndFailureState() {
        val fallback = candidate("默认")
        val planner = FailoverPlanner(listOf(fallback))
        assertNull(planner.markFailed(fallback, FailureKind.NETWORK))

        val added = planner.merge(listOf(candidate("线路2"), candidate("1080P"), fallback))
        assertEquals(2, added)
        assertEquals(3, planner.ordered.size)
        // 按清晰度降序：1080P 排最前，但当前在播的仍是「默认」，不能被顶掉
        assertEquals("1080P", planner.ordered.first().lineFlag)
        assertEquals(fallback, planner.current())
        assertEquals(1, planner.attempts)
        assertEquals(listOf("默认"), planner.failedFlags())
        assertEquals(0, planner.merge(listOf(candidate("1080P"))))
    }
}
