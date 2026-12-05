package com.streammydrone.app

import org.junit.Assert.*
import org.junit.Test

class InstagramPublishRequestTest {
    private fun request() = InstagramPublishRequest("instagram", "1234567890123456", 90_000)

    @Test fun `stopped or expired relay cancels publication`() {
        val request = request()
        assertTrue(request.valid(1, true))
        assertFalse(request.valid(1, false))
        assertFalse(request.valid(90_000, true))
    }

    @Test fun `start waits until video has reached Instagram for a moment`() {
        val request = request()
        assertFalse(request.videoArrived(10_000))
        assertFalse(request.videoArrived(12_999))
        assertTrue(request.videoArrived(13_000))
    }

    @Test fun `a start Instagram did not accept waits before the next one`() {
        val request = request()
        assertTrue(request.mayTry(1))
        request.tried(1_000)
        assertFalse(request.mayTry(3_999))
        assertTrue(request.mayTry(4_000))
    }
}
