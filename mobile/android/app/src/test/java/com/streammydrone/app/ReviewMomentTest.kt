package com.streammydrone.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewMomentTest {
    private val enough = ReviewMoment.MIN_DELIVERED_MS

    private fun broadcast(deliveredMs: Long, well: Boolean = true) = ReviewMoment().apply {
        started()
        watched(true, 0)
        watched(true, deliveredMs)
        ended(well, deliveredMs)
    }

    @Test
    fun `is due after a broadcast that was long enough and ended well`() {
        assertTrue(broadcast(enough).isDue(enough))
        assertFalse(broadcast(enough - 1).isDue(enough))
        assertFalse(broadcast(enough, well = false).isDue(enough))
        assertFalse(ReviewMoment().isDue(0))
    }

    @Test
    fun `counts only the time a platform received the drone's video`() {
        val moment = ReviewMoment()
        moment.started()
        moment.watched(true, 0)
        moment.watched(false, 60_000)
        // A long break without video, or with a test video, does not count.
        moment.watched(true, 60_000 + 2 * enough)
        moment.ended(well = true, now = 120_000 + 2 * enough)
        assertFalse(moment.isDue(120_000 + 2 * enough))
    }

    @Test
    fun `adds up the parts around a pause of the drone`() {
        val moment = ReviewMoment()
        moment.started()
        moment.watched(true, 0)
        moment.watched(false, enough / 2)
        moment.watched(true, enough)
        moment.ended(well = true, now = enough + enough / 2)
        assertTrue(moment.isDue(enough + enough / 2))
    }

    @Test
    fun `is not due when a platform dropped or the upload fell behind`() {
        val moment = ReviewMoment()
        moment.started()
        moment.watched(true, 0)
        moment.watched(true, 10_000, troubled = true)
        moment.watched(true, 20_000)
        moment.ended(well = true, now = 2 * enough)
        assertFalse(moment.isDue(2 * enough))
        // The next broadcast starts with a clean slate.
        moment.started()
        moment.watched(true, 0)
        moment.ended(well = true, now = enough)
        assertTrue(moment.isDue(enough))
    }

    @Test
    fun `runs out, and ends when asked or when the next broadcast starts`() {
        val moment = broadcast(enough)
        assertTrue(moment.isDue(enough + ReviewMoment.VALID_MS))
        assertFalse(moment.isDue(enough + ReviewMoment.VALID_MS + 1))
        moment.done()
        assertFalse(moment.isDue(enough))
        val next = broadcast(enough).apply { started() }
        assertFalse(next.isDue(enough))
    }

    @Test
    fun `asks again only after 120 days`() {
        val day = 24L * 60 * 60_000
        assertTrue(ReviewMoment.mayAsk(null, 0))
        assertFalse(ReviewMoment.mayAsk(day, 120 * day))
        assertTrue(ReviewMoment.mayAsk(day, 121 * day))
    }
}
