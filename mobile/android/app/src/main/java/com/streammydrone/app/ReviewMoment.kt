package com.streammydrone.app

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.net.toUri
import com.google.android.play.core.review.ReviewManagerFactory

/**
 * Finds the moment to ask for a store rating: right after a broadcast of a real flight that went
 * well from start to end. The first such broadcast asks, a later one only after a long pause
 * ([mayAsk]). Kept in memory only, so the question never greets someone who just opened the app.
 * Times are [android.os.SystemClock.elapsedRealtime].
 */
internal class ReviewMoment {
    private var deliveredMs = 0L
    private var deliveringSince: Long? = null
    private var troubled = false
    private var earnedAt: Long? = null

    /** A new broadcast begins; an earlier one no longer counts. */
    fun started() {
        deliveredMs = 0
        deliveringSince = null
        troubled = false
        earnedAt = null
    }

    /**
     * Called with each snapshot: [delivering] while a platform receives the drone's own video,
     * [troubled] when viewers of any platform saw the broadcast break off or stutter.
     */
    fun watched(delivering: Boolean, now: Long, troubled: Boolean = false) {
        if (troubled) this.troubled = true
        deliveringSince?.let { deliveredMs += now - it }
        deliveringSince = now.takeIf { delivering }
    }

    /** The broadcast ended everywhere; [well] unless something broke it off. */
    fun ended(well: Boolean, now: Long) {
        watched(delivering = false, now)
        earnedAt = now.takeIf { well && !troubled && deliveredMs >= MIN_DELIVERED_MS }
        deliveredMs = 0
    }

    fun isDue(now: Long): Boolean = earnedAt?.let { now - it <= VALID_MS } ?: false

    /** Asked, or not worth asking any more. */
    fun done() {
        earnedAt = null
    }

    companion object {
        /** Long enough that the app has shown what it does. */
        const val MIN_DELIVERED_MS = 3 * 60_000L

        /** Later than this the pilot is busy with something else, perhaps the next flight. */
        const val VALID_MS = 30 * 60_000L

        /** The screen stays free this long before the question, so it does not cut in. */
        const val QUIET_MS = 1_000L

        /** The App Store shows the question at most three times a year; the same pace here. */
        private const val PAUSE_MS = 120L * 24 * 60 * 60_000

        /** Whether enough time passed since [askedAt] (wall clock, null when never asked). */
        fun mayAsk(askedAt: Long?, wallClock: Long): Boolean = askedAt == null || wallClock - askedAt >= PAUSE_MS
    }
}

/**
 * Opens Google Play's own rating card. Play decides whether it really shows, and never says
 * whether the user rated. A failure is only logged: the pilot did not ask for this.
 */
internal fun askForReview(activity: Activity, onAsked: () -> Unit) {
    val manager = ReviewManagerFactory.create(activity)
    manager.requestReviewFlow().addOnCompleteListener { request ->
        if (!request.isSuccessful) {
            Log.i(LOG_TAG, "Google Play has no rating card now", request.exception)
            return@addOnCompleteListener
        }
        if (activity.isFinishing || activity.isDestroyed) return@addOnCompleteListener
        onAsked()
        manager.launchReviewFlow(activity, request.result)
    }
}

/**
 * The menu's own entry for a rating: the app's page in Google Play, or in the browser on a phone
 * without the store. Play's rating card is not for buttons, as it may decide to show nothing.
 */
internal fun openStorePage(context: Context) {
    val page = "details?id=com.streammydrone.app"
    val links = listOf("market://$page" to "com.android.vending", "https://play.google.com/store/apps/$page" to null)
    for ((link, app) in links) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, link.toUri()).setPackage(app))
            return
        } catch (error: ActivityNotFoundException) {
            Log.i(LOG_TAG, "No app opens the store page", error)
        }
    }
}
