package com.streammydrone.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenBroadcastTest {
    private val open = OpenBroadcast(listOf("a", "b"), seenAt = 1_000_000)

    @Test
    fun `it survives being stored`() {
        assertEquals(open, OpenBroadcast.fromJson(open.toJson()))
        assertNull(OpenBroadcast.fromJson("{}"))
        assertNull(OpenBroadcast.fromJson("broken"))
    }

    @Test
    fun `only a recent broadcast on platforms still saved can go on`() {
        assertEquals(listOf("a", "b"), open.resumable(1_000_000, listOf("a", "b", "c")))
        assertEquals(listOf("b"), open.resumable(1_000_000 + OpenBroadcast.VALID_MS, listOf("b")))
        assertTrue(open.resumable(1_000_001 + OpenBroadcast.VALID_MS, listOf("a", "b")).isEmpty())
        // The phone's clock was set back.
        assertTrue(open.resumable(999_999, listOf("a", "b")).isEmpty())
    }

    @Test
    fun `the receiver closes only after a whole idle spell`() {
        val idle = IdleReceiver()
        assertFalse(idle.shouldClose(idle = true, now = 0))
        assertFalse(idle.shouldClose(idle = true, now = IdleReceiver.LIMIT_MS - 1))
        assertFalse(idle.shouldClose(idle = false, now = IdleReceiver.LIMIT_MS))
        assertFalse(idle.shouldClose(idle = true, now = IdleReceiver.LIMIT_MS + 1))
        assertTrue(idle.shouldClose(idle = true, now = 2 * IdleReceiver.LIMIT_MS + 1))
    }
}
