package com.example.mediahub.core

import com.example.mediahub.core.parse.ParseMode
import com.example.mediahub.core.player.PlayCandidate
import com.example.mediahub.core.player.Quality
import com.example.mediahub.core.player.QualityFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 手动选清晰度：筛选、同档顺序、空档回退。 */
class QualityFilterTest {

    private fun candidate(line: String, quality: Quality) = PlayCandidate(
        title = "测试片", url = "http://x/$line", lineFlag = line, parseMode = ParseMode.DIRECT, quality = quality,
    )

    private val list = listOf(
        candidate("4K主", Quality.UHD4K),
        candidate("蓝光1", Quality.BLURAY),
        candidate("1080A", Quality.FHD),
        candidate("1080B", Quality.FHD),
        candidate("720", Quality.HD),
        candidate("默认", Quality.UNKNOWN),
    )

    @Test
    fun availableQualitiesSortedDescByRank() {
        assertEquals(
            listOf(Quality.UHD4K, Quality.BLURAY, Quality.FHD, Quality.HD, Quality.UNKNOWN),
            QualityFilter.availableQualities(list),
        )
    }

    @Test
    fun nullQualityKeepsAll() {
        val r = QualityFilter.filter(list, null)
        assertEquals(list, r.candidates)
        assertFalse(r.fellBack)
    }

    @Test
    fun filtersToExactQualityPreservingOrder() {
        val r = QualityFilter.filter(list, Quality.FHD)
        assertEquals(listOf("1080A", "1080B"), r.candidates.map { it.lineFlag })
        assertFalse(r.fellBack)
    }

    @Test
    fun emptyQualityFallsBackToAll() {
        val r = QualityFilter.filter(list, Quality.SD)
        assertEquals(list, r.candidates)
        assertTrue(r.fellBack)
    }

    @Test
    fun emptyQualityNoFallbackReturnsEmpty() {
        val r = QualityFilter.filter(list, Quality.SD, fallbackWhenEmpty = false)
        assertTrue(r.candidates.isEmpty())
        assertFalse(r.fellBack)
    }

    @Test
    fun availableQualitiesHandlesEmptyList() {
        assertTrue(QualityFilter.availableQualities(emptyList()).isEmpty())
        assertTrue(QualityFilter.filter(emptyList(), Quality.FHD).candidates.isEmpty())
    }
}
