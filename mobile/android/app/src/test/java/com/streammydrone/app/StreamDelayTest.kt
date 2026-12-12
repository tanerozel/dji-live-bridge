package com.streammydrone.app

import org.junit.Assert.assertEquals
import org.junit.Test

class StreamDelayTest {
    @Test
    fun threeSecondsUnlessThePilotChoseLess() {
        assertEquals(StreamDelay.STEADY, StreamDelay.DEFAULT)
        assertEquals(3_000, StreamDelay.fromStorage(null).millis)
        assertEquals(3_000, StreamDelay.fromStorage("unknown").millis)
        assertEquals(StreamDelay.BALANCED, StreamDelay.fromStorage("2s"))
        assertEquals(StreamDelay.LOW, StreamDelay.fromStorage("1s"))
        StreamDelay.entries.forEach { assertEquals(it, StreamDelay.fromStorage(it.storageValue)) }
    }

    @Test
    fun everyChoiceIsWithinWhatTheRelayAccepts() {
        StreamDelay.entries.forEach { assert(it.millis in 1_000..3_000) { it } }
    }
}
