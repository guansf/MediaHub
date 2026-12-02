package com.example.mediahub.core

import com.example.mediahub.core.live.RemoteChannelInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 遥控器数字键跳频道：连续输入、超时重置、越界保护。 */
class RemoteChannelInputTest {

    @Test
    fun singleDigitResolvesToFirstChannels() {
        val input = RemoteChannelInput()
        input.appendDigit(1, now = 1000)
        assertEquals(0, input.resolveIndex(20))
        assertEquals("1", input.peek())
        input.appendDigit(9, now = 1100)
        // 快速连按拼成 "19"，频道号 19 → 下标 18
        assertEquals(18, input.resolveIndex(20))
    }

    @Test
    fun multipleDigitsFormChannelNumber() {
        val input = RemoteChannelInput()
        input.appendDigit(1, now = 1000)
        input.appendDigit(0, now = 1100)
        input.appendDigit(1, now = 1200)
        assertEquals("101", input.peek())
        assertEquals(100, input.resolveIndex(150))
    }

    @Test
    fun outOfRangeReturnsNull() {
        val input = RemoteChannelInput()
        input.appendDigit(9, now = 1000)
        input.appendDigit(9, now = 1100)
        assertNull(input.resolveIndex(50))
        assertNull(input.resolveIndex(0))
    }

    @Test
    fun timeoutStartsNewSequence() {
        val input = RemoteChannelInput()
        input.appendDigit(1, now = 1000)
        val restarted = input.appendDigit(2, now = 1000 + RemoteChannelInput.DEFAULT_TIMEOUT_MS + 1)
        assertTrue(restarted)
        assertEquals("2", input.peek())
        assertEquals(1, input.resolveIndex(20))
    }

    @Test
    fun rapidInputDoesNotRestart() {
        val input = RemoteChannelInput()
        input.appendDigit(1, now = 1000)
        assertFalse(input.appendDigit(2, now = 1100))
        assertEquals("12", input.peek())
    }

    @Test
    fun expireClearsAfterTimeout() {
        val input = RemoteChannelInput()
        input.appendDigit(5, now = 1000)
        input.expire(now = 1000 + RemoteChannelInput.DEFAULT_TIMEOUT_MS + 1)
        assertEquals("", input.peek())
        assertNull(input.resolveIndex(20))
    }

    @Test
    fun emptyInputResolvesNull() {
        assertNull(RemoteChannelInput().resolveIndex(20))
    }

    @Test
    fun nonDigitRejected() {
        try {
            RemoteChannelInput().appendDigit(10)
            fail("非数字键应被拒绝")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("0-9"))
        }
    }
}
