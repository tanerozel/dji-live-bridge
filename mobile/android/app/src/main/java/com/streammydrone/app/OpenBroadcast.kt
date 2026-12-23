package com.streammydrone.app

import org.json.JSONArray
import org.json.JSONObject

/**
 * The broadcast that is on, kept on disk so that an app Android closed in the middle of it can
 * offer to go live again. Every end the app itself makes clears it; what is still there at the
 * next start was cut short. Holds profile ids only, never a key or an address.
 */
internal data class OpenBroadcast(val profileIds: List<String>, /** Wall clock, renewed while live. */ val seenAt: Long) {
    /** The platforms to go live on again, of those [saved]; empty when it is too long ago. */
    fun resumable(now: Long, saved: Collection<String>): List<String> =
        if (now - seenAt in 0..VALID_MS) profileIds.filter { it in saved } else emptyList()

    fun toJson(): String = JSONObject().put("ids", JSONArray(profileIds)).put("seenAt", seenAt).toString()

    companion object {
        /** Later than this the flight is over. */
        const val VALID_MS = 30 * 60_000L

        fun fromJson(raw: String): OpenBroadcast? = runCatching {
            val value = JSONObject(raw)
            val ids = value.getJSONArray("ids")
            OpenBroadcast(List(ids.length(), ids::getString), value.getLong("seenAt"))
        }.getOrNull()
    }
}

/**
 * Tells when the receiver has been open for nothing: no app on screen, no drone and no broadcast.
 * It would otherwise keep the Wi-Fi awake for hours after the last flight, and use up the time
 * Android gives a service like it each day. Opening the app opens the receiver again. Times are
 * [android.os.SystemClock.elapsedRealtime].
 */
internal class IdleReceiver {
    private var idleSince: Long? = null

    /** Called with each snapshot; true once the receiver has been [idle] long enough to close. */
    fun shouldClose(idle: Boolean, now: Long): Boolean {
        if (!idle) {
            idleSince = null
            return false
        }
        val since = idleSince ?: now.also { idleSince = it }
        return now - since >= LIMIT_MS
    }

    companion object {
        /** Long enough for a battery change or a walk to the next spot. */
        const val LIMIT_MS = 30 * 60_000L
    }
}
