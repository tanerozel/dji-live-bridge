package com.streammydrone.app

import android.content.Context
import androidx.annotation.StringRes
import androidx.core.content.edit

/** Non-sensitive UI settings. Stream keys never go here; they stay in [DestinationProfileStore]. */
internal class UiPreferences(context: Context) {
    private val preferences = context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    var guideCompleted: Boolean
        get() = preferences.getBoolean(KEY_GUIDE_COMPLETED, false)
        set(value) = preferences.edit { putBoolean(KEY_GUIDE_COMPLETED, value) }

    var theme: ThemeChoice
        get() = ThemeChoice.fromStorage(preferences.getString(KEY_THEME, null))
        set(value) = preferences.edit { putString(KEY_THEME, value.storageValue) }

    var pictureFit: PictureFit
        get() = PictureFit.fromStorage(preferences.getString(KEY_PICTURE_FIT, null))
        set(value) = preferences.edit { putString(KEY_PICTURE_FIT, value.storageValue) }

    var lastBroadcastTitle: String?
        get() = preferences.getString(KEY_BROADCAST_TITLE, null)?.let {
            runCatching { validateBroadcastTitle(it) }.getOrNull()
        }
        set(value) = preferences.edit { putString(KEY_BROADCAST_TITLE, value?.let(::validateBroadcastTitle)) }

    var streamDelay: StreamDelay
        get() = StreamDelay.fromStorage(preferences.getString(KEY_STREAM_DELAY, null))
        set(value) = preferences.edit { putString(KEY_STREAM_DELAY, value.storageValue) }

    /** The broadcast is also saved in the phone's gallery (see BroadcastRecorder); chosen at Go live, off at first. */
    var recordBroadcasts: Boolean
        get() = BroadcastRecorder.SUPPORTED && preferences.getBoolean(KEY_RECORD, false)
        set(value) = preferences.edit { putBoolean(KEY_RECORD, value) }

    var instagramAudience: InstagramAudience
        get() = InstagramAudience.fromStorage(preferences.getString("instagram_audience", null))
        set(value) = preferences.edit { putString("instagram_audience", value.name) }

    /** Viewers' comments over the picture during a connected Facebook broadcast; the pilot can hide them. */
    var liveCommentsShown: Boolean
        get() = preferences.getBoolean(KEY_LIVE_COMMENTS, true)
        set(value) = preferences.edit { putBoolean(KEY_LIVE_COMMENTS, value) }

    /** When the store's rating card was last asked for (wall clock), or null when never. */
    var reviewAskedAt: Long?
        get() = preferences.getLong(KEY_REVIEW_ASKED, 0).takeIf { it > 0 }
        set(value) = preferences.edit { putLong(KEY_REVIEW_ASKED, value ?: 0) }

    /** The broadcast that is on, or that was when the app was closed; null after a normal end. */
    var openBroadcast: OpenBroadcast?
        get() = preferences.getString(KEY_OPEN_BROADCAST, null)?.let(OpenBroadcast::fromJson)
        set(value) = preferences.edit { putString(KEY_OPEN_BROADCAST, value?.toJson()) }

    private companion object {
        const val FILE_NAME = "ui_preferences"
        const val KEY_OPEN_BROADCAST = "open_broadcast"
        const val KEY_REVIEW_ASKED = "review_asked_at"
        const val KEY_LIVE_COMMENTS = "live_comments_shown"

        // Bumped when the guide changes so everyone sees the new one once.
        const val KEY_GUIDE_COMPLETED = "guide_completed_v3"
        const val KEY_BROADCAST_TITLE = "last_broadcast_title"
        const val KEY_THEME = "theme"
        const val KEY_PICTURE_FIT = "picture_fit"
        const val KEY_RECORD = "record_broadcasts"
        const val KEY_STREAM_DELAY = "stream_delay"
    }
}

/**
 * How long the relay holds the video before each platform gets it. The longer it is, the longer
 * a Wi-Fi pause between DJI Fly and the phone can be without the viewers seeing it; the shorter,
 * the sooner they see the pilot. Applies to platforms started after the choice.
 */
enum class StreamDelay(val storageValue: String, val millis: Int, @StringRes val label: Int) {
    STEADY("3s", 3_000, R.string.stream_delay_steady),
    BALANCED("2s", 2_000, R.string.stream_delay_balanced),
    LOW("1s", 1_000, R.string.stream_delay_low),
    ;

    companion object {
        val DEFAULT = STEADY

        fun fromStorage(value: String?): StreamDelay = entries.firstOrNull { it.storageValue == value } ?: DEFAULT
    }
}
