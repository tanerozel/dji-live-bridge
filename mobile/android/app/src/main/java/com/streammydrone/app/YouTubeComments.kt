package com.streammydrone.app

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * How often a YouTube chat is read. Every read costs 5 units of one daily quota shared by all users
 * of the app, and without quota nobody can start a YouTube broadcast: do not shorten this before
 * Google raises the quota (mobile/YOUTUBE_QUOTA_REQUEST.md has the numbers).
 */
internal const val YOUTUBE_COMMENT_POLL_MS = 20_000L

/** A chat where nobody writes is read half as often, until someone does. */
internal const val YOUTUBE_QUIET_POLL_MS = 40_000L

/** Reads in a row without a message (about five minutes) before a chat counts as quiet. */
internal const val YOUTUBE_QUIET_READS = 15

/** Failed reads in a row before the app stops asking; a failed request costs quota too. */
private const val YOUTUBE_FAILED_READS = 3

/**
 * Viewers' messages in one connected profile's YouTube live chat, for the pilot's screen only.
 * The broadcast itself is never touched, and nothing that fails here can stop it.
 */
@Stable
internal class YouTubeCommentsView {
    var comments by mutableStateOf<List<LiveComment>>(emptyList())
        private set
    /** The shared daily quota ran out: no more comments on this broadcast. */
    var quotaReached by mutableStateOf(false)
        private set
    /** Asking again would change nothing for this broadcast. */
    var stopped = false
        private set
    var pageToken: String? = null
        private set
    private var chatId: String? = null
    private var quietReads = 0
    private var failedReads = 0

    /** Not before this moment, so hiding and showing the comments never adds requests. */
    private var nextReadAt = 0L

    /** A new broadcast starts with an empty list; the same one goes on where it was. */
    fun open(liveChatId: String) {
        if (chatId == liveChatId) return
        chatId = liveChatId
        comments = emptyList()
        quotaReached = false
        stopped = false
        pageToken = null
        quietReads = 0
        failedReads = 0
    }

    fun waitMs(now: Long): Long = (nextReadAt - now).coerceAtLeast(0)

    /** Counts a request as spent even if the pilot hides the comments before it answers. */
    fun reading(now: Long) {
        nextReadAt = now + YOUTUBE_COMMENT_POLL_MS
    }

    fun read(page: YouTubeChatPage, now: Long) {
        failedReads = 0
        quietReads = if (page.comments.isEmpty()) quietReads + 1 else 0
        pageToken = page.nextPageToken
        comments = mergeComments(comments, page.comments)
        val pace = if (quietReads >= YOUTUBE_QUIET_READS) YOUTUBE_QUIET_POLL_MS else YOUTUBE_COMMENT_POLL_MS
        nextReadAt = now + maxOf(pace, page.pollMs)
    }

    fun failed(failure: YouTubeFailure?) {
        when (failure) {
            // Never reached YouTube's counter, and the connection usually comes back.
            YouTubeFailure.NETWORK -> return
            YouTubeFailure.QUOTA -> {
                quotaReached = true
                stopped = true
            }
            YouTubeFailure.CHAT_CLOSED -> stopped = true
            else -> {
                // An old page token is refused too: the next read starts from the recent messages.
                pageToken = null
                failedReads += 1
                if (failedReads >= YOUTUBE_FAILED_READS) stopped = true
            }
        }
    }
}

/** Reads this broadcast's chat while it is live, the app is on screen and [enabled] is true. */
@Composable
internal fun rememberYouTubeComments(broadcast: YouTubeBroadcastView, enabled: Boolean): YouTubeCommentsView {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current
    val view = remember(broadcast) { YouTubeCommentsView() }
    val chatId = broadcast.liveChatId
    LaunchedEffect(view, lifecycle, enabled, chatId) {
        if (!enabled || chatId == null) return@LaunchedEffect
        view.open(chatId)
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (!view.stopped) {
                delay(view.waitMs(SystemClock.elapsedRealtime()))
                view.reading(SystemClock.elapsedRealtime())
                try {
                    val token = view.pageToken
                    val page = withContext(Dispatchers.IO) {
                        authorizedYouTubeApi(context, broadcast.connection.accountEmail).chat(chatId, token)
                    }
                    view.read(page, SystemClock.elapsedRealtime())
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    view.failed((failure as? YouTubeException)?.failure)
                }
            }
        }
    }
    return view
}
