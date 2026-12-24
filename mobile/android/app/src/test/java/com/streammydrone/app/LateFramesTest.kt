package com.streammydrone.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LateFramesTest {
    private fun ms(value: Long) = value * 1_000_000

    @Test
    fun aCatchUpBurstIsSkippedUntilItIsLive() {
        val frames = LateFrames()
        // Two seconds behind, caught up within half a second.
        for (step in 0L..18) assertFalse(frames.show(2_000_000 - step * 100_000, ms(step * 25)))
        assertTrue(frames.show(90_000, ms(500)))
        // The next burst is skipped again.
        assertFalse(frames.show(500_000, ms(5_000)))
    }

    @Test
    fun aDecoderThatIsAlwaysLateStillShowsItsPicture() {
        val frames = LateFrames()
        val shown = (0L until 90).filter { frames.show(150_000, ms(it * 33)) }
        assertEquals(22L, shown.first())
        assertEquals(90 - 22, shown.size)
    }
}
