package com.example.mediahub.core

import com.example.mediahub.core.player.CodecCandidate
import com.example.mediahub.core.player.CodecPreference
import com.example.mediahub.core.player.DecodeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CodecPreferenceTest {

    private val hardware = CodecCandidate("OMX.qcom.video.decoder.avc", hardwareAccelerated = true, softwareOnly = false)
    private val hardware2 = CodecCandidate("c2.google.avc.decoder", hardwareAccelerated = true, softwareOnly = false)
    private val software = CodecCandidate("OMX.google.h264.decoder", hardwareAccelerated = false, softwareOnly = true)
    private val software2 = CodecCandidate("c2.android.hevc.decoder", hardwareAccelerated = false, softwareOnly = true)
    private val unknown = CodecCandidate("OMX.vendor.avc.decoder", hardwareAccelerated = false, softwareOnly = false)
    private val all = listOf(hardware, software, hardware2, software2, unknown)

    @Test
    fun autoKeepsOriginalOrder() {
        val r = CodecPreference.select(all, DecodeMode.AUTO)
        assertFalse(r.fellBack)
        assertEquals(all.map { it.name }, r.selected)
    }

    @Test
    fun hardwareOnlySelectsAccelerated() {
        val r = CodecPreference.select(all, DecodeMode.HARDWARE)
        assertFalse(r.fellBack)
        assertEquals(listOf(hardware.name, hardware2.name), r.selected)
        assertTrue(r.reason.contains("硬解"))
    }

    @Test
    fun hardwareFallsBackWhenNoneAvailable() {
        val r = CodecPreference.select(listOf(software, unknown), DecodeMode.HARDWARE)
        assertTrue(r.fellBack)
        assertEquals(listOf(software.name, unknown.name), r.selected)
        assertTrue(r.reason.contains("回退"))
    }

    @Test
    fun softwarePrioritizesExplicitSoftwareThenUnknown() {
        val r = CodecPreference.select(all, DecodeMode.SOFTWARE)
        assertFalse(r.fellBack)
        // 明确 softwareOnly 的排前，未知（非硬解）排后
        assertEquals(listOf(software.name, software2.name, unknown.name), r.selected)
    }

    @Test
    fun softwareFallsBackWhenNoneAvailable() {
        val r = CodecPreference.select(listOf(hardware, hardware2), DecodeMode.SOFTWARE)
        assertTrue(r.fellBack)
        assertEquals(listOf(hardware.name, hardware2.name), r.selected)
    }

    @Test
    fun hardwareFlagWinsOverNameHint() {
        // 名字像软解但框架标了硬件：以框架标志为准
        val misleading = CodecCandidate("OMX.google.avc.decoder", hardwareAccelerated = true, softwareOnly = false)
        val r = CodecPreference.select(listOf(misleading), DecodeMode.HARDWARE)
        assertFalse(r.fellBack)
        assertEquals(listOf(misleading.name), r.selected)
    }

    @Test
    fun emptyListIsNotTreatedAsFallback() {
        val r = CodecPreference.select(emptyList(), DecodeMode.SOFTWARE)
        assertFalse(r.fellBack)
        assertTrue(r.selected.isEmpty())
    }

    @Test
    fun nameHintCoversCommonSoftwareCodecs() {
        assertTrue(CodecPreference.guessSoftwareOnly("OMX.google.h264.decoder"))
        assertTrue(CodecPreference.guessSoftwareOnly("c2.android.avc.decoder"))
        assertTrue(CodecPreference.guessSoftwareOnly("c2.google.hevc.decoder"))
        assertFalse(CodecPreference.guessSoftwareOnly("OMX.qcom.video.decoder.avc"))
        assertFalse(CodecPreference.guessSoftwareOnly(""))
    }

    @Test
    fun decodeModeLabelRoundTrip() {
        assertEquals(DecodeMode.AUTO, DecodeMode.fromLabel("自动"))
        assertEquals(DecodeMode.HARDWARE, DecodeMode.fromLabel("硬解"))
        assertEquals(DecodeMode.SOFTWARE, DecodeMode.fromLabel("软解"))
        assertEquals(DecodeMode.AUTO, DecodeMode.fromLabel("未知"))
    }
}
