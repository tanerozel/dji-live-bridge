package com.streammydrone.app

/**
 * One explicit app Start: Instagram's start for one created broadcast, tried while video
 * reaches Instagram until the deadline. Never persisted.
 */
internal class InstagramPublishRequest(
    val profileId: String,
    val broadcastId: String,
    val deadline: Long,
) {
    private var videoSince = 0L
    private var nextTry = 0L

    fun valid(now: Long, active: Boolean): Boolean = active && now < deadline

    /** Video has reached Instagram for long enough that its ingest has a picture to show. */
    fun videoArrived(now: Long): Boolean {
        if (videoSince == 0L) videoSince = now
        return now - videoSince >= VIDEO_SETTLE_MILLIS
    }

    fun mayTry(now: Long): Boolean = now >= nextTry

    /** A start Instagram did not accept waits before the next one. */
    fun tried(now: Long) { nextTry = now + RETRY_MILLIS }

    companion object {
        const val VIDEO_SETTLE_MILLIS = 3_000L
        const val RETRY_MILLIS = 3_000L
    }
}

/** Positive evidence from the retained Producer, separate from RTMP delivery. Never persisted. */
internal data class InstagramPublicationConfirmation(val profileId: String, val sinceElapsedMillis: Long)

internal fun instagramPublicationConfirmed(
    profile: DestinationProfile,
    output: OutputSnapshot?,
    confirmation: InstagramPublicationConfirmation?,
): Boolean = profile.kind == DestinationKind.INSTAGRAM && instagramConfirmedOutput(profile.id, output, confirmation)

internal fun instagramConfirmedOutput(
    profileId: String,
    output: OutputSnapshot?,
    confirmation: InstagramPublicationConfirmation?,
): Boolean = confirmation?.profileId == profileId && output?.id == profileId &&
    output.status in LIVE_OUTPUT_STATUSES && output.outboundBytes > 0
