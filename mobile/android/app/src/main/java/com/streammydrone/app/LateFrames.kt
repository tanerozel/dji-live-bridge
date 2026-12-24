package com.streammydrone.app

/**
 * Which decoded frames the preview shows. One far behind the newest input means a catch-up burst
 * (the cached GOP at the start, or what follows a Wi-Fi hiccup): it is skipped, not replayed.
 * Bursts are over within a moment. When every frame is still late after that, the decoder itself
 * needs that long, and a picture that lags is better than none.
 */
internal class LateFrames {
    /** When the frames began to come late, in [System.nanoTime] time; null while they do not. */
    private var lateSinceNs: Long? = null

    /** Whether to show a frame [behindUs] behind the newest input, at [nowNs]. */
    fun show(behindUs: Long, nowNs: Long): Boolean {
        if (behindUs <= LATE_US) {
            lateSinceNs = null
            return true
        }
        val since = lateSinceNs ?: nowNs.also { lateSinceNs = it }
        return nowNs - since >= BURST_NS
    }

    private companion object {
        const val LATE_US = 100_000L
        const val BURST_NS = 700_000_000L
    }
}
