package com.streammydrone.app

/** One End of a broadcast created through Instagram's API, within its deadline. */
internal class InstagramEndRequest(val profileId: String, val broadcastId: String, val deadline: Long)

/** Ending other platforms while Instagram finishes must not send the native stop-all command. */
internal fun relayEndTargets(ended: List<String>, remaining: List<String>): List<String> =
    if (ended.isEmpty()) emptyList() else if (remaining.isEmpty()) listOf("") else ended
